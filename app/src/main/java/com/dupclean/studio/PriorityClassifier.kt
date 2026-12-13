package com.dupclean.studio

enum class SourceRole {
    ORIG_KEEP,
    MARKED_DELETE
}

object PriorityClassifier {

    private val originalKeywords = listOf(
        "dcim/camera",
        "pictures/instagram",
        "instagram",
        "dcim/restored",
        "pictures/saved",
        "download"
    )

    private val screenshotKeywords = listOf(
        "screenshots",
        "screenshot",
        "screenrecorder",
        "screen_recording",
        "screen recording",
        "dcim/screen"
    )

    fun isScreenshotLike(item: MediaItem): Boolean {
        val pathLower = item.relativePath.lowercase()
        val nameLower = item.displayName.lowercase()
        return screenshotKeywords.any { pathLower.contains(it) || nameLower.contains(it) }
    }

    fun scoreOriginality(item: MediaItem): Int {
        val pathLower = item.relativePath.lowercase()
        var score = 0

        if (isScreenshotLike(item)) {
            score -= 100
        }
        if (originalKeywords.any { pathLower.contains(it) }) {
            score += 80
        }

        val pixels = item.width.toLong() * item.height.toLong()
        score += (pixels / 500_000L).toInt().coerceAtMost(40)
        score += (item.sizeBytes / 250_000L).toInt().coerceAtMost(20)

        return score
    }

    fun assignRoles(items: List<MediaItem>): List<DuplicateEntry> {
        val sorted = items.sortedWith(
            compareByDescending<MediaItem> { scoreOriginality(it) }
                .thenBy { it.dateAddedSec }
        )
        return sorted.mapIndexed { index, media ->
            DuplicateEntry(
                media = media,
                role = if (index == 0) SourceRole.ORIG_KEEP else SourceRole.MARKED_DELETE
            )
        }
    }
}
