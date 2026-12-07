package com.example.mediadeduplicator.engine

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Paint
import android.graphics.Rect
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.util.Size

data class VisualSignature(
    val fullHash: Long,
    val centerHash: Long
)

/**
 * Generates dual 64-bit perceptual difference hashes (dHash):
 * 1. fullHash: compares the whole frame.
 * 2. centerHash: crops the center 70% region so an Instagram save matches a Screenshot
 *    even when the screenshot includes the phone status bar, navigation bar, or IG top/bottom UI.
 *
 * Filename is intentionally NEVER used in hashing or matching.
 */
object VisualHasher {

    fun computeImageSignature(contentResolver: ContentResolver, uri: Uri): VisualSignature {
        val bitmap = decodeDownsampledBitmap(contentResolver, uri) ?: return VisualSignature(0L, 0L)
        return try {
            VisualSignature(
                fullHash = bitmapToDHash64(bitmap, cropCenter = false),
                centerHash = bitmapToDHash64(bitmap, cropCenter = true)
            )
        } finally {
            if (!bitmap.isRecycled) {
                bitmap.recycle()
            }
        }
    }

    /**
     * Samples 3 frames (20%, 50%, 80% of duration) from a video for both full and center regions.
     */
    fun computeVideoCompositeSignature(
        contentResolver: ContentResolver,
        uri: Uri,
        durationMs: Long
    ): VisualSignature {
        val retriever = MediaMetadataRetriever()
        return try {
            retriever.setDataSource(contentResolver.openFileDescriptor(uri, "r")?.fileDescriptor)
            val safeDuration = durationMs.coerceAtLeast(1000L)
            val fractions = listOf(0.20, 0.50, 0.80)
            val fullHashes = mutableListOf<Long>()
            val centerHashes = mutableListOf<Long>()

            for (fraction in fractions) {
                val timeUs = (safeDuration * fraction * 1000.0).toLong()
                val rawFrame = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                    retriever.getScaledFrameAtTime(
                        timeUs,
                        MediaMetadataRetriever.OPTION_CLOSEST_SYNC,
                        128,
                        128
                    )
                } else {
                    retriever.getFrameAtTime(timeUs, MediaMetadataRetriever.OPTION_CLOSEST_SYNC)
                }

                if (rawFrame != null) {
                    try {
                        fullHashes.add(bitmapToDHash64(rawFrame, cropCenter = false))
                        centerHashes.add(bitmapToDHash64(rawFrame, cropCenter = true))
                    } finally {
                        if (!rawFrame.isRecycled) {
                            rawFrame.recycle()
                        }
                    }
                }
            }

            VisualSignature(
                fullHash = if (fullHashes.isEmpty()) 0L else combineHashesByMajorityVote(fullHashes),
                centerHash = if (centerHashes.isEmpty()) 0L else combineHashesByMajorityVote(centerHashes)
            )
        } catch (_: Exception) {
            VisualSignature(0L, 0L)
        } finally {
            try {
                retriever.release()
            } catch (_: Exception) {
            }
        }
    }

    fun hammingDistance(hashA: Long, hashB: Long): Int {
        return java.lang.Long.bitCount(hashA xor hashB)
    }

    fun similarityPercent(distance: Int): Int {
        val clamped = distance.coerceIn(0, 64)
        return (((64 - clamped) / 64.0) * 100.0).toInt()
    }

    private fun decodeDownsampledBitmap(contentResolver: ContentResolver, uri: Uri): Bitmap? {
        return try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                contentResolver.loadThumbnail(uri, Size(160, 160), null)
            } else {
                contentResolver.openInputStream(uri)?.use { stream ->
                    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeStream(stream, null, bounds)
                    val sampleSize = calculateInSampleSize(bounds.outWidth, bounds.outHeight, 160, 160)
                    contentResolver.openInputStream(uri)?.use { fullStream ->
                        val opts = BitmapFactory.Options().apply { inSampleSize = sampleSize }
                        BitmapFactory.decodeStream(fullStream, null, opts)
                    }
                }
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun calculateInSampleSize(width: Int, height: Int, reqWidth: Int, reqHeight: Int): Int {
        var inSampleSize = 1
        if (height > reqHeight || width > reqWidth) {
            val halfHeight = height / 2
            val halfWidth = width / 2
            while ((halfHeight / inSampleSize) >= reqHeight && (halfWidth / inSampleSize) >= reqWidth) {
                inSampleSize *= 2
            }
        }
        return inSampleSize.coerceAtLeast(1)
    }

    private fun bitmapToDHash64(source: Bitmap, cropCenter: Boolean): Long {
        val gridWidth = 9
        val gridHeight = 8
        val resized = Bitmap.createBitmap(gridWidth, gridHeight, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(resized)
        val paint = Paint(Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(ColorMatrix().apply { setSaturation(0f) })
        }

        val srcRect = if (cropCenter && source.width >= 20 && source.height >= 20) {
            // Focus on middle 70% vertically and 80% horizontally to strip phone status bars / IG headers
            val marginX = (source.width * 0.10f).toInt()
            val marginY = (source.height * 0.15f).toInt()
            Rect(marginX, marginY, source.width - marginX, source.height - marginY)
        } else {
            Rect(0, 0, source.width, source.height)
        }

        val dstRect = Rect(0, 0, gridWidth, gridHeight)
        canvas.drawBitmap(source, srcRect, dstRect, paint)

        val pixels = IntArray(gridWidth * gridHeight)
        resized.getPixels(pixels, 0, gridWidth, 0, 0, gridWidth, gridHeight)
        if (!resized.isRecycled) {
            resized.recycle()
        }

        var hash = 0L
        var bitIndex = 0
        for (y in 0 until gridHeight) {
            val rowOffset = y * gridWidth
            for (x in 0 until gridWidth - 1) {
                val leftLuma = pixels[rowOffset + x] and 0xFF
                val rightLuma = pixels[rowOffset + x + 1] and 0xFF
                if (leftLuma > rightLuma) {
                    hash = hash or (1L shl bitIndex)
                }
                bitIndex++
            }
        }
        return hash
    }

    private fun combineHashesByMajorityVote(hashes: List<Long>): Long {
        var result = 0L
        val threshold = hashes.size / 2.0
        for (bit in 0 until 64) {
            val mask = 1L shl bit
            val ones = hashes.count { (it and mask) != 0L }
            if (ones > threshold) {
                result = result or mask
            }
        }
        return result
    }
}
