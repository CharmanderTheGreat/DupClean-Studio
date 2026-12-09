package com.example.mediadeduplicator.engine

import android.content.ContentResolver
import android.content.ContentUris
import android.os.Build
import android.provider.MediaStore
import com.example.mediadeduplicator.model.DuplicateGroup
import com.example.mediadeduplicator.model.MatchStrictness
import com.example.mediadeduplicator.model.MediaClassifier
import com.example.mediadeduplicator.model.MediaItem
import com.example.mediadeduplicator.model.MediaKind
import com.example.mediadeduplicator.model.MediaSourceCategory
import com.example.mediadeduplicator.model.ScanSummary
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.math.abs

data class ScanOutput(
    val groups: List<DuplicateGroup>,
    val summary: ScanSummary,
    val discoveredFolders: List<String>
)

class MediaScanEngine(private val contentResolver: ContentResolver) {

    suspend fun scanAndGroupDuplicates(
        strictness: MatchStrictness,
        excludedFolders: Set<String> = emptySet(),
        onProgress: (scanned: Int, total: Int, phase: String) -> Unit = { _, _, _ -> }
    ): ScanOutput = withContext(Dispatchers.IO) {
        val startTime = System.currentTimeMillis()

        val allRawImages = queryImages()
        val allRawVideos = queryVideos()

        val discoveredFolders = (allRawImages + allRawVideos)
            .map { it.bucketFolder }
            .distinct()
            .sorted()

        val normalizedExcluded = excludedFolders
            .map { it.trim('/').lowercase(Locale.US) }
            .filter { it.isNotBlank() }

        fun isExcluded(item: MediaItem): Boolean {
            if (normalizedExcluded.isEmpty()) return false
            val folderLower = item.bucketFolder.lowercase(Locale.US)
            return normalizedExcluded.any { ex ->
                folderLower == ex || folderLower.startsWith("$ex/")
            }
        }

        val rawImages = allRawImages.filterNot(::isExcluded)
        val rawVideos = allRawVideos.filterNot(::isExcluded)
        val excludedCount = (allRawImages.size + allRawVideos.size) - (rawImages.size + rawVideos.size)

        val totalCount = rawImages.size + rawVideos.size
        var processed = 0

        val hashedImages = rawImages.map { item ->
            processed++
            onProgress(processed, totalCount, "Analyzing image visual & source...")
            val sig = VisualHasher.computeImageSignature(contentResolver, item.uri)
            item.copy(fullDHash64 = sig.fullHash, centerDHash64 = sig.centerHash)
        }

        val hashedVideos = rawVideos.map { item ->
            processed++
            onProgress(processed, totalCount, "Sampling video frames & duration...")
            val sig = VisualHasher.computeVideoCompositeSignature(
                contentResolver = contentResolver,
                uri = item.uri,
                durationMs = item.durationMs
            )
            item.copy(fullDHash64 = sig.fullHash, centerDHash64 = sig.centerHash)
        }

        onProgress(totalCount, totalCount, "Ranking originals vs screenshots...")

        val imageGroups = groupItems(
            items = hashedImages.filter { it.fullDHash64 != 0L },
            kind = MediaKind.IMAGE,
            strictness = strictness,
            durationToleranceMs = 0L
        )

        val videoGroups = groupItems(
            items = hashedVideos.filter { it.fullDHash64 != 0L },
            kind = MediaKind.VIDEO,
            strictness = strictness,
            durationToleranceMs = if (strictness == MatchStrictness.STRICT_EXACT) 250L else 600L
        )

        val allGroups = (imageGroups + videoGroups)
            .sortedByDescending { it.reclaimableBytes }

        val elapsed = (System.currentTimeMillis() - startTime).coerceAtLeast(1L)
        val summary = ScanSummary(
            totalScanned = totalCount,
            excludedCount = excludedCount,
            duplicateGroupsCount = allGroups.size,
            duplicateFilesCount = allGroups.sumOf { (it.items.size - 1).coerceAtLeast(0) },
            potentialSavingsBytes = allGroups.sumOf { it.reclaimableBytes },
            scanDurationMs = elapsed
        )

        ScanOutput(
            groups = allGroups,
            summary = summary,
            discoveredFolders = discoveredFolders
        )
    }

