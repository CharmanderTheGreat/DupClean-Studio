# DupClean Studio v1.1 (Kotlin + Jetpack Compose)

A production-structured Android media duplicate & screenshot cleaner written in **Kotlin** and **Jetpack Compose**.

## Smart Original vs Screenshot Rules
- **Instagram / Saved Priority Over Screenshots:** Even if you took a screenshot (`Pictures/Screenshots`) *before* saving the post directly from Instagram (`Pictures/Instagram` or `Movies/Instagram`), `MediaClassifier` ranks the Instagram/Camera/Original file higher (`priorityRank = 85..100`) than Screenshots (`priorityRank = 10`).
- **Center-Cropped Visual Hashing (`centerDHash64`):** Screenshots include your phone's status bar, navigation bar, and Instagram UI chrome, and have different byte sizes. `VisualHasher` computes both a full-frame `dHash` and a center-cropped `dHash` (middle 70% height x 80% width) so the saved IG media and the screenshot match visually.
- **Strict Mode Still Available:** Switch to `Strict (Exact Size + Duration + Visual)` anytime when you only want bit-for-bit/exact byte-size matches.
- **Manual Override (`Set Orig`):** Tap **Set Orig** on any item inside a group if you ever want to swap which file stays protected.
