package com.dupclean.studio

import android.Manifest
import android.app.Activity
import android.app.RecoverableSecurityException
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.core.content.ContextCompat
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.VideoFrameDecoder
import coil.request.ImageRequest
import coil.request.videoFrameMillis
import coil.size.Size
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class MediaFilterTab(val label: String) {
    ALL("All"),
    PHOTOS("Photos"),
    VIDEOS("Videos"),
    SCREENSHOTS("Screenshots")
}

private data class DeletionSummary(
    val deletedCount: Int,
    val reclaimedBytes: Long
)

@Composable
fun rememberMediaImageLoader(): ImageLoader {
    val context = LocalContext.current
    return remember(context) {
        ImageLoader.Builder(context)
            .components {
                add(VideoFrameDecoder.Factory())
            }
            .crossfade(false)
            .build()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DupCleanScreen(
    isPartialMediaAccess: Boolean = false,
    onRequestMoreMedia: () -> Unit = {}
) {
    val context = LocalContext.current
    val exclusionPrefs = remember { FolderExclusionPrefs(context) }
    val mediaImageLoader = rememberMediaImageLoader()

    val scanUiState by ScanCoordinator.state.collectAsState()
    val groups = scanUiState.groups
    val detectedFolders = scanUiState.detectedFolders
    val scanStats = scanUiState.stats
    val scanProgress = scanUiState.progress
    val isScanning = scanUiState.isScanning

    var selectedTab by remember { mutableStateOf(MediaFilterTab.ALL) }
    var screenshotsOnlyMode by remember { mutableStateOf(false) }
    var comparingGroupId by remember { mutableStateOf<String?>(null) }
    var fullScreenPreviewItem by remember { mutableStateOf<MediaItem?>(null) }
    var showExclusionSheet by remember { mutableStateOf(false) }
    var excludedFolders by remember { mutableStateOf(exclusionPrefs.getExcludedFolders().toList()) }
    var legacyPendingEntries by remember { mutableStateOf<List<DuplicateEntry>>(emptyList()) }
    var pendingDeleteBatch by remember { mutableStateOf<List<DuplicateEntry>>(emptyList()) }
    var legacyDeletedCount by remember { mutableIntStateOf(0) }
    var legacyReclaimedBytes by remember { mutableLongStateOf(0L) }
    var deletionSummary by remember { mutableStateOf<DeletionSummary?>(null) }
    var activeSyncedGroupId by remember { mutableStateOf<String?>(null) }
    var syncHoldToken by remember { mutableLongStateOf(0L) }

    val comparingGroup = remember(groups, comparingGroupId) {
        comparingGroupId?.let { id -> groups.firstOrNull { it.groupId == id } }
    }

    val notifPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        ScanCoordinator.startBackgroundScan(context, screenshotsOnlyMode)
    }

    fun triggerScan(clearSummary: Boolean = true) {
        activeSyncedGroupId = null
        if (clearSummary) {
            deletionSummary = null
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val granted = ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
            if (!granted) {
                notifPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
                return
            }
        }
        ScanCoordinator.startBackgroundScan(context, screenshotsOnlyMode)
    }

    val quickExclusionSuggestions = remember(detectedFolders) {
        (detectedFolders + listOf(
            "DCIM/Camera",
            "Pictures/Instagram",
            "Pictures/WhatsApp Images",
            "Movies"
        )).distinct().take(6)
    }

    val deleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val batch = pendingDeleteBatch
        pendingDeleteBatch = emptyList()
        if (result.resultCode == Activity.RESULT_OK && batch.isNotEmpty()) {
            val reclaimed = batch.sumOf { it.media.sizeBytes }
            val deletedIds = batch.map { it.media.id }.toSet()
            ScanCoordinator.updateGroups { currentGroups ->
                currentGroups.mapNotNull { g ->
                    val remaining = g.entries.filterNot { it.media.id in deletedIds }
                    if (remaining.size >= 2) g.copy(entries = remaining) else null
                }
            }
            deletionSummary = DeletionSummary(
                deletedCount = batch.size,
                reclaimedBytes = reclaimed
            )
            triggerScan(clearSummary = false)
        }
    }

    lateinit var processLegacyQueue: (List<DuplicateEntry>) -> Unit
    val legacySingleDeleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val current = legacyPendingEntries.firstOrNull()
        val remaining = legacyPendingEntries.drop(1)
        legacyPendingEntries = remaining
        if (result.resultCode == Activity.RESULT_OK && current != null) {
            legacyDeletedCount += 1
            legacyReclaimedBytes += current.media.sizeBytes
        }
        if (remaining.isEmpty()) {
            if (legacyDeletedCount > 0) {
                deletionSummary = DeletionSummary(
                    deletedCount = legacyDeletedCount,
                    reclaimedBytes = legacyReclaimedBytes
                )
            }
            triggerScan(clearSummary = false)
        } else {
            processLegacyQueue(remaining)
        }
    }

    processLegacyQueue = { queue ->
        if (queue.isEmpty()) {
            if (legacyDeletedCount > 0) {
                deletionSummary = DeletionSummary(
                    deletedCount = legacyDeletedCount,
                    reclaimedBytes = legacyReclaimedBytes
                )
            }
            triggerScan(clearSummary = false)
        } else {
            val current = queue.first()
            val next = queue.drop(1)
            try {
                val removedRows = context.contentResolver.delete(current.media.uri, null, null)
                if (removedRows > 0) {
                    legacyDeletedCount += 1
                    legacyReclaimedBytes += current.media.sizeBytes
                }
                legacyPendingEntries = next
                processLegacyQueue(next)
            } catch (securityEx: SecurityException) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    securityEx is RecoverableSecurityException
                ) {
                    legacyPendingEntries = queue
                    legacySingleDeleteLauncher.launch(
                        IntentSenderRequest.Builder(
                            securityEx.userAction.actionIntent.intentSender
                        ).build()
                    )
                } else {
                    legacyPendingEntries = next
                    processLegacyQueue(next)
                }
            }
        }
    }

    fun requestBatchDelete(targetEntries: List<DuplicateEntry>) {
        if (targetEntries.isEmpty()) return
        val uris = targetEntries.map { it.media.uri }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            pendingDeleteBatch = targetEntries
            val pendingIntent = MediaStore.createDeleteRequest(context.contentResolver, uris)
            deleteLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
        } else {
            legacyDeletedCount = 0
            legacyReclaimedBytes = 0L
            legacyPendingEntries = targetEntries
            processLegacyQueue(targetEntries)
        }
    }

    fun updateGroupEntries(groupId: String, transform: (List<DuplicateEntry>) -> List<DuplicateEntry>) {
        ScanCoordinator.updateGroups { currentGroups ->
            currentGroups.map { g ->
                if (g.groupId != groupId) g else g.copy(entries = transform(g.entries))
            }
        }
    }

    fun toggleDeleteSelection(groupId: String, mediaId: Long) {
        updateGroupEntries(groupId) { entries ->
            entries.map { entry ->
                if (entry.media.id != mediaId) entry
                else {
                    val nextRole = if (entry.role == SourceRole.MARKED_DELETE) {
                        SourceRole.ORIG_KEEP
                    } else {
                        SourceRole.MARKED_DELETE
                    }
                    entry.copy(role = nextRole)
                }
            }
        }
    }

    fun setEntryRole(groupId: String, mediaId: Long, targetRole: SourceRole) {
        updateGroupEntries(groupId) { entries ->
            entries.map { entry ->
                if (entry.media.id == mediaId) entry.copy(role = targetRole) else entry
            }
        }
    }

    fun unselectAllInGroup(groupId: String) {
        updateGroupEntries(groupId) { entries ->
            entries.map { entry ->
                if (entry.role == SourceRole.MARKED_DELETE) {
                    entry.copy(role = SourceRole.ORIG_KEEP)
                } else {
                    entry
                }
            }
        }
    }

    fun markAllDuplicatesInGroup(groupId: String) {
        updateGroupEntries(groupId) { entries ->
            val keepEntry = entries.firstOrNull { it.role == SourceRole.ORIG_KEEP } ?: entries.first()
            entries.map { entry ->
                if (entry.media.id == keepEntry.media.id) {
                    entry.copy(role = SourceRole.ORIG_KEEP)
                } else {
                    entry.copy(role = SourceRole.MARKED_DELETE)
                }
            }
        }
    }

    fun resetGroupRoles(groupId: String) {
        updateGroupEntries(groupId) { entries ->
            PriorityClassifier.assignRoles(entries.map { it.media })
        }
    }

    val filteredGroups = remember(groups, selectedTab) {
        when (selectedTab) {
            MediaFilterTab.ALL -> groups
            MediaFilterTab.PHOTOS -> groups.filter { g -> g.entries.any { !it.media.isVideo } }
            MediaFilterTab.VIDEOS -> groups.filter { g -> g.entries.any { it.media.isVideo } }
            MediaFilterTab.SCREENSHOTS -> groups.filter { g ->
                g.entries.any { PriorityClassifier.isScreenshotLike(it.media) }
            }
        }
    }

    val isOverlayOpen = comparingGroup != null || fullScreenPreviewItem != null
    LaunchedEffect(isOverlayOpen) {
        if (isOverlayOpen) {
            activeSyncedGroupId = null
        }
    }

    val markedAll = remember(groups) {
        groups.flatMap { g -> g.entries.filter { it.role == SourceRole.MARKED_DELETE } }
    }
    val totalReclaimableBytes = remember(markedAll) {
        markedAll.sumOf { it.media.sizeBytes }
    }

    Scaffold(
        topBar = {
            Surface(tonalElevation = 2.dp) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .statusBarsPadding()
                        .padding(horizontal = 12.dp, vertical = 4.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "DupClean Studio",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.Bold
                    )
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        if (isPartialMediaAccess) {
                            TextButton(
                                onClick = onRequestMoreMedia,
                                contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                modifier = Modifier.height(28.dp)
                            ) {
                                Text("+ Media", fontSize = 11.sp)
                            }
                        }
                        IconButton(
                            onClick = { showExclusionSheet = true },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.FolderOff,
                                contentDescription = "Exclude Folders",
                                modifier = Modifier.size(17.dp)
                            )
                        }
                        IconButton(
                            onClick = {
                                if (isScanning) {
                                    ScanCoordinator.cancelBackgroundScan(context)
                                } else {
                                    triggerScan()
                                }
                            },
                            modifier = Modifier.size(30.dp)
                        ) {
                            Icon(
                                imageVector = if (isScanning) Icons.Default.Close else Icons.Default.Refresh,
                                contentDescription = if (isScanning) "Cancel Scan" else "Scan Media",
                                modifier = Modifier.size(17.dp)
                            )
                        }
                    }
                }
            }
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(12.dp)
            ) {
                Column(modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp)) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (isScanning) {
                            OutlinedButton(
                                onClick = { ScanCoordinator.cancelBackgroundScan(context) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Icon(Icons.Default.Close, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Cancel", fontSize = 11.sp)
                            }
                        } else {
                            Button(
                                onClick = { triggerScan() },
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Text("Scan Now", fontSize = 11.sp, fontWeight = FontWeight.SemiBold)
                            }
                        }

                        OutlinedButton(
                            onClick = { showExclusionSheet = true },
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                            modifier = Modifier.height(30.dp)
                        ) {
                            Text("Exclusions (${excludedFolders.size})", fontSize = 11.sp)
                        }

                        if (markedAll.isNotEmpty()) {
                            FilledTonalButton(
                                onClick = { requestBatchDelete(markedAll) },
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 0.dp),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Icon(Icons.Default.Delete, contentDescription = null, modifier = Modifier.size(14.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("Clean (${markedAll.size})", fontSize = 11.sp, fontWeight = FontWeight.Bold)
                            }
                        }
                    }

                    Spacer(Modifier.height(5.dp))

                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        FilterChip(
                            selected = screenshotsOnlyMode,
                            onClick = { screenshotsOnlyMode = !screenshotsOnlyMode },
                            label = { Text("Screenshots Only", fontSize = 10.sp) },
                            modifier = Modifier.height(26.dp)
                        )
                        quickExclusionSuggestions.forEach { folder ->
                            val isExcluded = excludedFolders.contains(folder)
                            FilterChip(
                                selected = isExcluded,
                                onClick = {
                                    if (isExcluded) {
                                        exclusionPrefs.removeFolder(folder)
                                    } else {
                                        exclusionPrefs.addFolder(folder)
                                    }
                                    excludedFolders = exclusionPrefs.getExcludedFolders().toList()
                                },
                                label = {
                                    Text(
                                        text = if (isExcluded) "Skipped: $folder" else "Skip $folder",
                                        fontSize = 10.sp
                                    )
                                },
                                modifier = Modifier.height(26.dp)
                            )
                        }
                    }

                    deletionSummary?.let { summary ->
                        if (!isScanning) {
                            Spacer(Modifier.height(6.dp))
                            Surface(
                                color = MaterialTheme.colorScheme.primaryContainer,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 8.dp, vertical = 5.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "Cleaned ${summary.deletedCount} items • Reclaimed ${formatBytes(summary.reclaimedBytes)}",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                                        modifier = Modifier.weight(1f)
                                    )
                                    Text(
                                        text = "Dismiss",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = MaterialTheme.colorScheme.primary,
                                        modifier = Modifier
                                            .clickableSafe { deletionSummary = null }
                                            .padding(start = 8.dp)
                                    )
                                }
                            }
                        }
                    }

                    scanProgress?.let { progress ->
                        Spacer(Modifier.height(6.dp))
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = progress.stage,
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            if (progress.total > 0) {
                                val pct = ((progress.processed * 100f) / progress.total)
                                    .toInt()
                                    .coerceIn(0, 100)
                                Text(
                                    text = "${progress.processed}/${progress.total} ($pct%)",
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.padding(start = 6.dp)
                                )
                            }
                        }
                        Spacer(Modifier.height(3.dp))
                        if (progress.total > 0) {
                            LinearProgressIndicator(
                                progress = { progress.processed.toFloat() / progress.total.toFloat() },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                            )
                        } else {
                            LinearProgressIndicator(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(4.dp)
                            )
                        }
                    }

                    scanStats?.let { stats ->
                        if (!isScanning) {
                            Spacer(Modifier.height(6.dp))
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = RoundedCornerShape(8.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(horizontal = 8.dp, vertical = 5.dp)) {
                                    Text(
                                        text = "Photos: ${stats.totalQueriedImages} • Videos: ${stats.totalQueriedVideos} • Skipped: ${stats.excludedSkippedCount}",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Medium,
                                        lineHeight = 13.sp
                                    )
                                    Text(
                                        text = "Exact: ${stats.exactMatchedCount} • Visual Hashed: ${stats.visualHashedCount} • Groups: ${groups.size} • Reclaim: ${markedAll.size} (${formatBytes(totalReclaimableBytes)})",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        lineHeight = 13.sp
                                    )
                                }
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                MediaFilterTab.entries.forEach { tab ->
                    FilterChip(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        label = { Text(tab.label, fontSize = 11.sp) },
                        modifier = Modifier.height(26.dp)
                    )
                }
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                contentPadding = PaddingValues(bottom = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                items(filteredGroups, key = { it.groupId }) { group ->
                    val isGroupSyncPlaying = !isOverlayOpen && (activeSyncedGroupId == group.groupId)

                    VisualDuplicateGroupCard(
                        group = group,
                        isGroupSyncPlaying = isGroupSyncPlaying,
                        syncToken = if (isGroupSyncPlaying) syncHoldToken else 0L,
                        imageLoader = mediaImageLoader,
                        onCompare = {
                            activeSyncedGroupId = null
                            comparingGroupId = group.groupId
                        },
                        onOpenFullScreen = { media ->
                            activeSyncedGroupId = null
                            fullScreenPreviewItem = media
                        },
                        onHoldSyncChange = { holding ->
                            if (holding) {
                                syncHoldToken = System.nanoTime()
                                activeSyncedGroupId = group.groupId
                            } else if (activeSyncedGroupId == group.groupId) {
                                activeSyncedGroupId = null
                            }
                        },
                        onToggleDeleteItem = { targetId ->
                            toggleDeleteSelection(group.groupId, targetId)
                        },
                        onUnselectAll = {
                            unselectAllInGroup(group.groupId)
                        },
                        onMarkAllDuplicates = {
                            markAllDuplicatesInGroup(group.groupId)
                        },
                        onResetRoles = {
                            resetGroupRoles(group.groupId)
                        }
                    )
                }
            }
        }
    }

    comparingGroup?.let { activeGroup ->
        SideBySideCompareDialog(
            group = activeGroup,
            imageLoader = mediaImageLoader,
            onDismiss = { comparingGroupId = null },
            onOpenFullScreen = { media -> fullScreenPreviewItem = media },
            onMakeOriginal = { selectedId ->
                setEntryRole(activeGroup.groupId, selectedId, SourceRole.ORIG_KEEP)
            },
            onUnselectItem = { selectedId ->
                setEntryRole(activeGroup.groupId, selectedId, SourceRole.ORIG_KEEP)
            },
            onMarkDelete = { selectedId ->
                setEntryRole(activeGroup.groupId, selectedId, SourceRole.MARKED_DELETE)
            }
        )
    }

    fullScreenPreviewItem?.let { item ->
        FullScreenMediaPreviewDialog(
            media = item,
            imageLoader = mediaImageLoader,
            onDismiss = { fullScreenPreviewItem = null }
        )
    }

    if (showExclusionSheet) {
        FolderExclusionBottomSheet(
            excludedFolders = excludedFolders,
            detectedFolders = detectedFolders,
            onAddFolder = { path ->
                exclusionPrefs.addFolder(path)
                excludedFolders = exclusionPrefs.getExcludedFolders().toList()
            },
            onRemoveFolder = { path ->
                exclusionPrefs.removeFolder(path)
                excludedFolders = exclusionPrefs.getExcludedFolders().toList()
            },
            onDismiss = { showExclusionSheet = false }
        )
    }
}