    private fun groupItems(
        items: List<MediaItem>,
        kind: MediaKind,
        strictness: MatchStrictness,
        durationToleranceMs: Long
    ): List<DuplicateGroup> {
        val visited = BooleanArray(items.size)
        val groups = mutableListOf<DuplicateGroup>()

        for (i in items.indices) {
            if (visited[i]) continue
            val anchor = items[i]
            val cluster = mutableListOf(anchor)
            var bestDistance = 0
            var allSizeMatch = true
            var allDurationMatch = true

            for (j in (i + 1) until items.size) {
                if (visited[j]) continue
                val candidate = items[j]

                val involvesScreenshot =
                    anchor.sourceCategory == MediaSourceCategory.SCREENSHOT_OR_RECORDING ||
                        candidate.sourceCategory == MediaSourceCategory.SCREENSHOT_OR_RECORDING

                val sizeOk = if (strictness.requireExactBytes) {
                    anchor.sizeBytes == candidate.sizeBytes
                } else if (involvesScreenshot) {
                    true
                } else {
                    if (anchor.sizeBytes > 0 && candidate.sizeBytes > 0) {
                        val minS = minOf(anchor.sizeBytes, candidate.sizeBytes).toDouble()
                        val maxS = maxOf(anchor.sizeBytes, candidate.sizeBytes).toDouble()
                        (minS / maxS) >= 0.65
                    } else false
                }

                val durationOk = if (kind == MediaKind.VIDEO) {
                    anchor.durationMs > 0L &&
                        candidate.durationMs > 0L &&
                        abs(anchor.durationMs - candidate.durationMs) <= durationToleranceMs
                } else {
                    true
                }

                val fullDistance = VisualHasher.hammingDistance(anchor.fullDHash64, candidate.fullDHash64)
                val centerDistance = VisualHasher.hammingDistance(anchor.centerDHash64, candidate.centerDHash64)

                val effectiveDistance = if (strictness == MatchStrictness.IG_VS_SCREENSHOT_SMART && involvesScreenshot) {
                    minOf(fullDistance, centerDistance)
                } else {
                    fullDistance
                }

                val visualOk = effectiveDistance <= strictness.maxHammingDistance

                if (sizeOk && durationOk && visualOk) {
                    visited[j] = true
                    cluster.add(candidate)
                    bestDistance = maxOf(bestDistance, effectiveDistance)
                    if (anchor.sizeBytes != candidate.sizeBytes) allSizeMatch = false
                    if (kind == MediaKind.VIDEO && abs(anchor.durationMs - candidate.durationMs) > 100L) {
                        allDurationMatch = false
                    }
                }
            }

            if (cluster.size > 1) {
                visited[i] = true
                val ordered = cluster.sortedWith(MediaClassifier.originalKeeperComparator())
                val keeper = ordered.first()
                val hasScreenshotCopy = ordered.drop(1).any {
                    it.sourceCategory == MediaSourceCategory.SCREENSHOT_OR_RECORDING
                }

                val reason = when {
                    hasScreenshotCopy -> "Keeping ${keeper.sourceCategory.badgeLabel} • Removing Screenshot copy"
                    allSizeMatch -> "Exact size + visual match"
                    else -> "Visual & duration match"
                }

                groups.add(
                    DuplicateGroup(
                        groupId = "${kind.name}_${keeper.id}_${keeper.fullDHash64}",
                        kind = kind,
                        items = ordered,
                        visualSimilarityPercent = VisualHasher.similarityPercent(bestDistance),
                        sizeMatches = allSizeMatch,
                        durationMatches = allDurationMatch,
                        matchReason = reason
                    )
                )
            }
        }

        return groups
    }

    private fun queryImages(): List<MediaItem> {
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Images.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Images.Media.EXTERNAL_CONTENT_URI
        }

