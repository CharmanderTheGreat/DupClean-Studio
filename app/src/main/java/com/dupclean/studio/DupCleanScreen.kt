package com.dupclean.studio

import android.app.Activity
import android.app.RecoverableSecurityException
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
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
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
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.media3.common.MediaItem as ExoMediaItem
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.decode.VideoFrameDecoder
import coil.request.ImageRequest
import coil.request.videoFrameMillis
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

enum class MediaFilterTab(val label: String) {
    ALL("All"),
    PHOTOS("Photos"),
    VIDEOS("Videos"),
    SCREENSHOTS("Screenshots")
}

@Composable
fun rememberMediaImageLoader(): ImageLoader {
    val context = LocalContext.current
    return remember(context) {
        ImageLoader.Builder(context)
            .components {
                add(VideoFrameDecoder.Factory())
            }
            .crossfade(true)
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
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    val exclusionPrefs = remember { FolderExclusionPrefs(context) }
    val hashCachePrefs = remember { HashCachePrefs(context) }
    val mediaImageLoader = rememberMediaImageLoader()

    var groups by remember { mutableStateOf<List<DuplicateGroup>>(emptyList()) }
    var detectedFolders by remember { mutableStateOf<List<String>>(emptyList()) }
    var scanStats by remember { mutableStateOf<ScanStats?>(null) }
    var scanJob by remember { mutableStateOf<Job?>(null) }
    var scanProgress by remember { mutableStateOf<ScanProgress?>(null) }
    var selectedTab by remember { mutableStateOf(MediaFilterTab.ALL) }
    var screenshotsOnlyMode by remember { mutableStateOf(false) }
    var comparingGroup by remember { mutableStateOf<DuplicateGroup?>(null) }
    var fullScreenPreviewItem by remember { mutableStateOf<MediaItem?>(null) }
    var showExclusionSheet by remember { mutableStateOf(false) }
    var excludedFolders by remember { mutableStateOf(exclusionPrefs.getExcludedFolders().toList()) }
    var legacyPendingUris by remember { mutableStateOf<List<Uri>>(emptyList()) }

    val isScanning = scanJob?.isActive == true

    val quickExclusionSuggestions = remember(detectedFolders) {
        (detectedFolders + listOf(
            "DCIM/Camera",
            "Pictures/Instagram",
            "Pictures/WhatsApp Images",
            "Movies"
        )).distinct().take(6)
    }

    fun triggerScan() {
        scanJob?.cancel()
        scanJob = scope.launch {
            try {
                scanProgress = ScanProgress(0, 0, "Preparing scan...")
                val result = withContext(Dispatchers.IO) {
                    MediaScanner.scanDuplicates(
                        resolver = context.contentResolver,
                        exclusionPrefs = exclusionPrefs,
                        hashCachePrefs = hashCachePrefs,
                        screenshotsOnly = screenshotsOnlyMode,
                        onProgress = { progress ->
                            scanProgress = progress
                        }
                    )
                }
                groups = result.groups
                detectedFolders = result.detectedFolders
                scanStats = result.stats
            } catch (_: CancellationException) {
            } finally {
                scanProgress = null
            }
        }
    }

    val deleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            legacyPendingUris = emptyList()
            triggerScan()
        }
    }

    lateinit var processLegacyQueue: (List<Uri>) -> Unit
    val legacySingleDeleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        val remaining = legacyPendingUris.drop(1)
        legacyPendingUris = remaining
        if (result.resultCode == Activity.RESULT_OK && remaining.isEmpty()) {
            triggerScan()
        } else if (remaining.isNotEmpty()) {
            processLegacyQueue(remaining)
        }
    }

    processLegacyQueue = { queue ->
        if (queue.isEmpty()) {
            triggerScan()
        } else {
            val currentUri = queue.first()
            try {
                context.contentResolver.delete(currentUri, null, null)
                val next = queue.drop(1)
                legacyPendingUris = next
                processLegacyQueue(next)
            } catch (securityEx: SecurityException) {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q &&
                    securityEx is RecoverableSecurityException
                ) {
                    legacySingleDeleteLauncher.launch(
                        IntentSenderRequest.Builder(
                            securityEx.userAction.actionIntent.intentSender
                        ).build()
                    )
                } else {
                    val next = queue.drop(1)
                    legacyPendingUris = next
                    processLegacyQueue(next)
                }
            }
        }
    }

    fun requestBatchDelete(targetEntries: List<DuplicateEntry>) {
        val uris = targetEntries.map { it.media.uri }
        if (uris.isEmpty()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val pendingIntent = MediaStore.createDeleteRequest(context.contentResolver, uris)
            deleteLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
        } else {
            legacyPendingUris = uris
            processLegacyQueue(uris)
        }
    }

    fun applyRoleSelection(groupId: String, mediaId: Long, selectedRole: SourceRole) {
        groups = groups.map { g ->
            if (g.groupId != groupId) g
            else {
                val updatedEntries = g.entries.map { entry ->
                    when {
                        entry.media.id == mediaId -> entry.copy(role = selectedRole)
                        selectedRole == SourceRole.ORIG_KEEP && entry.role == SourceRole.ORIG_KEEP ->
                            entry.copy(role = SourceRole.MARKED_DELETE)
                        else -> entry
                    }
                }
                val updatedGroup = g.copy(entries = updatedEntries)
                if (comparingGroup?.groupId == groupId) {
                    comparingGroup = updatedGroup
                }
                updatedGroup
            }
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

    // Track which groupIds are currently visible on screen so videos auto-play in sync
    // and immediately pause + reset to 0 when scrolled off screen!
    val visibleGroupIds by remember(listState) {
        derivedStateOf {
            listState.layoutInfo.visibleItemsInfo
                .mapNotNull { it.key as? String }
                .toSet()
        }
    }

    val isOverlayOpen = comparingGroup != null || fullScreenPreviewItem != null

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
                            onClick = { if (isScanning) scanJob?.cancel() else triggerScan() },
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
        LazyColumn(
            state = listState,
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item(key = "compact_scan_controls") {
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
                                    onClick = { scanJob?.cancel() },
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

                        scanProgress?.let { progress ->
                            Spacer(Modifier.height(6.dp))
                            Text(
                                text = progress.stage,
                                fontSize = 10.sp,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.height(3.dp))
                            if (progress.total > 0) {
                                LinearProgressIndicator(
                                    progress = { progress.processed.toFloat() / progress.total.toFloat() },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(3.dp)
                                )
                            } else {
                                LinearProgressIndicator(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(3.dp)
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
            }

            item(key = "filter_tabs_row") {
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
            }

            items(filteredGroups, key = { it.groupId }) { group ->
                val isGroupVisibleOnScreen = !isOverlayOpen && (group.groupId in visibleGroupIds)

                VisualDuplicateGroupCard(
                    group = group,
                    isGroupVisible = isGroupVisibleOnScreen,
                    imageLoader = mediaImageLoader,
                    onCompare = { comparingGroup = group },
                    onOpenFullScreen = { media -> fullScreenPreviewItem = media },
                    onSelectOriginal = { targetId ->
                        applyRoleSelection(group.groupId, targetId, SourceRole.ORIG_KEEP)
                    }
                )
            }
        }
    }

    comparingGroup?.let { activeGroup ->
        SideBySideCompareDialog(
            group = activeGroup,
            imageLoader = mediaImageLoader,
            onDismiss = { comparingGroup = null },
            onOpenFullScreen = { media -> fullScreenPreviewItem = media },
            onMakeOriginal = { selectedId ->
                applyRoleSelection(activeGroup.groupId, selectedId, SourceRole.ORIG_KEEP)
            },
            onMarkDelete = { selectedId ->
                applyRoleSelection(activeGroup.groupId, selectedId, SourceRole.MARKED_DELETE)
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

@Composable
fun VisualDuplicateGroupCard(
    group: DuplicateGroup,
    isGroupVisible: Boolean,
    imageLoader: ImageLoader,
    onCompare: () -> Unit,
    onOpenFullScreen: (MediaItem) -> Unit,
    onSelectOriginal: (Long) -> Unit
) {
    // Fixed ORIG/KEEP on the left; hierarchical duplicates on the right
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
    val syncPlaybackEpoch = remember(isGroupVisible) {
        if (isGroupVisible) System.nanoTime() else 0L
    }

    OutlinedCard(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp)
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(6.dp)
        ) {
            if (duplicateEntries.size <= 1) {
                // 2 items total: side-by-side 50/50 split with Compare button right in the center
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    VisualMediaGridTile(
                        entry = origEntry,
                        rankBadge = "ORIG",
                        imageLoader = imageLoader,
                        isKeep = true,
                        isAutoPlaying = isGroupVisible,
                        syncToken = syncPlaybackEpoch,
                        onOpenFullScreen = { onOpenFullScreen(origEntry.media) },
                        onToggleRole = { onSelectOriginal(origEntry.media.id) },
                        modifier = Modifier.weight(1f)
                    )
                    duplicateEntries.firstOrNull()?.let { dupEntry ->
                        VisualMediaGridTile(
                            entry = dupEntry,
                            rankBadge = "#1",
                            imageLoader = imageLoader,
                            isKeep = false,
                            isAutoPlaying = isGroupVisible,
                            syncToken = syncPlaybackEpoch,
                            onOpenFullScreen = { onOpenFullScreen(dupEntry.media) },
                            onToggleRole = { onSelectOriginal(dupEntry.media.id) },
                            modifier = Modifier.weight(1f)
                        )
                    }
                }

                // Single centered Compare badge between the two items
                CenterComparePill(
                    totalCount = group.entries.size,
                    onClick = onCompare,
                    modifier = Modifier.align(Alignment.Center)
                )
            } else {
                // 3+ items: Fixed ORIG/KEEP pinned on left, horizontal scrollable ranked duplicates on right
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    VisualMediaGridTile(
                        entry = origEntry,
                        rankBadge = "ORIG",
                        imageLoader = imageLoader,
                        isKeep = true,
                        isAutoPlaying = isGroupVisible,
                        syncToken = syncPlaybackEpoch,
                        onOpenFullScreen = { onOpenFullScreen(origEntry.media) },
                        onToggleRole = { onSelectOriginal(origEntry.media.id) },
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
                                isKeep = false,
                                isAutoPlaying = isGroupVisible,
                                syncToken = syncPlaybackEpoch,
                                onOpenFullScreen = { onOpenFullScreen(dupEntry.media) },
                                onToggleRole = { onSelectOriginal(dupEntry.media.id) },
                                modifier = Modifier.width(156.dp)
                            )
                        }
                    }
                }

                // Single centered Compare pill right on the divider between fixed ORIG and scrollable duplicates
                CenterComparePill(
                    totalCount = group.entries.size,
                    onClick = onCompare,
                    modifier = Modifier
                        .align(Alignment.CenterStart)
                        .padding(start = 132.dp)
                )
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
    isKeep: Boolean,
    isAutoPlaying: Boolean,
    syncToken: Long,
    onOpenFullScreen: () -> Unit,
    onToggleRole: () -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val media = entry.media

    val request = remember(media.uri, media.isVideo) {
        ImageRequest.Builder(context)
            .data(media.uri)
            .apply {
                if (media.isVideo) {
                    videoFrameMillis(1000L)
                }
            }
            .crossfade(true)
            .build()
    }

    Surface(
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(
            width = if (isKeep) 2.dp else 1.dp,
            color = if (isKeep) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant
        ),
        modifier = modifier
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(178.dp)
                .background(Color(0xFF14141A))
                .pointerInput(media.id) {
                    detectTapGestures(
                        onTap = { onOpenFullScreen() },
                        onLongPress = { onOpenFullScreen() }
                    )
                }
        ) {
            // Always show underlying first frame so there is never a blank surface while ExoPlayer buffers
            AsyncImage(
                model = request,
                imageLoader = imageLoader,
                contentDescription = media.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier.fillMaxSize()
            )

            // Synced auto-play video overlay when visible on screen; auto-pauses & resets to 0 when scrolled away
            if (media.isVideo && isAutoPlaying) {
                SyncedAutoPlayVideoSurface(
                    uri = media.uri,
                    isPlaying = true,
                    syncToken = syncToken,
                    modifier = Modifier.fillMaxSize()
                )
            }

            // Top-left KEEP / DEL action pill + hierarchy rank (#1, #2, ...)
            Row(
                modifier = Modifier
                    .align(Alignment.TopStart)
                    .padding(5.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Surface(
                    onClick = onToggleRole,
                    color = if (isKeep) MaterialTheme.colorScheme.primary else Color.Black.copy(alpha = 0.72f),
                    shape = RoundedCornerShape(6.dp)
                ) {
                    Text(
                        text = if (isKeep) "KEEP" else "DEL $rankBadge",
                        fontSize = 10.sp,
                        fontWeight = FontWeight.Bold,
                        color = if (isKeep) MaterialTheme.colorScheme.onPrimary else Color.White,
                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
                    )
                }
            }

            // Top-right Fullscreen expand icon
            Surface(
                onClick = onOpenFullScreen,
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

            // Bottom subtle gradient overlay with compact metadata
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

@Composable
fun SyncedAutoPlayVideoSurface(
    uri: Uri,
    isPlaying: Boolean,
    syncToken: Long,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    val exoPlayer = remember(uri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(ExoMediaItem.fromUri(uri))
            repeatMode = Player.REPEAT_MODE_ONE
            volume = 0f
            prepare()
        }
    }

    LaunchedEffect(exoPlayer, isPlaying, syncToken) {
        if (isPlaying) {
            exoPlayer.seekTo(0L)
            exoPlayer.playWhenReady = true
            exoPlayer.play()
        } else {
            exoPlayer.pause()
            exoPlayer.seekTo(0L)
        }
    }

    DisposableEffect(exoPlayer) {
        onDispose {
            exoPlayer.pause()
            exoPlayer.seekTo(0L)
            exoPlayer.release()
        }
    }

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

@Composable
fun InlineVideoPlayer(
    uri: Uri,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
    useController: Boolean = false
) {
    val context = LocalContext.current
    val exoPlayer = remember(uri) {
        ExoPlayer.Builder(context).build().apply {
            setMediaItem(ExoMediaItem.fromUri(uri))
            repeatMode = Player.REPEAT_MODE_ONE
            prepare()
        }
    }

    LaunchedEffect(exoPlayer, isPlaying) {
        exoPlayer.playWhenReady = isPlaying
        if (isPlaying) exoPlayer.play() else exoPlayer.pause()
    }

    DisposableEffect(exoPlayer) {
        onDispose {
            exoPlayer.release()
        }
    }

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
            .apply {
                if (media.isVideo) {
                    videoFrameMillis(1000L)
                }
            }
            .crossfade(true)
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
                    text = "Synced • ${formatDuration(media.durationMs)}",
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
                            .crossfade(true)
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
                                        text = if (isOrig) "ORIG / KEEP" else "DELETE #${safeCopyIndex + 1}",
                                        fontSize = 10.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = if (isOrig) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.error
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
                                    OutlinedButton(
                                        onClick = { onMarkDelete(entry.media.id) },
                                        modifier = Modifier
                                            .weight(1f)
                                            .height(28.dp),
                                        enabled = !isMarkedDelete,
                                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                                    ) {
                                        Text(
                                            text = if (isMarkedDelete) "Marked" else "Delete",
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