private fun Modifier.clickableSafe(onClick: () -> Unit): Modifier =
    this.pointerInput(onClick) {
        detectTapGestures(onTap = { onClick() })
    }

@Composable
fun VisualDuplicateGroupCard(
    group: DuplicateGroup,
    isGroupSyncPlaying: Boolean,
    syncToken: Long,
    imageLoader: ImageLoader,
    onCompare: () -> Unit,
    onOpenFullScreen: (MediaItem) -> Unit,
    onHoldSyncChange: (Boolean) -> Unit,
    onToggleDeleteItem: (Long) -> Unit,
    onUnselectAll: () -> Unit,
    onMarkAllDuplicates: () -> Unit,
    onResetRoles: () -> Unit
) {
    val origEntry = remember(group.entries) {
        group.entries.firstOrNull { it.role == SourceRole.ORIG_KEEP } ?: group.entries.first()
    }
    val duplicateEntries = remember(group.entries, origEntry) {
        group.entries
            .filter { it.media.id != origEntry.media.id }
            .sortedWith(
                compareByDescending<DuplicateEntry> { it.media.width.toLong() * it.media.height }
                    .thenByDescending { it.media.sizeBytes }
                    .thenByDescending { it.media.dateAddedSec }
            )
    }
    val markedInGroupCount = remember(group.entries) {
        group.entries.count { it.role == SourceRole.MARKED_DELETE }
    }

    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(6.dp),
            verticalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Box(modifier = Modifier.fillMaxWidth()) {
                if (duplicateEntries.size <= 1) {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        VisualMediaGridTile(
                            entry = origEntry,
                            rankBadge = "ORIG",
                            imageLoader = imageLoader,
                            isSyncPlaying = isGroupSyncPlaying,
                            syncToken = syncToken,
                            onTapPreview = { onOpenFullScreen(origEntry.media) },
                            onHoldSyncChange = onHoldSyncChange,
                            onToggleDelete = { onToggleDeleteItem(origEntry.media.id) },
                            modifier = Modifier.weight(1f)
                        )
                        duplicateEntries.firstOrNull()?.let { dupEntry ->
                            VisualMediaGridTile(
                                entry = dupEntry,
                                rankBadge = "#1",
                                imageLoader = imageLoader,
                                isSyncPlaying = isGroupSyncPlaying,
                                syncToken = syncToken,
                                onTapPreview = { onOpenFullScreen(dupEntry.media) },
                                onHoldSyncChange = onHoldSyncChange,
                                onToggleDelete = { onToggleDeleteItem(dupEntry.media.id) },
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }

                    CenterComparePill(
                        totalCount = group.entries.size,
                        onClick = onCompare,
                        modifier = Modifier.align(Alignment.Center)
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        VisualMediaGridTile(
                            entry = origEntry,
                            rankBadge = "ORIG",
                            imageLoader = imageLoader,
                            isSyncPlaying = isGroupSyncPlaying,
                            syncToken = syncToken,
                            onTapPreview = { onOpenFullScreen(origEntry.media) },
                            onHoldSyncChange = onHoldSyncChange,
                            onToggleDelete = { onToggleDeleteItem(origEntry.media.id) },
                            modifier = Modifier.weight(0.46f)
                        )

                        LazyRow(
                            modifier = Modifier.weight(0.54f),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            itemsIndexed(
                                items = duplicateEntries,
                                key = { _, item -> item.media.id }
                            ) { index, dupEntry ->
                                VisualMediaGridTile(
                                    entry = dupEntry,
                                    rankBadge = "#${index + 1}",
                                    imageLoader = imageLoader,
                                    isSyncPlaying = isGroupSyncPlaying,
                                    syncToken = syncToken,
                                    onTapPreview = { onOpenFullScreen(dupEntry.media) },
                                    onHoldSyncChange = onHoldSyncChange,
                                    onToggleDelete = { onToggleDeleteItem(dupEntry.media.id) },
                                    modifier = Modifier.width(156.dp)
                                )
                            }
                        }
                    }

                    CenterComparePill(
                        totalCount = group.entries.size,
                        onClick = onCompare,
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 132.dp)
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = onMarkAllDuplicates,
                    color = MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = "Mark All Dups (${duplicateEntries.size})",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }
                if (markedInGroupCount > 0) {
                    Surface(
                        onClick = onUnselectAll,
                        color = MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.75f),
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = "Unselect All ($markedInGroupCount)",
                            fontSize = 10.sp,
                            fontWeight = FontWeight.SemiBold,
                            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                        )
                    }
                }
                Surface(
                    onClick = onResetRoles,
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.7f),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = "Reset Priority",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Medium,
                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp)
                    )
                }
            }
        }
    }
}

