# DupClean Studio

DupClean Studio is an Android utility application built with Kotlin and Jetpack Compose for identifying, comparing, and removing duplicate photos, videos, and screenshots on local storage. It combines exact byte-size and duration checks with perceptual difference hashing (`dHash`) and directory exclusion rules to reclaim storage safely.

## Overview

Mobile galleries accumulate duplicate media from messaging applications, downloads, burst photography, and screen recordings. DupClean Studio streamlines cleanup by grouping identical or visually similar files, automatically designating the highest-quality original to keep, and offering side-by-side inspection before deletion via Android MediaStore APIs.

## Key Features

* **Dual-Stage Duplicate Detection**: Performs exact-match grouping by file byte size and video duration tolerance, followed by EXIF-aware perceptual hashing (`fullDHash64` and `centerDHash64`) with persistent hash caching.
* **Automated Priority Classification**: Ranks media items by folder source priority, resolution, file size, and creation timestamp to assign `ORIG_KEEP` and `MARKED_DELETE` roles automatically.
* **Visual-First Grid & Side-by-Side Comparison**: Displays a pinned original tile alongside horizontally scrollable duplicate candidates sorted by hierarchy, with a centered `Compare` trigger for pinch-to-zoom photo inspection and full-screen playback.
* **Viewport-Synced Video Previews**: Automatically plays visible duplicate video groups in sync based on `LazyListState` visibility and pauses/resets playback when scrolled off-screen or covered by overlays.
* **Folder Exclusions & Pre-Scan Filters**: Supports persistent directory exclusions, quick folder skip chips, and a `Screenshots Only` scan mode.
* **Scoped Storage Compliant Deletion**: Uses `MediaStore.createDeleteRequest` on Android 11+ and `RecoverableSecurityException` handling on Android 10 for batch removal.

## Tech Stack

* **Language**: Kotlin 1.9
* **UI Framework**: Jetpack Compose (Material 3, Compose BOM 2024.06.00)
* **Media & Video Playback**: AndroidX Media3 (`media3-exoplayer`, `media3-ui`)
* **Image & Video Frame Loading**: Coil (`coil-compose`, `coil-video`)
* **Metadata & Storage**: AndroidX ExifInterface, Android MediaStore API, SharedPreferences
* **Build System**: Gradle 8.9 (Kotlin DSL), Android Gradle Plugin 8.5.2 (Compile/Target SDK 34, Min SDK 24)

## Project Structure

```text
DupClean-Studio/
├── app/
│   ├── build.gradle.kts                  # App-level dependencies and SDK configuration
│   └── src/main/
│       ├── AndroidManifest.xml           # Media permissions and MainActivity declaration
│       └── java/com/dupclean/studio/
│           ├── MainActivity.kt           # Entry point and runtime media permission gate
│           ├── DupCleanScreen.kt         # Main Compose UI, synced video grid, compare & fullscreen dialogs
│           ├── MediaScanner.kt           # MediaStore queries, exact matching, and dual dHash engine
│           ├── PriorityClassifier.kt     # Heuristic ranking for ORIG_KEEP vs. MARKED_DELETE roles
│           ├── HashCachePrefs.kt         # Persistent cache for computed perceptual image hashes
│           └── FolderExclusionPrefs.kt   # Persistent storage for user-excluded directory paths
├── build.gradle.kts                      # Root Gradle plugin definitions
├── settings.gradle.kts                   # Module and repository configuration
└── gradle.properties                     # JVM and AndroidX build flags
```

## Build and Run

Ensure `ANDROID_HOME` points to your Android SDK and a device is connected via USB or Wireless ADB (`adb devices`).

```cmd
cd /d "%USERPROFILE%\Desktop\DupClean-Studio"
set "ANDROID_HOME=C:\Sdk"
set "GRADLE_HOME=C:\Gradle\gradle-8.9"
set "GRADLE_OPTS=-Dorg.gradle.daemon=false"
call C:\Gradle\gradle-8.9\bin\gradle.bat installDebug && adb shell am start -n com.dupclean.studio/.MainActivity
```

## Development & Edit Logs

* **2026-12-05 — Project Initialization & Repository Setup**
  * Set up the repository baseline, Gradle Kotlin DSL configuration, and initial project documentation (`README.md`).
* **2026-12-06 — Core Architecture & MediaStore Query Pipeline**
  * Established the Android application module structure and implemented initial `MediaStore` querying for local image and video discovery.
