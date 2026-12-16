package com.dupclean.studio

import android.content.ContentResolver
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlin.math.abs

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
    val centerDHash64: Long = 0L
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
        onProgress: (ScanProgress) -> Unit = {}
    ): ScanResult {
        onProgress(ScanProgress(0, 0, "Querying MediaStore..."))
        val folderCounts = mutableMapOf<String, Int>()
        var skippedCount = 0

        val imageQuery = queryImages(resolver, exclusionPrefs, folderCounts, screenshotsOnly)
        val videoQuery = if (screenshotsOnly) {
            QueryOutcome(emptyList(), 0)
        } else {
            queryVideos(resolver, exclusionPrefs, folderCounts)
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
                        stage = "Visual hash ${index + 1}/$totalImagesToHash (Photos: $totalImages, Videos: $totalVideos)"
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
                val computed = computeDualDHash(resolver, item)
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
                val fullDist = hammingDistance(anchor.fullDHash64, candidate.fullDHash64)
                val centerDist = hammingDistance(anchor.centerDHash64, candidate.centerDHash64)

                // Matches same visual content even when sizeBytes or resolution differs
                if (fullDist <= 6 && centerDist <= 5) {
                    visitedImages[j] = true
                    cluster += candidate
                }
            }

            if (cluster.size > 1) {
                cluster.forEach { groupedIds.add(it.id) }
                val distinctSizes = cluster.map { it.sizeBytes }.distinct().size
                val reason = if (distinctSizes == 1) {
                    "Visual Match (Same Size & Content)"
                } else {
                    "Visual Match (Different Size / Quality)"
                }
                groups += DuplicateGroup(
                    groupId = "dhash_${anchor.id}",
                    matchReason = reason,
                    entries = PriorityClassifier.assignRoles(cluster)
                )
            }
        }

        val videoItems = allMedia.filter { it.isVideo }
        val videosByDuration = videoItems
            .filter { it.durationMs > 0L }
            .sortedBy { it.durationMs }

        if (videosByDuration.isNotEmpty()) {
            val visitedVideos = BooleanArray(videosByDuration.size)
            for (i in videosByDuration.indices) {
                currentCoroutineContext().ensureActive()
                if (visitedVideos[i]) continue
                val anchor = videosByDuration[i]
                val cluster = mutableListOf(anchor)
                visitedVideos[i] = true

                for (j in i + 1 until videosByDuration.size) {
                    if (visitedVideos[j]) continue
                    val candidate = videosByDuration[j]
                    val sameDuration = abs(candidate.durationMs - anchor.durationMs) <= 600L
                    val sameAspect = if (anchor.width > 0 && anchor.height > 0 && candidate.width > 0 && candidate.height > 0) {
                        val r1 = anchor.width.toDouble() / anchor.height.toDouble()
                        val r2 = candidate.width.toDouble() / candidate.height.toDouble()
                        abs(r1 - r2) <= 0.15
                    } else {
                        true
                    }
                    if (sameDuration && sameAspect) {
                        visitedVideos[j] = true
                        cluster += candidate
                    }
                }

                if (cluster.size > 1) {
                    cluster.forEach { groupedIds.add(it.id) }
                    val distinctSizes = cluster.map { it.sizeBytes }.distinct().size
                    val reason = if (distinctSizes == 1) {
                        "Video Match (Same Duration & Size)"
                    } else {
                        "Video Match (Same Duration, Different Quality/Size)"
                    }
                    groups += DuplicateGroup(
                        groupId = "vid_${anchor.id}",
                        matchReason = reason,
                        entries = PriorityClassifier.assignRoles(cluster)
                    )
                }
            }
        }

        val remainingBySize = allMedia
            .filter { it.id !in groupedIds && it.sizeBytes > 0L }
            .groupBy { "${it.isVideo}_${it.sizeBytes}" }

        for ((key, bucket) in remainingBySize) {
            if (bucket.size <= 1) continue
            bucket.forEach { groupedIds.add(it.id) }
            groups += DuplicateGroup(
                groupId = "size_$key",
                matchReason = "Same Byte Size Match",
                entries = PriorityClassifier.assignRoles(bucket)
            )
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

    private data class QueryOutcome(
        val items: List<MediaItem>,
        val skipped: Int
    )

    private fun queryImages(
        resolver: ContentResolver,
        exclusionPrefs: FolderExclusionPrefs,
        folderCounts: MutableMap<String, Int>,
        screenshotsOnly: Boolean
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
                if (exclusionPrefs.isExcluded(relPath)) {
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
        folderCounts: MutableMap<String, Int>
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
                if (exclusionPrefs.isExcluded(relPath)) {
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

    private fun computeDualDHash(resolver: ContentResolver, item: MediaItem): MediaItem? {
        return try {
            val orientation = resolver.openInputStream(item.uri)?.use { exifStream ->
                ExifInterface(exifStream).getAttributeInt(
                    ExifInterface.TAG_ORIENTATION,
                    ExifInterface.ORIENTATION_NORMAL
                )
            } ?: ExifInterface.ORIENTATION_NORMAL

            val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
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
