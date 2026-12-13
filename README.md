# DupClean Studio v3.1 (Kotlin + Jetpack Compose)

Android media duplicate and screenshot cleaner built with Kotlin and Jetpack Compose.

## Version Progression (v2, v3, v3.1)

- **v2 (`DupCleanStudio-Kotlin-v2.zip`):** Added automatic source priority classification so Instagram, Saved, and Camera originals are marked as `ORIG / KEEP` while Screenshot and Screen Recording duplicates are marked for deletion, even when a screenshot was captured earlier.
- **v3 (`DupCleanStudio-Kotlin-v3.zip`):** Added side-by-side visual comparison (`SideBySideCompareDialog` with `ContentScale.Fit`, resolution, byte size, duration, date/time, folder path, and instant `Make This Orig` / `Marked Delete` controls) plus persistent folder exclusions (`FolderExclusionBottomSheet` via `SharedPreferences`).
- **v3.1 (`DupCleanStudio-Kotlin-v3.1-buildable.zip`):** Added video duration clustering precision (`abs(durationA - durationB) <= 500ms` within exact byte-size buckets), EXIF orientation normalization before dual 64-bit dHash computation, local persistent hash cache (`HashCachePrefs`), Android 8-10 delete fallback (`RecoverableSecurityException` and legacy `ContentResolver.delete`), live scan progress with cancel support, filter tabs (`All`, `Photos`, `Videos`, `Screenshots`), reclaimable storage counter, detected folder suggestions in `FolderExclusionBottomSheet`, multi-copy pagination inside `SideBySideCompareDialog`, and root Gradle build scripts for direct VS Code terminal builds.

## Project Structure

- `settings.gradle.kts`, `build.gradle.kts`, `gradle.properties` — Root Gradle project and plugin configuration.
- `build-and-install.bat` — One-click Windows build and ADB install script for VS Code terminal.
- `app/build.gradle.kts` — Application build configuration (`versionCode = 5`, `versionName = "3.1.0"`, `androidx.exifinterface`, Compose BOM).
- `app/src/main/AndroidManifest.xml` — Media and legacy storage permissions.
- `app/src/main/java/com/dupclean/studio/MainActivity.kt` — Activity entry point and runtime permission request flow.
- `app/src/main/java/com/dupclean/studio/PriorityClassifier.kt` — Original vs Screenshot/Screen Recording ranking rules.
- `app/src/main/java/com/dupclean/studio/FolderExclusionPrefs.kt` — Persistent folder exclusion storage using `SharedPreferences`.
- `app/src/main/java/com/dupclean/studio/HashCachePrefs.kt` — Persistent perceptual hash cache keyed by media ID, modified timestamp, and byte size.
- `app/src/main/java/com/dupclean/studio/MediaScanner.kt` — MediaStore scanner, exact byte-size + duration tolerance matching, EXIF-corrected dual 64-bit perceptual difference hashing (`fullDHash64` + `centerDHash64`), and progress callbacks.
- `app/src/main/java/com/dupclean/studio/DupCleanScreen.kt` — Compose UI, filter chips, reclaimable storage counter, scan progress/cancel bar, multi-copy `SideBySideCompareDialog`, and `FolderExclusionBottomSheet`.
