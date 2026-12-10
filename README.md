# DupClean Studio v1.2 (Kotlin + Jetpack Compose)

A production-structured Android media duplicate & screenshot cleaner written in **Kotlin** and **Jetpack Compose**.

## Features Included in v1.2
1. **Filename-Independent Detection:** Compares exact byte size, video duration (`MediaStore.Video.Media.DURATION`), and dual 64-bit perceptual difference hashes (`fullDHash64` + `centerDHash64`).
2. **Smart Original (Instagram / Camera) vs Screenshot Ranking:** Automatically promotes Instagram/Saved/Camera files as **ORIG / KEEP** and marks Screenshot / Screen Recording copies for deletion, even if the screenshot was captured earlier.
3. **Side-by-Side Visual Comparison (`SideBySideCompareDialog`):** Tap **Compare** on any group to inspect the Original vs Screenshot/Copy side-by-side (`ContentScale.Fit`) with full resolution, byte size, duration, timestamp, folder path, and instant **Make This Orig** or **Marked Delete** toggles.
4. **Persistent Folder Exclusions (`FolderExclusionBottomSheet`):** Tap the folder icon in the top bar or **Exclude Folders** in the scan card to ignore specific folders (such as `DCIM/Camera`, `Pictures/WhatsApp Images`, or custom folder paths) persisted via `SharedPreferences`.
