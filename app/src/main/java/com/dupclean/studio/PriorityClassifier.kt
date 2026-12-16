package com.dupclean.studio

enum class SourceRole {
    ORIG_KEEP,
    MARKED_DELETE
}

object PriorityClassifier {

    fun isScreenshotLike(item: MediaItem): Boolean {
        val path = item.relativePath.lowercase()
        val name = item.displayName.lowercase()
        return path.contains("screenshot") ||
            path.contains("screen_recorder") ||
            path.contains("screenrecording") ||
            path.contains("screen recording") ||
            name.startsWith("screenshot") ||
            name.startsWith("scr_") ||
            name.startsWith("screenrecording")
    }

    private fun isLowQualityVariantName(item: MediaItem): Boolean {
        val name = item.displayName.lowercase()
        val path = item.relativePath.lowercase()
        return name.contains("thumb") ||
            name.contains("mini") ||
            name.contains("low") ||
            name.contains("compressed") ||
            path.contains("thumbnails")
    }

    private fun folderTieBreakerScore(item: MediaItem): Int {
        val path = item.relativePath.lowercase()
        return when {
            isLowQualityVariantName(item) -> 5
            isScreenshotLike(item) -> 20
            path.contains("dcim/camera") -> 100
            path.contains("pictures/instagram") -> 90
            path.contains("pictures/facebook") || path.contains("pictures/messenger") -> 85
            path.contains("saved") || path.contains("download") -> 80
            path.contains("whatsapp") || path.contains("telegram") || path.contains("viber") -> 70
            else -> 60
        }
    }

    fun assignRoles(items: List<MediaItem>): List<DuplicateEntry> {
        if (items.isEmpty()) return emptyList()
        val sorted = items.sortedWith(
            compareByDescending<MediaItem> { it.width.toLong() * it.height.toLong() }
                .thenByDescending { it.sizeBytes }
                .thenByDescending { folderTieBreakerScore(it) }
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