@Composable
private fun CenterComparePill(
    totalCount: Int,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        onClick = onClick,
        color = MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.94f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary),
        shape = RoundedCornerShape(14.dp),
        shadowElevation = 4.dp,
        modifier = modifier
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Icon(
                imageVector = Icons.Default.Compare,
                contentDescription = "Compare",
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(14.dp)
            )
            Text(
                text = "Compare ($totalCount)",
                fontSize = 10.sp,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
fun VisualMediaGridTile(
    entry: DuplicateEntry,
    rankBadge: String,
    imageLoader: ImageLoader,
    isSyncPlaying: Boolean,
    syncToken: Long,
    onTapPreview: () -> Unit,
    onHoldSyncChange: (Boolean) -> Unit,
    onToggleDelete: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val baseConfig = LocalViewConfiguration.current
    val holdTriggerMs = 550L
    val customViewConfig = remember(baseConfig) {
        object : ViewConfiguration by baseConfig {
            override val longPressTimeoutMillis: Long = holdTriggerMs
        }
    }
    val media = entry.media
    val isMarkedForDelete = entry.role == SourceRole.MARKED_DELETE
    val isOrigKeep = entry.role == SourceRole.ORIG_KEEP

    val request = remember(media.uri, media.isVideo) {
        ImageRequest.Builder(context)
            .data(media.uri)
            .size(Size(320, 360))
            .apply {
                if (media.isVideo) {
                    videoFrameMillis(500L)
                }
            }
            .crossfade(false)
            .build()
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(
            width = when {
                isMarkedForDelete -> 2.dp
                isOrigKeep -> 2.dp
                else -> 1.dp
            },
            color = when {
                isMarkedForDelete -> MaterialTheme.colorScheme.error
                isOrigKeep -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.outlineVariant
            }
        ),
        modifier = modifier
    ) {
        CompositionLocalProvider(LocalViewConfiguration provides customViewConfig) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(178.dp)
                    .background(Color(0xFF14141A))
                    .pointerInput(media.id, media.isVideo) {
                        coroutineScope {
                            detectTapGestures(
                                onTap = {
                                    onHoldSyncChange(false)
                                    onTapPreview()
                                },
                                onPress = {
                                    if (!media.isVideo) {
                                        tryAwaitRelease()
                                        return@detectTapGestures
                                    }
                                    var triggered = false
                                    val holdJob = launch {
                                        delay(holdTriggerMs)
                                        triggered = true
                                        onHoldSyncChange(true)
                                    }
                                    try {
                                        tryAwaitRelease()
                                    } finally {
                                        holdJob.cancel()
                                        if (triggered) {
                                            onHoldSyncChange(false)
                                        }
                                    }
                                }
                            )
                        }
                    }
            ) {
                AsyncImage(
                    model = request,
                    imageLoader = imageLoader,
                    contentDescription = media.displayName,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize()
                )

                if (media.isVideo && isSyncPlaying) {
                    SyncedAutoPlayVideoSurface(
                        uri = media.uri,
                        isPlaying = true,
                        syncToken = syncToken,
                        muted = true,
                        modifier = Modifier.fillMaxSize()
                    )
                    Surface(
                        color = Color.Black.copy(alpha = 0.65f),
                        shape = RoundedCornerShape(5.dp),
                        modifier = Modifier
                            .align(Alignment.CenterStart)
                            .padding(start = 6.dp)
                    ) {
                        Text(
                            text = "Muted Sync",
                            fontSize = 9.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                        )
                    }
                }

                Row(
                    modifier = Modifier
                        .align(Alignment.TopStart)
                        .padding(5.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Surface(
                        onClick = onToggleDelete,
                        color = when {
                            isMarkedForDelete -> MaterialTheme.colorScheme.error
                            isOrigKeep -> MaterialTheme.colorScheme.primary
                            else -> Color.Black.copy(alpha = 0.72f)
                        },
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = when {
                                isMarkedForDelete -> "DEL $rankBadge"
                                isOrigKeep -> "KEEP ORIG"
                                else -> "KEPT $rankBadge"
                            },
                            fontSize = 10.sp,
                            fontWeight = FontWeight.Bold,
                            color = when {
                                isMarkedForDelete -> MaterialTheme.colorScheme.onError
                                isOrigKeep -> MaterialTheme.colorScheme.onPrimary
                                else -> Color.White
                            },
                            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                        )
                    }
                }

                Surface(
                    onClick = onTapPreview,
                    color = Color.Black.copy(alpha = 0.55f),
                    shape = CircleShape,
                    modifier = Modifier
                        .align(Alignment.TopEnd)
                        .padding(5.dp)
                        .size(24.dp)
                ) {
                    Icon(
                        imageVector = Icons.Default.Fullscreen,
                        contentDescription = "Expand",
                        tint = Color.White,
                        modifier = Modifier.padding(4.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(Color.Transparent, Color.Black.copy(alpha = 0.82f))
                            )
                        )
                        .padding(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Column {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "${media.width}x${media.height} • ${formatBytes(media.sizeBytes)}",
                                fontSize = 10.sp,
                                color = Color.White,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            if (media.isVideo) {
                                Text(
                                    text = formatDuration(media.durationMs),
                                    fontSize = 10.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color.White
                                )
                            }
                        }
                        Text(
                            text = media.relativePath.ifEmpty { media.displayName },
                            fontSize = 9.sp,
                            color = Color.LightGray,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SyncedAutoPlayVideoSurface(
    uri: Uri,
    isPlaying: Boolean,
    syncToken: Long,
    muted: Boolean = true,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val exoPlayer = remember(context) {
        try {
            ExoPlayer.Builder(context).build().apply {
                repeatMode = Player.REPEAT_MODE_ONE
            }
        } catch (_: Exception) {
            null
        }
    }

    LaunchedEffect(exoPlayer, uri, isPlaying, syncToken, muted) {
        val player = exoPlayer ?: return@LaunchedEffect
        try {
            player.volume = if (muted) 0f else 1f
            if (isPlaying) {
                player.setMediaItem(ExoMediaItem.fromUri(uri))
                player.prepare()
                player.seekTo(0L)
                player.playWhenReady = true
                player.play()
            } else {
                player.pause()
                player.seekTo(0L)
            }
        } catch (_: Exception) {
        }
    }

    DisposableEffect(exoPlayer) {
        onDispose {
            try {
                exoPlayer?.pause()
                exoPlayer?.release()
            } catch (_: Exception) {
            }
        }
    }

    if (exoPlayer != null) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = exoPlayer
                    useController = false
                }
            },
            update = { view ->
                view.player = exoPlayer
                view.useController = false
            },
            modifier = modifier
        )
    }
}

@Composable
fun InlineVideoPlayer(
    uri: Uri,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    useController: Boolean = false
) {
    val context = LocalContext.current
    val exoPlayer = remember(uri) {
        try {
            ExoPlayer.Builder(context).build().apply {
                setMediaItem(ExoMediaItem.fromUri(uri))
                repeatMode = Player.REPEAT_MODE_ONE
                prepare()
            }
        } catch (_: Exception) {
            null
        }
    }

    LaunchedEffect(exoPlayer, isPlaying) {
        val player = exoPlayer ?: return@LaunchedEffect
        try {
            player.playWhenReady = isPlaying
            if (isPlaying) player.play() else player.pause()
        } catch (_: Exception) {
        }
    }

    DisposableEffect(exoPlayer) {
        onDispose {
            try {
                exoPlayer?.release()
            } catch (_: Exception) {
            }
        }
    }

    if (exoPlayer != null) {
        AndroidView(
            factory = { ctx ->
                PlayerView(ctx).apply {
                    player = exoPlayer
                    this.useController = useController
                }
            },
            update = { view ->
                view.player = exoPlayer
                view.useController = useController
            },
            modifier = modifier
        )
    }
}

@Composable
fun InteractiveCompareMediaPane(
    media: MediaItem,
    imageLoader: ImageLoader,
    syncToken: Long,
    onOpenFullScreen: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var zoomScale by remember(media.id) { mutableFloatStateOf(1f) }
    var panOffset by remember(media.id) { mutableStateOf(Offset.Zero) }

    val frameRequest = remember(media.uri, media.isVideo) {
        ImageRequest.Builder(context)
            .data(media.uri)
            .size(Size(480, 480))
            .apply {
                if (media.isVideo) {
                    videoFrameMillis(500L)
                }
            }
            .crossfade(false)
            .build()
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(220.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(Color(0xFF121217))
            .pointerInput(media.id, media.isVideo) {
                if (media.isVideo) {
                    detectTapGestures(
                        onTap = { onOpenFullScreen() },
                        onDoubleTap = { onOpenFullScreen() }
                    )
                } else {
                    detectTapGestures(
                        onDoubleTap = {
                            if (zoomScale > 1.05f) {
                                zoomScale = 1f
                                panOffset = Offset.Zero
                            } else {
                                zoomScale = 2.4f
                            }
                        }
                    )
                }
            }
            .then(
                if (!media.isVideo) {
                    Modifier.pointerInput(media.id) {
                        detectTransformGestures { _, pan, zoom, _ ->
                            val nextScale = (zoomScale * zoom).coerceIn(1f, 4f)
                            zoomScale = nextScale
                            panOffset = if (nextScale > 1f) {
                                panOffset + pan
                            } else {
                                Offset.Zero
                            }
                        }
                    }
                } else {
                    Modifier
                }
            ),
        contentAlignment = Alignment.Center
    ) {
        AsyncImage(
            model = frameRequest,
            imageLoader = imageLoader,
            contentDescription = media.displayName,
            contentScale = ContentScale.Fit,
            modifier = Modifier
                .fillMaxSize()
                .graphicsLayer(
                    scaleX = zoomScale,
                    scaleY = zoomScale,
                    translationX = panOffset.x,
                    translationY = panOffset.y
                )
        )

        if (media.isVideo) {
            SyncedAutoPlayVideoSurface(
                uri = media.uri,
                isPlaying = true,
                syncToken = syncToken,
                muted = true,
                modifier = Modifier.fillMaxSize()
            )
        }

        IconButton(
            onClick = onOpenFullScreen,
            modifier = Modifier
                .align(Alignment.TopEnd)
                .padding(4.dp)
                .size(28.dp)
                .background(Color.Black.copy(alpha = 0.55f), CircleShape)
        ) {
            Icon(
                imageVector = Icons.Default.Fullscreen,
                contentDescription = "Fullscreen Preview",
                tint = Color.White,
                modifier = Modifier.size(16.dp)
            )
        }

        if (media.isVideo) {
            Surface(
                color = Color.Black.copy(alpha = 0.6f),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(5.dp)
            ) {
                Text(
                    text = "Muted Sync • ${formatDuration(media.durationMs)}",
                    fontSize = 9.sp,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                )
            }
        } else {
            Surface(
                color = Color.Black.copy(alpha = 0.55f),
                shape = RoundedCornerShape(6.dp),
                modifier = Modifier
                    .align(Alignment.BottomStart)
                    .padding(5.dp)
            ) {
                Text(
                    text = if (zoomScale > 1.05f) {
                        String.format(Locale.US, "%.1fx", zoomScale)
                    } else {
                        "Pinch / 2x tap"
                    },
                    fontSize = 9.sp,
                    color = Color.White,
                    modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                )
            }
        }
    }
}

@Composable
fun FullScreenMediaPreviewDialog(
    media: MediaItem,
    imageLoader: ImageLoader,
    onDismiss: () -> Unit
) {
    val context = LocalContext.current
    var zoomScale by remember(media.id) { mutableFloatStateOf(1f) }
    var panOffset by remember(media.id) { mutableStateOf(Offset.Zero) }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            color = Color.Black,
            modifier = Modifier.fillMaxSize()
        ) {
            Box(modifier = Modifier.fillMaxSize()) {
                if (media.isVideo) {
                    InlineVideoPlayer(
                        uri = media.uri,
                        isPlaying = true,
                        useController = true,
                        modifier = Modifier.fillMaxSize()
                    )
                } else {
                    val req = remember(media.uri) {
                        ImageRequest.Builder(context)
                            .data(media.uri)
                            .crossfade(false)
                            .build()
                    }
                    AsyncImage(
                        model = req,
                        imageLoader = imageLoader,
                        contentDescription = media.displayName,
                        contentScale = ContentScale.Fit,
                        modifier = Modifier
                            .fillMaxSize()
                            .pointerInput(media.id) {
                                detectTapGestures(
                                    onDoubleTap = {
                                        if (zoomScale > 1.05f) {
                                            zoomScale = 1f
                                            panOffset = Offset.Zero
                                        } else {
                                            zoomScale = 2.8f
                                        }
                                    }
                                )
                            }
                            .pointerInput(media.id) {
                                detectTransformGestures { _, pan, zoom, _ ->
                                    val next = (zoomScale * zoom).coerceIn(1f, 5f)
                                    zoomScale = next
                                    panOffset = if (next > 1f) panOffset + pan else Offset.Zero
                                }
                            }
                            .graphicsLayer(
                                scaleX = zoomScale,
                                scaleY = zoomScale,
                                translationX = panOffset.x,
                                translationY = panOffset.y
                            )
                    )
                }

                Row(
                    modifier = Modifier
                        .align(Alignment.TopCenter)
                        .fillMaxWidth()
                        .background(Color.Black.copy(alpha = 0.65f))
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = media.displayName,
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = Color.White,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${media.width}x${media.height} • ${formatBytes(media.sizeBytes)} • ${media.relativePath}",
                            fontSize = 10.sp,
                            color = Color.LightGray,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    IconButton(onClick = onDismiss) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "Close Preview",
                            tint = Color.White
                        )
                    }
                }
            }
        }
    }
}

