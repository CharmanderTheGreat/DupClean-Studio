package com.example.mediadeduplicator.model

import android.net.Uri
import java.util.Locale

enum class MediaKind {
    IMAGE,
    VIDEO
}

enum class MediaSourceCategory(
    val badgeLabel: String,
    val priorityRank: Int,
    val description: String
) {
    CAMERA_OR_ORIGINAL(
        badgeLabel = "Camera / Original",
        priorityRank = 100,
        description = "Direct camera capture or original high-res folder"
    ),
    SOCIAL_SAVED(
        badgeLabel = "Instagram / Saved",
        priorityRank = 85,
        description = "Saved directly from Instagram or social media app"
    ),
    DOWNLOADS_OTHER(
        badgeLabel = "Downloads / Other",
        priorityRank = 60,
        description = "Downloaded or shared copy"
    ),
    SCREENSHOT_OR_RECORDING(
        badgeLabel = "Screenshot / ScreenRec",
        priorityRank = 10,
        description = "Screenshot or screen recording (lowest keep priority)"
    )
}

enum class MatchStrictness(
    val label: String,
    val description: String,
    val maxHammingDistance: Int,
    val requireExactBytes: Boolean
) {
    STRICT_EXACT(
        label = "Strict (Exact Size + Duration + Visual)",
        description = "Same byte size, same video duration (within 250ms), and near-identical visual hash (<= 4 bits diff).",
        maxHammingDistance = 4,
        requireExactBytes = true
    ),
    IG_VS_SCREENSHOT_SMART(
        label = "Smart Original vs Screenshot / Re-save",
        description = "Detects Instagram/original saves vs Screenshots or screen recordings (<= 10 bits visual diff, ignores status/nav bar crop edges).",
        maxHammingDistance = 10,
        requireExactBytes = false
    )
}

data class MediaItem(
    val id: Long,
    val uri: Uri,
    val displayName: String,
    val relativePath: String,
    val mimeType: String,
    val kind: MediaKind,
    val sizeBytes: Long,
    val durationMs: Long, // 0L for images
    val width: Int,
    val height: Int,
    val dateAddedSec: Long,
    val fullDHash64: Long, // Full frame 64-bit dHash
    val centerDHash64: Long, // Center-cropped 64-bit dHash (ignores status bar / IG UI overlays)
    val sourceCategory: MediaSourceCategory
) {
    val pixelArea: Long
        get() = width.toLong() * height.toLong()
}

data class DuplicateGroup(
    val groupId: String,
    val kind: MediaKind,
    val items: List<MediaItem>, // Index 0 is always the smart-selected ORIGINAL to keep
    val visualSimilarityPercent: Int,
    val sizeMatches: Boolean,
    val durationMatches: Boolean,
    val matchReason: String
) {
    val reclaimableBytes: Long
        get() = if (items.size > 1) items.drop(1).sumOf { it.sizeBytes } else 0L
}

data class ScanSummary(
    val totalScanned: Int = 0,
    val duplicateGroupsCount: Int = 0,
    val duplicateFilesCount: Int = 0,
    val potentialSavingsBytes: Long = 0L,
    val scanDurationMs: Long = 0L
)

object MediaClassifier {

    /**
     * Classifies whether a file came from Instagram/Saved folders vs Screenshots/ScreenRecorder,
     * independent of whether two files share the exact same filename.
     */
    fun classifySource(relativePath: String, displayName: String): MediaSourceCategory {
        val path = relativePath.lowercase(Locale.US)
        val name = displayName.lowercase(Locale.US)

        val isScreenshotOrRec =
            path.contains("screenshot") ||
                path.contains("screen_recorder") ||
                path.contains("screenrecorder") ||
                path.contains("screen record") ||
                name.startsWith("screenshot_") ||
                name.startsWith("scr_") ||
                name.startsWith("screenrecording_") ||
                name.contains("screenshot")

        if (isScreenshotOrRec) {
            return MediaSourceCategory.SCREENSHOT_OR_RECORDING
        }

        val isInstagramOrSocial =
            path.contains("instagram") ||
                path.contains("ig_") ||
                path.contains("tiktok") ||
                path.contains("facebook") ||
                path.contains("messenger") ||
                path.contains("twitter") ||
                path.contains("x/") ||
                name.startsWith("ig_") ||
                name.contains("instagram")

        if (isInstagramOrSocial) {
            return MediaSourceCategory.SOCIAL_SAVED
        }

        val isCamera =
            path.contains("dcim/camera") ||
                path.contains("dcim/restored") ||
                path.contains("pictures/raw")

        if (isCamera) {
            return MediaSourceCategory.CAMERA_OR_ORIGINAL
        }

        return MediaSourceCategory.DOWNLOADS_OTHER
    }

    /**
     * Ranks which file should be kept as the TRUE ORIGINAL (index 0):
     * 1. Source priority (e.g., Instagram/Saved = 85 beats Screenshot = 10 even if Screenshot was taken earlier!)
     * 2. Higher resolution (pixelArea)
     * 3. Larger byte size (less compressed)
     * 4. Older dateAddedSec as final tie-breaker
     */
    fun originalKeeperComparator(): Comparator<MediaItem> {
        return compareByDescending<MediaItem> { it.sourceCategory.priorityRank }
            .thenByDescending { it.pixelArea }
            .thenByDescending { it.sizeBytes }
            .thenBy { it.dateAddedSec }
    }
}
