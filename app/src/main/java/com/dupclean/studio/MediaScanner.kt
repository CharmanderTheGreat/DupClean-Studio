package com.dupclean.studio

import android.content.ContentResolver
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class MediaItem(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val relativePath: String,
    val sizeBytes: Long,
    val durationMs: Long,
    val width: Int,
    val height: Int,
    val dateAddedSec: Long,
    val dateModifiedSec: Long,
    val isVideo: Boolean,
    val fullDHash64: Long = 0L,
    val centerDHash64: Long = 0L,
    val videoStartHash64: Long = 0L,
    val videoMidHash64: Long = 0L,
    val videoEndHash64: Long = 0L
)

data class DuplicateEntry(
    val media: MediaItem,
    val role: SourceRole
)

data class DuplicateGroup(
    val groupId: String,
    val matchReason: String,
    val entries: List<DuplicateEntry>
)

data class ScanProgress(
    val processed: Int,
    val total: Int,
    val stage: String
)

data class ScanStats(
    val totalQueriedImages: Int,
    val totalQueriedVideos: Int,
    val excludedSkippedCount: Int,
    val exactMatchedCount: Int,
    val visualHashedCount: Int
)

data class ScanResult(
    val groups: List<DuplicateGroup>,
    val detectedFolders: List<String>,
    val stats: ScanStats
)

object MediaScanner {

