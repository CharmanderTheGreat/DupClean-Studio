# DupClean Studio v3 (Kotlin + Jetpack Compose)

Android media duplicate and screenshot cleaner built with Kotlin and Jetpack Compose.

## Version Progression (v2 and v3)

- **v2 (`DupCleanStudio-Kotlin-v2.zip`):** Added automatic source priority classification so Instagram, Saved, and Camera originals are marked as `ORIG / KEEP` while Screenshot and Screen Recording duplicates are marked for deletion, even when a screenshot was captured earlier.
- **v3 (`DupCleanStudio-Kotlin-v3.zip`):** Added side-by-side visual comparison (`SideBySideCompareDialog` with `ContentScale.Fit`, resolution, byte size, duration, date/time, folder path, and instant `Make This Orig` / `Marked Delete` controls) plus persistent folder exclusions (`FolderExclusionBottomSheet` via `SharedPreferences`).

## Project Structure

- `app/build.gradle.kts` — Application build configuration (`versionCode = 4`, `versionName = "3.0.0"`, Compose BOM).
- `app/src/main/AndroidManifest.xml` — Media and legacy storage permissions.
- `app/src/main/java/com/dupclean/studio/MainActivity.kt` — Activity entry point and permission request flow.
- `app/src/main/java/com/dupclean/studio/PriorityClassifier.kt` — Original vs Screenshot/Screen Recording ranking rules.
- `app/src/main/java/com/dupclean/studio/FolderExclusionPrefs.kt` — Persistent folder exclusion storage using `SharedPreferences`.
- `app/src/main/java/com/dupclean/studio/MediaScanner.kt` — MediaStore scanner, byte-size/duration checks, and dual 64-bit perceptual difference hashing (`fullDHash64` + `centerDHash64`).
- `app/src/main/java/com/dupclean/studio/DupCleanScreen.kt` — Compose UI, group cards, `SideBySideCompareDialog`, and `FolderExclusionBottomSheet`.