@Composable
fun SideBySideCompareDialog(
    group: DuplicateGroup,
    imageLoader: ImageLoader,
    onDismiss: () -> Unit,
    onOpenFullScreen: (MediaItem) -> Unit,
    onMakeOriginal: (Long) -> Unit,
    onUnselectItem: (Long) -> Unit,
    onMarkDelete: (Long) -> Unit
) {
    val leftItem = group.entries.firstOrNull { it.role == SourceRole.ORIG_KEEP } ?: group.entries.first()
    val rightCandidates = remember(group, leftItem) {
        group.entries
            .filter { it.media.id != leftItem.media.id }
            .sortedWith(
                compareByDescending<DuplicateEntry> { it.media.width.toLong() * it.media.height }
                    .thenByDescending { it.media.sizeBytes }
                    .thenByDescending { it.media.dateAddedSec }
            )
            .ifEmpty { listOf(group.entries.last()) }
    }
    var copyIndex by remember(group.groupId, rightCandidates.size) { mutableIntStateOf(0) }
    val safeCopyIndex = copyIndex.coerceIn(0, rightCandidates.lastIndex)
    val rightItem = rightCandidates[safeCopyIndex]
    val dialogSyncToken = remember(group.groupId, safeCopyIndex) { System.nanoTime() }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            tonalElevation = 6.dp,
            modifier = Modifier
                .fillMaxWidth()
                .padding(10.dp)
        ) {
            Column(modifier = Modifier.padding(10.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Compare & Preview",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.Bold
                    )
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(28.dp)
                    ) {
                        Icon(Icons.Default.Close, contentDescription = "Close", modifier = Modifier.size(18.dp))
                    }
                }

                if (rightCandidates.size > 1) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        rightCandidates.forEachIndexed { idx, candidate ->
                            FilterChip(
                                selected = idx == safeCopyIndex,
                                onClick = { copyIndex = idx },
                                label = {
                                    Text(
                                        text = "#${idx + 1} (${formatBytes(candidate.media.sizeBytes)})",
                                        fontSize = 10.sp
                                    )
                                },
                                modifier = Modifier.height(26.dp)
                            )
                        }
                    }
                    Spacer(Modifier.height(6.dp))
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    val panels = listOf(
                        Pair(leftItem, true),
                        Pair(rightItem, false)
                    )
                    panels.forEach { (entry, isLeft) ->
                        val isOrig = entry.role == SourceRole.ORIG_KEEP
                        val isMarkedDelete = entry.role == SourceRole.MARKED_DELETE
                        val otherEntry = if (isLeft) rightItem else leftItem
                        val isHigherRes = (entry.media.width.toLong() * entry.media.height) >
                            (otherEntry.media.width.toLong() * otherEntry.media.height)
                        val isLargerFile = entry.media.sizeBytes > otherEntry.media.sizeBytes

                        Surface(
                            border = BorderStroke(
                                width = if (isOrig) 2.dp else 1.dp,
                                color = if (isOrig) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outlineVariant
                            ),
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.weight(1f)
                        ) {
                            Column(modifier = Modifier.padding(6.dp)) {
                                InteractiveCompareMediaPane(
                                    media = entry.media,
                                    imageLoader = imageLoader,
                                    syncToken = dialogSyncToken,
                                    onOpenFullScreen = { onOpenFullScreen(entry.media) }
                                )

                                Spacer(Modifier.height(4.dp))

                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    if (isOrig) {
                                        Icon(
                                            imageVector = Icons.Default.CheckCircle,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.primary,
                                            modifier = Modifier.size(12.dp)
                                        )
                                    }
                                    Text(
                                        text = when {
                                            isOrig -> "ORIG / KEEP"
                                            isMarkedDelete -> "DELETE #${safeCopyIndex + 1}"
                                            else -> "UNSELECTED (KEEP)"
                                        },
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = when {
                                            isOrig -> MaterialTheme.colorScheme.primary
                                            isMarkedDelete -> MaterialTheme.colorScheme.error
                                            else -> MaterialTheme.colorScheme.onSurface
                                        }
                                    )
                                }

                                Text(
                                    text = "${entry.media.width}x${entry.media.height}" +
                                        if (isHigherRes) " (Higher)" else "",
                                    fontSize = 10.sp,
                                    fontWeight = if (isHigherRes) FontWeight.SemiBold else FontWeight.Normal
                                )
                                Text(
                                    text = formatBytes(entry.media.sizeBytes) +
                                        if (isLargerFile) " (Larger)" else "",
                                    fontSize = 10.sp,
                                    fontWeight = if (isLargerFile) FontWeight.SemiBold else FontWeight.Normal
                                )
                                Text(
                                    text = "${formatTimestamp(entry.media.dateAddedSec)} • ${entry.media.relativePath}",
                                    fontSize = 9.sp,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )

                                Spacer(Modifier.height(6.dp))

                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Button(
                                        onClick = { onMakeOriginal(entry.media.id) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(28.dp),
                                        enabled = !isOrig,
                                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                                    ) {
                                        Text(
                                            text = if (isOrig) "Kept" else "Keep",
                                            fontSize = 10.sp
                                        )
                                    }
                                    if (isMarkedDelete) {
                                        OutlinedButton(
                                            onClick = { onUnselectItem(entry.media.id) },
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(28.dp),
                                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                                        ) {
                                            Text(
                                                text = "Unselect",
                                                fontSize = 10.sp
                                            )
                                        }
                                    } else {
                                        OutlinedButton(
                                            onClick = { onMarkDelete(entry.media.id) },
                                            modifier = Modifier
                                                .weight(1f)
                                                .height(28.dp),
                                            contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                                        ) {
                                            Text(
                                                text = "Delete",
                                                fontSize = 10.sp
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FolderExclusionBottomSheet(
    excludedFolders: List<String>,
    detectedFolders: List<String>,
    onAddFolder: (String) -> Unit,
    onRemoveFolder: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var customPath by remember { mutableStateOf("") }
    val defaultPresets = listOf("DCIM/Camera", "Pictures/WhatsApp Images", "Pictures/Instagram")
    val suggestions = remember(detectedFolders) {
        (detectedFolders + defaultPresets).distinct().take(10)
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 8.dp)
        ) {
            Text(
                text = "Excluded Folders",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                suggestions.forEach { folder ->
                    val isExcluded = excludedFolders.contains(folder)
                    FilterChip(
                        selected = isExcluded,
                        onClick = {
                            if (isExcluded) onRemoveFolder(folder) else onAddFolder(folder)
                        },
                        label = { Text(folder, fontSize = 11.sp) }
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = customPath,
                    onValueChange = { customPath = it },
                    label = { Text("Custom folder path", fontSize = 12.sp) },
                    modifier = Modifier.weight(1f),
                    singleLine = true
                )
                Button(
                    onClick = {
                        if (customPath.isNotBlank()) {
                            onAddFolder(customPath)
                            customPath = ""
                        }
                    }
                ) {
                    Text("Add")
                }
            }
            Spacer(Modifier.height(12.dp))
            excludedFolders.forEach { folder ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(folder, style = MaterialTheme.typography.bodySmall)
                    TextButton(onClick = { onRemoveFolder(folder) }) {
                        Text("Remove", fontSize = 11.sp)
                    }
                }
            }
            Spacer(Modifier.height(24.dp))
        }
    }
}

private fun formatBytes(bytes: Long): String {
    val kb = bytes / 1024.0
    val mb = kb / 1024.0
    val gb = mb / 1024.0
    return when {
        gb >= 1.0 -> String.format(Locale.US, "%.2f GB", gb)
        mb >= 1.0 -> String.format(Locale.US, "%.2f MB", mb)
        else -> String.format(Locale.US, "%.1f KB", kb)
    }
}

private fun formatDuration(durationMs: Long): String {
    val totalSec = (durationMs / 1000L).coerceAtLeast(0L)
    val mins = totalSec / 60L
    val secs = totalSec % 60L
    return String.format(Locale.US, "%d:%02d", mins, secs)
}

private fun formatTimestamp(epochSec: Long): String {
    val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
    return sdf.format(Date(epochSec * 1000L))
}