    suspend fun scanDuplicates(
        resolver: ContentResolver,
        exclusionPrefs: FolderExclusionPrefs,
        hashCachePrefs: HashCachePrefs,
        screenshotsOnly: Boolean = false,
        includedFolders: Set<String> = emptySet(),
        applyExclusions: Boolean = false,
        onProgress: (ScanProgress) -> Unit = {}
    ): ScanResult {
        onProgress(ScanProgress(0, 0, "Querying MediaStore..."))
        val folderCounts = mutableMapOf<String, Int>()
        var skippedCount = 0

        val normalizedIncluded = includedFolders
            .map { exclusionPrefs.normalizePath(it) }
            .filter { it.isNotEmpty() }
            .toSet()

        val imageQuery = queryImages(
            resolver = resolver,
            exclusionPrefs = exclusionPrefs,
            folderCounts = folderCounts,
            screenshotsOnly = screenshotsOnly,
            includedFolders = normalizedIncluded,
            applyExclusions = applyExclusions
        )
        val videoQuery = if (screenshotsOnly) {
            QueryOutcome(emptyList(), 0)
        } else {
            queryVideos(
                resolver = resolver,
                exclusionPrefs = exclusionPrefs,
                folderCounts = folderCounts,
                includedFolders = normalizedIncluded,
                applyExclusions = applyExclusions
            )
        }

        skippedCount += imageQuery.skipped + videoQuery.skipped
        val allMedia = mutableListOf<MediaItem>().apply {
            addAll(imageQuery.items)
            addAll(videoQuery.items)
        }

        val totalImages = imageQuery.items.size
        val totalVideos = videoQuery.items.size
        onProgress(
            ScanProgress(
                processed = 0,
                total = allMedia.size,
                stage = "Loaded $totalImages photos & $totalVideos videos..."
            )
        )

        currentCoroutineContext().ensureActive()

        val groups = mutableListOf<DuplicateGroup>()
        val groupedIds = mutableSetOf<Long>()

        val imageItems = allMedia.filter { !it.isVideo }
        val hashedImages = mutableListOf<MediaItem>()
        val newCacheEntries = mutableMapOf<Long, String>()
        val totalImagesToHash = imageItems.size

        imageItems.forEachIndexed { index, item ->
            currentCoroutineContext().ensureActive()
            if (index % 15 == 0 || index == totalImagesToHash - 1) {
                onProgress(
                    ScanProgress(
                        processed = index + 1,
                        total = totalImagesToHash,
                        stage = "Strict photo hash ${index + 1}/$totalImagesToHash"
                    )
                )
            }

            val cached = hashCachePrefs.get(item.id, item.sizeBytes, item.dateModifiedSec)
            if (cached != null) {
                hashedImages += item.copy(
                    fullDHash64 = cached.fullDHash64,
                    centerDHash64 = cached.centerDHash64
                )
            } else {
                val computed = computeStrictImageHashes(resolver, item)
                if (computed != null) {
                    hashedImages += computed
                    newCacheEntries[item.id] = hashCachePrefs.serialize(
                        sizeBytes = item.sizeBytes,
                        dateModifiedSec = item.dateModifiedSec,
                        fullDHash64 = computed.fullDHash64,
                        centerDHash64 = computed.centerDHash64
                    )
                }
            }
        }

        hashCachePrefs.putBatch(newCacheEntries)

        val visitedImages = BooleanArray(hashedImages.size)
        for (i in hashedImages.indices) {
            currentCoroutineContext().ensureActive()
            if (visitedImages[i]) continue
            val anchor = hashedImages[i]
            val cluster = mutableListOf(anchor)
            visitedImages[i] = true

            for (j in i + 1 until hashedImages.size) {
                if (visitedImages[j]) continue
                val candidate = hashedImages[j]

                if (!isStrictPhotoMatch(anchor, candidate)) continue

                visitedImages[j] = true
                cluster += candidate
            }

            if (cluster.size > 1) {
                cluster.forEach { groupedIds.add(it.id) }
                val sameSizeAndDims = cluster.all {
                    it.sizeBytes == anchor.sizeBytes &&
                        it.width == anchor.width &&
                        it.height == anchor.height
                }
                val reason = if (sameSizeAndDims) {
                    "Strict Photo Match (Same Visual, Size & Dimensions)"
                } else {
                    "Strict Photo Match (Same Visual, Different Quality/Size)"
                }
                groups += DuplicateGroup(
                    groupId = "photo_${anchor.id}",
                    matchReason = reason,
                    entries = PriorityClassifier.assignRoles(cluster)
                )
            }
        }

        val videoItems = allMedia.filter { it.isVideo && it.durationMs > 0L }
        val hashedVideos = mutableListOf<MediaItem>()
        val totalVideosToHash = videoItems.size

        videoItems.forEachIndexed { index, item ->
            currentCoroutineContext().ensureActive()
            if (index % 5 == 0 || index == totalVideosToHash - 1) {
                onProgress(
                    ScanProgress(
                        processed = index + 1,
                        total = totalVideosToHash,
                        stage = "Strict video check ${index + 1}/$totalVideosToHash"
                    )
                )
            }
            hashedVideos += computeVideoFrameHashes(resolver, item)
        }

        val visitedVideos = BooleanArray(hashedVideos.size)
        for (i in hashedVideos.indices) {
            currentCoroutineContext().ensureActive()
            if (visitedVideos[i]) continue
            val anchor = hashedVideos[i]
            val cluster = mutableListOf(anchor)
            visitedVideos[i] = true

            for (j in i + 1 until hashedVideos.size) {
                if (visitedVideos[j]) continue
                val candidate = hashedVideos[j]

                if (!isStrictVideoMatch(anchor, candidate)) continue

                visitedVideos[j] = true
                cluster += candidate
            }

            if (cluster.size > 1) {
                cluster.forEach { groupedIds.add(it.id) }
                val sameSize = cluster.map { it.sizeBytes }.distinct().size == 1
                val reason = if (sameSize) {
                    "Strict Video Match (Same Frames, Duration & Size)"
                } else {
                    "Strict Video Match (Same Frames & Duration, Different Quality)"
                }
                groups += DuplicateGroup(
                    groupId = "vid_${anchor.id}",
                    matchReason = reason,
                    entries = PriorityClassifier.assignRoles(cluster)
                )
            }
        }

        val topFolders = folderCounts.entries
            .sortedByDescending { it.value }
            .map { it.key }
            .filter { it.isNotEmpty() }
            .take(12)

        return ScanResult(
            groups = groups,
            detectedFolders = topFolders,
            stats = ScanStats(
                totalQueriedImages = totalImages,
                totalQueriedVideos = totalVideos,
                excludedSkippedCount = skippedCount,
                exactMatchedCount = groupedIds.size,
                visualHashedCount = hashedImages.size
            )
        )
    }

