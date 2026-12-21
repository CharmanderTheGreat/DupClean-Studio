package com.dupclean.studio

import android.content.Context
import android.content.Intent
import android.os.Build
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class ScanUiState(
    val isScanning: Boolean = false,
    val progress: ScanProgress? = null,
    val groups: List<DuplicateGroup> = emptyList(),
    val detectedFolders: List<String> = emptyList(),
    val stats: ScanStats? = null
)

object ScanCoordinator {
    private val _state = MutableStateFlow(ScanUiState())
    val state: StateFlow<ScanUiState> = _state.asStateFlow()

    fun startBackgroundScan(
        context: Context,
        screenshotsOnly: Boolean,
        includedFolders: Set<String> = emptySet()
    ) {
        val appContext = context.applicationContext
        val intent = Intent(appContext, MediaScanService::class.java).apply {
            action = MediaScanService.ACTION_START_SCAN
            putExtra(MediaScanService.EXTRA_SCREENSHOTS_ONLY, screenshotsOnly)
            putStringArrayListExtra(MediaScanService.EXTRA_INCLUDED_FOLDERS, ArrayList(includedFolders))
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            appContext.startForegroundService(intent)
        } else {
            appContext.startService(intent)
        }
    }

    fun cancelBackgroundScan(context: Context) {
        val appContext = context.applicationContext
        val intent = Intent(appContext, MediaScanService::class.java).apply {
            action = MediaScanService.ACTION_CANCEL_SCAN
        }
        appContext.startService(intent)
    }

    fun setScanningStarted() {
        _state.update {
            it.copy(
                isScanning = true,
                progress = ScanProgress(0, 0, "Preparing background scan...")
            )
        }
    }

    fun updateProgress(progress: ScanProgress) {
        _state.update {
            it.copy(
                isScanning = true,
                progress = progress
            )
        }
    }

    fun completeScan(result: ScanResult) {
        _state.update {
            it.copy(
                isScanning = false,
                progress = null,
                groups = result.groups,
                detectedFolders = result.detectedFolders,
                stats = result.stats
            )
        }
    }

    fun cancelOrFailScan() {
        _state.update {
            it.copy(
                isScanning = false,
                progress = null
            )
        }
    }

    fun updateGroups(transform: (List<DuplicateGroup>) -> List<DuplicateGroup>) {
        _state.update { current ->
            current.copy(groups = transform(current.groups))
        }
    }
}