* **2026-12-07 — Exact Match & Perceptual Hashing Engine**
  * Implemented exact byte-size/duration grouping and perceptual difference hashing (`dHash`) for visually similar duplicate detection.
* **2026-12-08 — Priority Classification & Keep/Delete Heuristics**
  * Added `PriorityClassifier` to rank candidates by folder source, resolution, file size, and timestamp for automatic `ORIG_KEEP` selection.
* **2026-12-09 — Preview UI & Batch Cleanup Controls**
  * Built the duplicate group preview layout and batch deletion selection workflow using `MediaStore` delete requests.
* **2026-12-10 — File Handling Safety & Edge-Case Detection**
  * Improved URI permission safety, screenshot detection heuristics, and edge-case handling for empty or malformed media entries.
* **2026-12-11 — v1 Release Build & Repository Consolidation**
  * Finalized the v1 release build configuration, formatting utilities, and repository consolidation.
* **2026-12-12 — Side-by-Side Comparison & Folder Exclusions**
  * Added the side-by-side comparison dialog, `FolderExclusionPrefs`, and preset/custom directory exclusion controls.
* **2026-12-13 — Hash Cache, EXIF Normalization & Legacy Delete Support**
  * Added `HashCachePrefs` for faster repeat scans, EXIF orientation normalization during `dHash` computation, live scan progress indicators, and Android 10 `RecoverableSecurityException` delete support.
* **2026-12-14 — Video Frame Thumbnails, Manual Scan & Runtime Permissions**
  * Registered `VideoFrameDecoder.Factory()` in Coil for video frame thumbnails, integrated Media3 `ExoPlayer` for inline/full-screen playback, switched to explicit manual **Scan Now** controls with compact stats, and added Android 13/14+ runtime permission gating in `MainActivity.kt`.
* **2026-12-15 — Viewport-Synced Video Previews & Visual-First Grid**
  * Replaced manual grid play buttons with `LazyListState` visibility-aware playback that auto-plays visible duplicate videos in sync and pauses/resets when off-screen, pinned `ORIG / KEEP` on the left with horizontally scrollable ranked duplicates on the right, and added a single centered `Compare` pill.
* **2026-12-16 — Unselect Controls, Lighter Previews & Cleanup Summary**
  * Added per-item delete selection toggling (`DEL` vs `KEEP`), a per-group `Unselect All` button, post-cleanup deleted count and reclaimed storage feedback, ~550ms long-press synced video playback with safer `ExoPlayer` reuse, and capped Coil thumbnail sizes (`crossfade(false)`).
* **2026-12-17 — Strict Visual/Video Matching & Quality-First Roles
  * Tightened photo `dHash64` matching (`fullDist <= 1 && centerDist <= 1` with aspect ratio and dimension ratio checks), added duration/resolution/size-ratio and start/mid/end frame hash verification for videos, and updated PriorityClassifier to prioritize higher quality (`width * height`, then `sizeBytes`) for `ORIG_KEEP` and mark lower-quality copie# DupClean Studio

Android duplicate photo and video cleaner built with Kotlin and Jetpack Compose.

## Key Features
- **Strict Duplicate Detection (`MediaScanner.kt`):**
  - Photos use full-image and center-crop `dHash64` distances (`fullDist <= 1 && centerDist <= 1`) alongside aspect-ratio (`<= 0.03`) and dimension-ratio (`<= 1.25`) checks.
  - Videos check duration tolerance (`<= 200ms`), aspect ratio (`<= 0.03`), dimension ratio (`<= 1.25`), byte-size ratio (`<= 1.25`), and extracted start/mid/end frame `dHash64` distances (`<= 2`) via `MediaMetadataRetriever`.
- **Quality-First Role Assignment (`PriorityClassifier.kt`):** Prioritizes higher resolution (`width * height`) and larger file size (`sizeBytes`) for `ORIG_KEEP`, with folder and filename heuristics as tie-breakers.
- **Direct Check-Circle Selection & Side-by-Side Comparison (`DupCleanScreen.kt`):** Each tile has a tap-to-toggle check circle (`SelectDeleteCircle`) so you can directly choose which items (`ORIG` or duplicates) to delete, plus a side-by-side comparison dialog, fullscreen zoom/pan preview, and long-press muted synced video playback.
- **Target Folder Selection & Folder Exceptions:** Select specific target folders (e.g., 3 folders) to scan only those folders, or keep `All Folders` with `Exceptions` (`FolderExclusionPrefs`) for excluded directories.
- **Persistent Background Scan (`MediaScanService.kt` & `ScanCoordinator.kt`):** Runs scans in a data-sync foreground service with a `PARTIAL_WAKE_LOCK` and live notification progress bar (`processed/total` and percentage) so progress continues across Home, Back navigation, and screen-off states.