    private fun isIncludedInSelectedFolders(
        normalizedPath: String,
        includedFolders: Set<String>
    ): Boolean {
        if (includedFolders.isEmpty()) return true
        if (normalizedPath.isEmpty()) return false
        return includedFolders.any { target ->
            normalizedPath == target || normalizedPath.startsWith("$target/")
        }
    }

    private fun isStrictPhotoMatch(a: MediaItem, b: MediaItem): Boolean {
        if (a.fullDHash64 == 0L || b.fullDHash64 == 0L) return false
        if (a.centerDHash64 == 0L || b.centerDHash64 == 0L) return false

        if (!isSimilarAspectRatio(a, b, maxDiff = 0.03)) return false
        if (!isSimilarDimensions(a, b, maxRatio = 1.25)) return false

        val fullDist = hammingDistance(a.fullDHash64, b.fullDHash64)
        val centerDist = hammingDistance(a.centerDHash64, b.centerDHash64)
        return fullDist <= 1 && centerDist <= 1
    }

    private fun isStrictVideoMatch(a: MediaItem, b: MediaItem): Boolean {
        if (abs(a.durationMs - b.durationMs) > 200L) return false
        if (!isSimilarAspectRatio(a, b, maxDiff = 0.03)) return false
        if (!isSimilarDimensions(a, b, maxRatio = 1.25)) return false

        if (a.sizeBytes <= 0L || b.sizeBytes <= 0L) return false
        val sizeRatio = max(a.sizeBytes, b.sizeBytes).toDouble() / min(a.sizeBytes, b.sizeBytes).toDouble()
        if (sizeRatio > 1.25) return false

        val hasFramesA = a.videoStartHash64 != 0L && a.videoMidHash64 != 0L && a.videoEndHash64 != 0L
        val hasFramesB = b.videoStartHash64 != 0L && b.videoMidHash64 != 0L && b.videoEndHash64 != 0L
        if (hasFramesA && hasFramesB) {
            val startDist = hammingDistance(a.videoStartHash64, b.videoStartHash64)
            val midDist = hammingDistance(a.videoMidHash64, b.videoMidHash64)
            val endDist = hammingDistance(a.videoEndHash64, b.videoEndHash64)
            return startDist <= 2 && midDist <= 2 && endDist <= 2
        }

        return a.sizeBytes == b.sizeBytes && a.width == b.width && a.height == b.height
    }

    private fun isSimilarAspectRatio(a: MediaItem, b: MediaItem, maxDiff: Double): Boolean {
        if (a.width <= 0 || a.height <= 0 || b.width <= 0 || b.height <= 0) return true
        val ratioA = a.width.toDouble() / a.height.toDouble()
        val ratioB = b.width.toDouble() / b.height.toDouble()
        return abs(ratioA - ratioB) <= maxDiff
    }

    private fun isSimilarDimensions(a: MediaItem, b: MediaItem, maxRatio: Double): Boolean {
        if (a.width <= 0 || a.height <= 0 || b.width <= 0 || b.height <= 0) return true
        val wRatio = max(a.width, b.width).toDouble() / min(a.width, b.width).toDouble()
        val hRatio = max(a.height, b.height).toDouble() / min(a.height, b.height).toDouble()
        return wRatio <= maxRatio && hRatio <= maxRatio
    }

    private data class QueryOutcome(
        val items: List<MediaItem>,
        val skipped: Int
    )