        val projection = mutableListOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.MIME_TYPE,
            MediaStore.Images.Media.DATE_ADDED,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            projection.add(MediaStore.Images.Media.RELATIVE_PATH)
        }

        val result = mutableListOf<MediaItem>()
        contentResolver.query(
            collection,
            projection.toTypedArray(),
            null,
            null,
            "${MediaStore.Images.Media.DATE_ADDED} ASC"
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DISPLAY_NAME)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.SIZE)
            val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.MIME_TYPE)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.DATE_ADDED)
            val widthCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.WIDTH)
            val heightCol = cursor.getColumnIndexOrThrow(MediaStore.Images.Media.HEIGHT)
            val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cursor.getColumnIndex(MediaStore.Images.Media.RELATIVE_PATH)
            } else -1

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val size = cursor.getLong(sizeCol)
                if (size <= 0L) continue
                val uri = ContentUris.withAppendedId(collection, id)
                val name = cursor.getString(nameCol) ?: "IMG_$id"
                val relPath = if (relPathCol >= 0) cursor.getString(relPathCol) ?: "" else ""

                result.add(
                    MediaItem(
                        id = id,
                        uri = uri,
                        displayName = name,
                        relativePath = relPath,
                        mimeType = cursor.getString(mimeCol) ?: "image/*",
                        kind = MediaKind.IMAGE,
                        sizeBytes = size,
                        durationMs = 0L,
                        width = cursor.getInt(widthCol),
                        height = cursor.getInt(heightCol),
                        dateAddedSec = cursor.getLong(dateCol),
                        fullDHash64 = 0L,
                        centerDHash64 = 0L,
                        sourceCategory = MediaClassifier.classifySource(relPath, name)
                    )
                )
            }
        }
        return result
    }

    private fun queryVideos(): List<MediaItem> {
        val collection = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL)
        } else {
            MediaStore.Video.Media.EXTERNAL_CONTENT_URI
        }

        val projection = mutableListOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.MIME_TYPE,
            MediaStore.Video.Media.DATE_ADDED,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            projection.add(MediaStore.Video.Media.RELATIVE_PATH)
        }

        val result = mutableListOf<MediaItem>()
        contentResolver.query(
            collection,
            projection.toTypedArray(),
            null,
            null,
            "${MediaStore.Video.Media.DATE_ADDED} ASC"
        )?.use { cursor ->
            val idCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media._ID)
            val nameCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DISPLAY_NAME)
            val sizeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.SIZE)
            val durCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DURATION)
            val mimeCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.MIME_TYPE)
            val dateCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.DATE_ADDED)
            val widthCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.WIDTH)
            val heightCol = cursor.getColumnIndexOrThrow(MediaStore.Video.Media.HEIGHT)
            val relPathCol = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                cursor.getColumnIndex(MediaStore.Video.Media.RELATIVE_PATH)
            } else -1

            while (cursor.moveToNext()) {
                val id = cursor.getLong(idCol)
                val size = cursor.getLong(sizeCol)
                val duration = cursor.getLong(durCol)
                if (size <= 0L || duration <= 0L) continue
                val uri = ContentUris.withAppendedId(collection, id)
                val name = cursor.getString(nameCol) ?: "VID_$id"
                val relPath = if (relPathCol >= 0) cursor.getString(relPathCol) ?: "" else ""

                result.add(
                    MediaItem(
                        id = id,
                        uri = uri,
                        displayName = name,
                        relativePath = relPath,
                        mimeType = cursor.getString(mimeCol) ?: "video/*",
                        kind = MediaKind.VIDEO,
                        sizeBytes = size,
                        durationMs = duration,
                        width = cursor.getInt(widthCol),
                        height = cursor.getInt(heightCol),
                        dateAddedSec = cursor.getLong(dateCol),
                        fullDHash64 = 0L,
                        centerDHash64 = 0L,
                        sourceCategory = MediaClassifier.classifySource(relPath, name)
                    )
                )
            }
        }
        return result
    }
}
