package com.example.mediadeduplicator.ui

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.mediadeduplicator.data.DeletionResult
import com.example.mediadeduplicator.data.MediaDeletionManager
import com.example.mediadeduplicator.engine.MediaScanEngine
import com.example.mediadeduplicator.model.DuplicateGroup
import com.example.mediadeduplicator.model.MatchStrictness
import com.example.mediadeduplicator.model.MediaKind
import com.example.mediadeduplicator.model.MediaSourceCategory
import com.example.mediadeduplicator.model.ScanSummary
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

enum class MediaFilter {
    ALL,
    IG_VS_SCREENSHOT,
    IMAGES,
    VIDEOS
}

data class DeduplicatorUiState(
    val isScanning: Boolean = false,
    val scanProgress: Float = 0f,
    val scanPhase: String = "Ready to scan gallery",
    val strictness: MatchStrictness = MatchStrictness.IG_VS_SCREENSHOT_SMART,
    val filter: MediaFilter = MediaFilter.ALL,
    val groups: List<DuplicateGroup> = emptyList(),
    val summary: ScanSummary = ScanSummary(),
    val selectedForDeletion: Set<Uri> = emptySet(),
    val pendingConsentUris: Set<Uri> = emptySet(),
    val pendingIntentSender: android.content.IntentSender? = null,
    val statusMessage: String? = null
)

class DeduplicatorViewModel(application: Application) : AndroidViewModel(application) {

    private val scanEngine = MediaScanEngine(application.contentResolver)
    private val deletionManager = MediaDeletionManager(application.contentResolver)

    private val _uiState = MutableStateFlow(DeduplicatorUiState())
    val uiState: StateFlow<DeduplicatorUiState> = _uiState.asStateFlow()

    fun setStrictness(strictness: MatchStrictness) {
        _uiState.update { it.copy(strictness = strictness) }
    }

    fun setFilter(filter: MediaFilter) {
        _uiState.update { it.copy(filter = filter) }
    }

    fun startScan() {
        val currentStrictness = _uiState.value.strictness
        viewModelScope.launch {
            _uiState.update {
                it.copy(
                    isScanning = true,
                    scanProgress = 0f,
                    scanPhase = "Querying media library...",
                    statusMessage = null
                )
            }

            val output = scanEngine.scanAndGroupDuplicates(currentStrictness) { scanned, total, phase ->
                val ratio = if (total > 0) scanned.toFloat() / total.toFloat() else 0f
                _uiState.update {
                    it.copy(
                        scanProgress = ratio.coerceIn(0f, 1f),
                        scanPhase = "$phase ($scanned/$total)"
                    )
                }
            }

            // Index 0 is the ranked Original (e.g., Instagram/Saved/Camera); drop(1) selects Screenshots & copies
            val defaultSelection = output.groups
                .flatMap { group -> group.items.drop(1).map { it.uri } }
                .toSet()

            _uiState.update {
                it.copy(
                    isScanning = false,
                    scanProgress = 1f,
                    scanPhase = "Scan complete",
                    groups = output.groups,
                    summary = output.summary,
                    selectedForDeletion = defaultSelection,
                    statusMessage = if (output.groups.isEmpty()) {
                        "No duplicate images or videos matched your criteria."
                    } else {
                        "Found ${output.groups.size} duplicate groups (${FormatUtils.formatBytes(output.summary.potentialSavingsBytes)} reclaimable)."
                    }
                )
            }
        }
    }

    fun toggleSelection(uri: Uri) {
        _uiState.update { state ->
            val next = if (uri in state.selectedForDeletion) {
                state.selectedForDeletion - uri
            } else {
                state.selectedForDeletion + uri
            }
            state.copy(selectedForDeletion = next)
        }
    }

    /**
     * Allows user to manually promote any item in a group to be the kept original (index 0)
     * and auto-checks the remaining copies (such as screenshots).
     */
    fun promoteItemAsOriginal(groupId: String, keeperUri: Uri) {
        _uiState.update { state ->
            var newSelection = state.selectedForDeletion
            val updatedGroups = state.groups.map { group ->
                if (group.groupId != groupId) {
                    group
                } else {
                    val chosen = group.items.find { it.uri == keeperUri } ?: return@map group
                    val others = group.items.filterNot { it.uri == keeperUri }
                    val reordered = listOf(chosen) + others
                    newSelection = (newSelection - keeperUri) + others.map { it.uri }
                    group.copy(
                        items = reordered,
                        matchReason = "Keeping ${chosen.sourceCategory.badgeLabel} (manual override)"
                    )
                }
            }
            state.copy(groups = updatedGroups, selectedForDeletion = newSelection)
        }
    }

    fun selectAllDuplicatesInGroup(group: DuplicateGroup) {
        val dupUris = group.items.drop(1).map { it.uri }
        _uiState.update { it.copy(selectedForDeletion = it.selectedForDeletion + dupUris) }
    }

    fun selectAllScreenshotsOnly() {
        val screenshotUris = _uiState.value.groups
            .flatMap { it.items.drop(1) }
            .filter { it.sourceCategory == MediaSourceCategory.SCREENSHOT_OR_RECORDING }
            .map { it.uri }
            .toSet()
        _uiState.update { it.copy(selectedForDeletion = screenshotUris) }
    }

    fun requestDeleteSelected() {
        val targets = _uiState.value.selectedForDeletion.toList()
        if (targets.isEmpty()) return

        viewModelScope.launch {
            when (val result = deletionManager.deleteMedia(targets)) {
                is DeletionResult.Success -> {
                    removeDeletedUris(result.deletedUris)
                    _uiState.update {
                        it.copy(
                            statusMessage = "Deleted ${result.deletedUris.size} duplicate file(s)."
                        )
                    }
                }
                is DeletionResult.RequiresUserConsent -> {
                    _uiState.update {
                        it.copy(
                            pendingIntentSender = result.intentSender,
                            pendingConsentUris = result.pendingUris
                        )
                    }
                }
                is DeletionResult.Error -> {
                    _uiState.update { it.copy(statusMessage = result.message) }
                }
            }
        }
    }

    fun onDeleteConsentResult(granted: Boolean) {
        val consented = _uiState.value.pendingConsentUris
        _uiState.update {
            it.copy(pendingIntentSender = null, pendingConsentUris = emptySet())
        }
        if (granted && consented.isNotEmpty()) {
            removeDeletedUris(consented)
            _uiState.update {
                it.copy(statusMessage = "Removed ${consented.size} duplicate file(s).")
            }
        } else {
            _uiState.update {
                it.copy(statusMessage = "Deletion cancelled.")
            }
        }
    }

    private fun removeDeletedUris(deletedUris: Set<Uri>) {
        if (deletedUris.isEmpty()) return
        _uiState.update { state ->
            val updatedGroups = state.groups.mapNotNull { group ->
                val remaining = group.items.filterNot { it.uri in deletedUris }
                if (remaining.size > 1) group.copy(items = remaining) else null
            }
            val remainingSelection = state.selectedForDeletion - deletedUris
            val newSavings = updatedGroups.sumOf { it.reclaimableBytes }
            state.copy(
                groups = updatedGroups,
                selectedForDeletion = remainingSelection,
                summary = state.summary.copy(
                    duplicateGroupsCount = updatedGroups.size,
                    duplicateFilesCount = updatedGroups.sumOf { (it.items.size - 1).coerceAtLeast(0) },
                    potentialSavingsBytes = newSavings
                )
            )
        }
    }
}