    private fun queryImages(
        resolver: ContentResolver,
        exclusionPrefs: FolderExclusionPrefs,
        folderCounts: MutableMap<String, Int>,
        screenshotsOnly: Boolean,
        includedFolders: Set<String>,
        applyExclusions: Boolean
    ): QueryOutcome {
        val list = mutableListOf<MediaItem>()
        var skipped = 0
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.RELATIVE_PATH,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.DATE_MODIFIED
        )

        resolver.query(
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            "${MediaStore.Images.Media.DATE_ADDED} DESC"
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val pathCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.RELATIVE_PATH)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val widthCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
            val heightCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            val modCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_MODIFIED)

            while (cursor.moveToNext()) {
                val relPath = cursor.getString(pathCol) ?: ""
                val normalized = exclusionPrefs.normalizePath(relPath)
                if (normalized.isNotEmpty()) {
                    folderCounts[normalized] = (folderCounts[normalized] ?: 0) + 1
                }
                if (!isIncludedInSelectedFolders(normalized, includedFolders)) {
                    skipped++
                    continue
                }
                if (applyExclusions && exclusionPrefs.isExcluded(relPath)) {
                    skipped++
                    continue
                }

                val id = cursor.getLong(idCol)
                val item = MediaItem(
                    id = id,
                    uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id),
                    displayName = cursor.getString(nameCol) ?: "image_$id",
                    relativePath = relPath,
                    sizeBytes = cursor.getLong(sizeCol),
                    durationMs = 0L,
                    width = cursor.getInt(widthCol),
                    height = cursor.getInt(heightCol),
                    dateAddedSec = cursor.getLong(dateCol),
                    dateModifiedSec = cursor.getLong(modCol),
                    isVideo = false
                )
                if (screenshotsOnly && !PriorityClassifier.isScreenshotLike(item)) {
                    skipped++
                    continue
                }
                list += item
            }
        }
        return QueryOutcome(list, skipped)
    }

    private fun queryVideos(
        resolver: ContentResolver,
        exclusionPrefs: FolderExclusionPrefs,
        folderCounts: MutableMap<String, Int>,
        includedFolders: Set<String>,
        applyExclusions: Boolean
    ): QueryOutcome {
        val list = mutableListOf<MediaItem>()
        var skipped = 0
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.RELATIVE_PATH,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.DATE_MODIFIED
        )

        resolver.query(
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI,
            projection,
            null,
            null,
            "${MediaStore.Video.Media.DATE_ADDED} DESC"
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val pathCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.RELATIVE_PATH)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val widthCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
            val heightCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
            val modCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_MODIFIED)

            while (cursor.moveToNext()) {
                val relPath = cursor.getString(pathCol) ?: ""
                val normalized = exclusionPrefs.normalizePath(relPath)
                if (normalized.isNotEmpty()) {
                    folderCounts[normalized] = (folderCounts[normalized] ?: 0) + 1
                }
                if (!isIncludedInSelectedFolders(normalized, includedFolders)) {
                    skipped++
                    continue
                }
                if (applyExclusions && exclusionPrefs.isExcluded(relPath)) {
                    skipped++
                    continue
                }

                val id = cursor.getLong(idCol)
                list += MediaItem(
                    id = id,
                    uri = ContentUris.withAppendedId(MediaStore.Video.Media.EXTERNAL_CONTENT_URI, id),
                    displayName = cursor.getString(nameCol) ?: "video_$id",
                    relativePath = relPath,
                    sizeBytes = cursor.getLong(sizeCol),
                    durationMs = cursor.getLong(durCol),
                    width = cursor.getInt(widthCol),
                    height = cursor.getInt(heightCol),
                    dateAddedSec = cursor.getLong(dateCol),
                    dateModifiedSec = cursor.getLong(modCol),
                    isVideo = true
                )
            }
        }
        return QueryOutcome(list, skipped)
    }

    private fun computeStrictImageHashes(resolver: ContentResolver, item: MediaItem): MediaItem? {
        return try {
            val orientation = resolver.openInputStream(item.uri)?.use { exifStream ->
                ExifInterface(exifStream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL

            val opts = BitmapFactory.Options().apply { inSampleSize = 1 }
            val rawBitmap = resolver.openInputStream(item.uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            } ?: return null

            val bitmap = applyExifOrientation(rawBitmap, orientation)
            if (bitmap != rawBitmap) rawBitmap.recycle()

            val fullHash = dHash64(bitmap)
            val cropW = (bitmap.width * 0.7f).toInt().coerceAtLeast(9)
            val cropH = (bitmap.height * 0.7f).toInt().coerceAtLeast(8)
            val startX = ((bitmap.width - cropW) / 2).coerceAtLeast(0)
            val startY = ((bitmap.height - cropH) / 2).coerceAtLeast(0)
            val centerBitmap = Bitmap.createBitmap(bitmap, startX, startY, cropW, cropH)
            val centerHash = dHash64(centerBitmap)

            if (centerBitmap != bitmap) centerBitmap.recycle()
            bitmap.recycle()

            item.copy(fullDHash64 = fullHash, centerDHash64 = centerHash)
        } catch (_: Exception) {
            null
        }
    }

    private fun computeVideoFrameHashes(resolver: ContentResolver, item: MediaItem): MediaItem {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(resolver.openFileDescriptor(item.uri, "r")?.fileDescriptor)
            val durUs = max(1L, item.durationMs * 1000L)
            val startUs = min(durUs - 1L, durUs / 10L)
            val midUs = min(durUs - 1L, durUs / 2L)
            val endUs = min(durUs - 1L, (durUs * 9L) / 10L)

            val hStart = retriever.getFrameAtTime(startUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { frame ->
                val h = dHash64(frame)
                if (!frame.isRecycled) frame.recycle()
                h
            } ?: 0L

            val hMid = retriever.getFrameAtTime(midUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { frame ->
                val h = dHash64(frame)
                if (!frame.isRecycled) frame.recycle()
                h
            } ?: 0L

            val hEnd = retriever.getFrameAtTime(endUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)?.let { frame ->
                val h = dHash64(frame)
                if (!frame.isRecycled) frame.recycle()
                h
            } ?: 0L

            item.copy(
                videoStartHash64 = hStart,
                videoMidHash64 = hMid,
                videoEndHash64 = hEnd
            )
        } catch (_: Exception) {
            item
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    private fun applyExifOrientation(bitmap: Bitmap, orientation: Int): Bitmap {
        val matrix = Matrix()
        when (orientation) {
            ExifInterface.ORIENTATION_ROTATE_90 -> matrix.postRotate(90f)
            ExifInterface.ORIENTATION_ROTATE_180 -> matrix.postRotate(180f)
            ExifInterface.ORIENTATION_ROTATE_270 -> matrix.postRotate(270f)
            ExifInterface.ORIENTATION_FLIP_HORIZONTAL -> matrix.preScale(-1f, 1f)
            ExifInterface.ORIENTATION_FLIP_VERTICAL -> matrix.preScale(1f, -1f)
            else -> return bitmap
        }
        return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
    }

    private fun dHash64(source: Bitmap): Long {
        val scaled = Bitmap.createScaledBitmap(source, 9, 8, true)
        var hash = 0L
        var bit = 0
        for (y in 0 until 8) {
            for (x in 0 until 8) {
                val leftLuma = luma(scaled.getPixel(x, y))
                val rightLuma = luma(scaled.getPixel(x + 1, y))
                if (leftLuma > rightLuma) {
                    hash = hash or (1L shl bit)
                }
                bit++
            }
        }
        if (scaled != source) scaled.recycle()
        return hash
    }

    private fun luma(pixel: Int): Int {
        val r = (pixel shr 16) and 0xFF
        val g = (pixel shr 8) and 0xFF
        val b = pixel and 0xFF
        return (r * 299 + g * 587 + b * 114) / 1000
    }

    fun hammingDistance(a: Long, b: Long): Int {
        return abs(java.lang.Long.bitCount(a xor b))
    }
}
