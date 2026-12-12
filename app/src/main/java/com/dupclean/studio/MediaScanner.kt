package com.dupclean.studio

import android.content.ContentResolver
import android.content.ContentUris
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.provider.MediaStore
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

object MediaScanner {

    fun scanDuplicates(
        resolver: ContentResolver,
        exclusionPrefs: FolderExclusionPrefs
    ): List<DuplicateGroup> {
        val allMedia = mutableListOf<MediaItem>()
        allMedia += queryImages(resolver, exclusionPrefs)
        allMedia += queryVideos(resolver, exclusionPrefs)

        val groups = mutableListOf<DuplicateGroup>()
        val usedIds = mutableSetOf<Long>()

        val bySizeAndDuration = allMedia
            .filter { it.sizeBytes > 0L }
            .groupBy { "${it.isVideo}_${it.sizeBytes}_${it.durationMs / 500L}" }

        for ((key, bucket) in bySizeAndDuration) {
            if (bucket.size > 1) {
                bucket.forEach { usedIds.add(it.id) }
                groups += DuplicateGroup(
                    groupId = "exact_$key",
                    matchReason = if (bucket.first().isVideo) {
                        "Exact Byte Size & Video Duration Match"
                    } else {
                        "Exact Byte Size Match"
                    },
                    entries = PriorityClassifier.assignRoles(bucket)
                )
            }
        }

        val remainingImages = allMedia
            .filter { !it.isVideo && it.id !in usedIds }
            .mapNotNull { item -> computeDualDHash(resolver, item) }

        val visited = BooleanArray(remainingImages.size)
        for (i in remainingImages.indices) {
            if (visited[i]) continue
            val anchor = remainingImages[i]
            val cluster = mutableListOf(anchor)
            visited[i] = true

            for (j in i + 1 until remainingImages.size) {
                if (visited[j]) continue
                val candidate = remainingImages[j]
                val fullDist = hammingDistance(anchor.fullDHash64, candidate.fullDHash64)
                val centerDist = hammingDistance(anchor.centerDHash64, candidate.centerDHash64)

                if (fullDist <= 5 && centerDist <= 4) {
                    visited[j] = true
                    cluster += candidate
                }
            }

            if (cluster.size > 1) {
                groups += DuplicateGroup(
                    groupId = "dhash_${anchor.id}",
                    matchReason = "Visual Match (fullDHash64 + centerDHash64)",
                    entries = PriorityClassifier.assignRoles(cluster)
                )
            }
        }

        return groups
    }

    private fun queryImages(
        resolver: ContentResolver,
        exclusionPrefs: FolderExclusionPrefs
    ): List<MediaItem> {
        val list = mutableListOf<MediaItem>()
        val projection = arrayOf(
            MediaStore.Images.Media._ID,
            MediaStore.Images.Media.DISPLAY_NAME,
            MediaStore.Images.Media.RELATIVE_PATH,
            MediaStore.Images.Media.SIZE,
            MediaStore.Images.Media.WIDTH,
            MediaStore.Images.Media.HEIGHT,
            MediaStore.Images.Media.DATE_ADDED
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

            while (cursor.moveToNext()) {
                val relPath = cursor.getString(pathCol) ?: ""
                if (exclusionPrefs.isExcluded(relPath)) continue

                val id = cursor.getLong(idCol)
                list += MediaItem(
                    id = id,
                    uri = ContentUris.withAppendedId(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, id),
                    displayName = cursor.getString(nameCol) ?: "image_$id",
                    relativePath = relPath,
                    sizeBytes = cursor.getLong(sizeCol),
                    durationMs = 0L,
                    width = cursor.getInt(widthCol),
                    height = cursor.getInt(heightCol),
                    dateAddedSec = cursor.getLong(dateCol),
                    isVideo = false
                )
            }
        }
        return list
    }

    private fun queryVideos(
        resolver: ContentResolver,
        exclusionPrefs: FolderExclusionPrefs
    ): List<MediaItem> {
        val list = mutableListOf<MediaItem>()
        val projection = arrayOf(
            MediaStore.Video.Media._ID,
            MediaStore.Video.Media.DISPLAY_NAME,
            MediaStore.Video.Media.RELATIVE_PATH,
            MediaStore.Video.Media.SIZE,
            MediaStore.Video.Media.DURATION,
            MediaStore.Video.Media.WIDTH,
            MediaStore.Video.Media.HEIGHT,
            MediaStore.Video.Media.DATE_ADDED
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

            while (cursor.moveToNext()) {
                val relPath = cursor.getString(pathCol) ?: ""
                if (exclusionPrefs.isExcluded(relPath)) continue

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
                    isVideo = true
                )
            }
        }
        return list
    }

    private fun computeDualDHash(resolver: ContentResolver, item: MediaItem): MediaItem? {
        return try {
            val opts = BitmapFactory.Options().apply { inSampleSize = 4 }
            val bitmap = resolver.openInputStream(item.uri)?.use { stream ->
                BitmapFactory.decodeStream(stream, null, opts)
            } ?: return null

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