## Development & Edit Logs

* **2026-12-05 — Project Initialization & Repository Setup**
  * Set up the repository baseline, Gradle Kotlin DSL configuration, and initial project documentation (`README.md`).
* **2026-12-06 — Core Architecture & MediaStore Query Pipeline**
  * Established the Android application module structure and implemented initial `MediaStore` querying for local image and video discovery.
* **2026-12-07 — Exact Match & Perceptual Hashing Engine**
  * Implemented exact byte-size/duration grouping and perceptual difference hashing (`dHash`) for visually similar duplicate detection.
* **2026-12-08 — Priority Classification & Keep/Delete Heuristics**
  * Added `PriorityClassifier` to rank candidates by folder source, resolution, file size, and timestamp for automatic `ORIG_KEEP` selection.
* **2026-12-09 — Preview UI & Batch Cleanup Controls**
  * Built the duplicate group preview layout and batch deletion selection workflow using `MediaStore` delete requests.
* **2026-12-10 — File Handling Safety & Edge-Case Detection**
  * Improved URI permission safety, screenshot detection heuristics, and edge-case handling for empty or malformed media entries.
* **2026-12-11 — v1 Release Build & Repository Consolidation**
  * Finalized the v1 release build configuration, formatting utilities, and repository consolidation.
* **2026-12-12 — Side-by-Side Comparison & Folder Exclusions**
  * Added the side-by-side comparison dialog, `FolderExclusionPrefs`, and preset/custom directory exclusion controls.
* **2026-12-13 — Hash Cache, EXIF Normalization & Legacy Delete Support**
  * Added `HashCachePrefs` for faster repeat scans, EXIF orientation normalization during `dHash` computation, live scan progress indicators, and Android 10 `RecoverableSecurityException` delete support.
* **2026-12-14 — Video Frame Thumbnails, Manual Scan & Runtime Permissions**
  * Registered `VideoFrameDecoder.Factory()` in Coil for video frame thumbnails, integrated Media3 `ExoPlayer` for inline/full-screen playback, switched to explicit manual **Scan Now** controls with compact stats, and added Android 13/14+ runtime permission gating in `MainActivity.kt`.
* **2026-12-15 — Viewport-Synced Video Previews & Visual-First Grid**
  * Replaced manual grid play buttons with `LazyListState` visibility-aware playback that auto-plays visible duplicate videos in sync and pauses/resets when off-screen, pinned `ORIG / KEEP` on the left with horizontally scrollable ranked duplicates on the right, and added a single centered `Compare` pill.
* **2026-12-16 — Per-Item Delete Selection, Lighter Previews & Cleanup Summary**
  * Added per-item delete selection toggling, post-cleanup deleted count and reclaimed storage feedback, ~550ms long-press synced video playback with safer `ExoPlayer` reuse, and capped Coil thumbnail sizes (`crossfade(false)`).
* **2026-12-17 — Strict Visual/Video Matching & Quality-First Roles**
  * Tightened photo `dHash64` matching (`fullDist <= 1 && centerDist <= 1` with aspect ratio and dimension ratio checks), added duration/resolution/size-ratio and start/mid/end frame hash verification for videos, and updated `PriorityClassifier` to prioritize higher quality (`width * height`, then `sizeBytes`) for `ORIG_KEEP`.
* **2026-12-18 — README & Development Logs Update**
  * Updated `README.md` with feature documentation and chronological `Development & Edit Logs` entries.
* **2026-12-19 — Background Foreground Scan, Check Circles & Target Folders**
  * Moved scanning into `MediaScanService` with `ScanCoordinator`, `PARTIAL_WAKE_LOCK`, and a live notification progress bar (`processed/total`), replaced group action buttons with per-tile check circles (`SelectDeleteCircle`), and added selectable target folders (`includedFolders`) alongside folder exceptions.
s for deletion.
* **2026-12-20 — Persistent Background Foreground-Service Scanning & Live Notification Banner**
  * Moved duplicate scanning into `MediaScanService` backed by a `PARTIAL_WAKE_LOCK` and singleton `ScanCoordinator` state so scans continue uninterrupted across Home, Back navigation, and screen-off states, while displaying a live notification progress bar with item count (`processed/total`), percentage, and completion summary.
