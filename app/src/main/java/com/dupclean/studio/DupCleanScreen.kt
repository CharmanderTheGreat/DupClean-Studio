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
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ChevronLeft
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Compare
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.FolderOff
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import coil.compose.AsyncImage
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

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DupCleanScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val exclusionPrefs = remember { FolderExclusionPrefs(context) }
    val hashCachePrefs = remember { HashCachePrefs(context) }

    var groups by remember { mutableStateOf<List<DuplicateGroup>>(emptyList()) }
    var detectedFolders by remember { mutableStateOf<List<String>>(emptyList()) }
    var scanStats by remember { mutableStateOf<ScanStats?>(null) }
    var scanJob by remember { mutableStateOf<Job?>(null) }
    var scanProgress by remember { mutableStateOf<ScanProgress?>(null) }
    var selectedTab by remember { mutableStateOf(MediaFilterTab.ALL) }
    var screenshotsOnlyMode by remember { mutableStateOf(false) }
    var comparingGroup by remember { mutableStateOf<DuplicateGroup?>(null) }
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

    val markedAll = remember(groups) {
        groups.flatMap { g -> g.entries.filter { it.role == SourceRole.MARKED_DELETE } }
    }
    val totalReclaimableBytes = remember(markedAll) {
        markedAll.sumOf { it.media.sizeBytes }
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("DupClean Studio v3.1", fontWeight = FontWeight.Bold) },
                actions = {
                    IconButton(onClick = { showExclusionSheet = true }) {
                        Icon(Icons.Default.FolderOff, contentDescription = "Exclude Folders")
                    }
                    IconButton(onClick = { triggerScan() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "Scan Media")
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(16.dp)
        ) {
            Card(modifier = Modifier.fillMaxWidth()) {
                Column(modifier = Modifier.padding(16.dp)) {
                    Text(
                        text = "Pre-Scan Suggestions & Controls",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Tap folders to exclude before scanning, or toggle Screenshots Only:",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(8.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        FilterChip(
                            selected = screenshotsOnlyMode,
                            onClick = { screenshotsOnlyMode = !screenshotsOnlyMode },
                            label = { Text("Screenshots Only") }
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
                                    Text(if (isExcluded) "Skipped: $folder" else "Skip $folder")
                                }
                            )
                        }
                    }

                    scanProgress?.let { progress ->
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = progress.stage,
                            style = MaterialTheme.typography.labelMedium
                        )
                        Spacer(Modifier.height(4.dp))
                        if (progress.total > 0) {
                            LinearProgressIndicator(
                                progress = { progress.processed.toFloat() / progress.total.toFloat() },
                                modifier = Modifier.fillMaxWidth()
                            )
                        } else {
                            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                        }
                    }

                    scanStats?.let { stats ->
                        if (!isScanning) {
                            Spacer(Modifier.height(10.dp))
                            Surface(
                                color = MaterialTheme.colorScheme.secondaryContainer,
                                shape = MaterialTheme.shapes.small,
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(10.dp)) {
                                    Text(
                                        text = "Scan Summary Indicator",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold
                                    )
                                    Text(
                                        text = "Photos: ${stats.totalQueriedImages} • Videos: ${stats.totalQueriedVideos} • Skipped: ${stats.excludedSkippedCount}",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Text(
                                        text = "Exact Matches: ${stats.exactMatchedCount} • Visual Hashed: ${stats.visualHashedCount} • Groups: ${groups.size}",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                    Text(
                                        text = "Marked for Delete: ${markedAll.size} files (${formatBytes(totalReclaimableBytes)})",
                                        style = MaterialTheme.typography.bodySmall,
                                        fontWeight = FontWeight.SemiBold
                                    )
                                }
                            }
                        }
                    }

                    Spacer(Modifier.height(12.dp))
                    Row(
                        modifier = Modifier.horizontalScroll(rememberScrollState()),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        if (isScanning) {
                            OutlinedButton(onClick = { scanJob?.cancel() }) {
                                Icon(Icons.Default.Close, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text("Cancel Scan")
                            }
                        } else {
                            Button(onClick = { triggerScan() }) {
                                Text("Scan Now")
                            }
                        }
                        OutlinedButton(onClick = { showExclusionSheet = true }) {
                            Text("All Exclusions (${excludedFolders.size})")
                        }
                        if (markedAll.isNotEmpty()) {
                            FilledTonalButton(onClick = { requestBatchDelete(markedAll) }) {
                                Icon(Icons.Default.Delete, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text("Clean (${markedAll.size} • ${formatBytes(totalReclaimableBytes)})")
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(10.dp))

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                MediaFilterTab.entries.forEach { tab ->
                    FilterChip(
                        selected = selectedTab == tab,
                        onClick = { selectedTab = tab },
                        label = { Text(tab.label) }
                    )
                }
            }

            Spacer(Modifier.height(10.dp))

            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(filteredGroups, key = { it.groupId }) { group ->
                    DuplicateGroupCard(
                        group = group,
                        onCompare = { comparingGroup = group },
                        onSelectOriginal = { targetId ->
                            applyRoleSelection(group.groupId, targetId, SourceRole.ORIG_KEEP)
                        }
                    )
                }
            }
        }
    }

    comparingGroup?.let { activeGroup ->
        SideBySideCompareDialog(
            group = activeGroup,
            onDismiss = { comparingGroup = null },
            onMakeOriginal = { selectedId ->
                applyRoleSelection(activeGroup.groupId, selectedId, SourceRole.ORIG_KEEP)
            },
            onMarkDelete = { selectedId ->
                applyRoleSelection(activeGroup.groupId, selectedId, SourceRole.MARKED_DELETE)
            }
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
fun DuplicateGroupCard(
    group: DuplicateGroup,
    onCompare: () -> Unit,
    onSelectOriginal: (Long) -> Unit
) {
    OutlinedCard(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "${group.matchReason} (${group.entries.size})",
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = FontWeight.Bold
                )
                TextButton(onClick = onCompare) {
                    Icon(Icons.Default.Compare, contentDescription = null)
                    Spacer(Modifier.width(4.dp))
                    Text("Compare")
                }
            }
            group.entries.forEach { entry ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(entry.media.displayName, style = MaterialTheme.typography.bodyMedium)
                        Text(
                            text = "${entry.media.relativePath} • ${formatBytes(entry.media.sizeBytes)}",
                            style = MaterialTheme.typography.bodySmall
                        )
                    }
                    FilterChip(
                        selected = entry.role == SourceRole.ORIG_KEEP,
                        onClick = { onSelectOriginal(entry.media.id) },
                        label = {
                            Text(
                                if (entry.role == SourceRole.ORIG_KEEP) "ORIG / KEEP"
                                else "MARKED DELETE"
                            )
                        }
                    )
                }
            }
        }
    }
}

@Composable
fun SideBySideCompareDialog(
    group: DuplicateGroup,
    onDismiss: () -> Unit,
    onMakeOriginal: (Long) -> Unit,
    onMarkDelete: (Long) -> Unit
) {
    val leftItem = group.entries.firstOrNull { it.role == SourceRole.ORIG_KEEP } ?: group.entries.first()
    val rightCandidates = remember(group, leftItem) {
        group.entries.filter { it.media.id != leftItem.media.id }.ifEmpty { listOf(group.entries.last()) }
    }
    var copyIndex by remember(group.groupId, rightCandidates.size) { mutableIntStateOf(0) }
    val safeCopyIndex = copyIndex.coerceIn(0, rightCandidates.lastIndex)
    val rightItem = rightCandidates[safeCopyIndex]

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.large,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "Side-by-Side Comparison",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    if (rightCandidates.size > 1) {
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            IconButton(
                                onClick = { copyIndex = (safeCopyIndex - 1).coerceAtLeast(0) },
                                enabled = safeCopyIndex > 0
                            ) {
                                Icon(Icons.Default.ChevronLeft, contentDescription = "Previous Copy")
                            }
                            Text(
                                text = "Copy ${safeCopyIndex + 1} of ${rightCandidates.size}",
                                style = MaterialTheme.typography.labelMedium
                            )
                            IconButton(
                                onClick = {
                                    copyIndex = (safeCopyIndex + 1).coerceAtMost(rightCandidates.lastIndex)
                                },
                                enabled = safeCopyIndex < rightCandidates.lastIndex
                            ) {
                                Icon(Icons.Default.ChevronRight, contentDescription = "Next Copy")
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(leftItem, rightItem).forEach { entry ->
                        val isOrig = entry.role == SourceRole.ORIG_KEEP
                        val isMarkedDelete = entry.role == SourceRole.MARKED_DELETE
                        Surface(
                            border = BorderStroke(
                                width = if (isOrig) 2.dp else 1.dp,
                                color = if (isOrig) MaterialTheme.colorScheme.primary
                                else MaterialTheme.colorScheme.outline
                            ),
                            shape = MaterialTheme.shapes.medium,
                            modifier = Modifier.weight(1f)
                        ) {
                            Column(modifier = Modifier.padding(8.dp)) {
                                AsyncImage(
                                    model = entry.media.uri,
                                    contentDescription = entry.media.displayName,
                                    contentScale = ContentScale.Fit,
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(150.dp)
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = if (isOrig) "ORIG / KEEP" else "MARKED DELETE",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold
                                )
                                Text(
                                    text = "${entry.media.width} x ${entry.media.height}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    text = formatBytes(entry.media.sizeBytes),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                if (entry.media.isVideo) {
                                    Text(
                                        text = "Duration: ${entry.media.durationMs / 1000}s",
                                        style = MaterialTheme.typography.bodySmall
                                    )
                                }
                                Text(
                                    text = formatTimestamp(entry.media.dateAddedSec),
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    text = entry.media.relativePath,
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Spacer(Modifier.height(6.dp))
                                Button(
                                    onClick = { onMakeOriginal(entry.media.id) },
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = !isOrig
                                ) {
                                    Text(if (isOrig) "Kept Original" else "Make This Orig")
                                }
                                Spacer(Modifier.height(4.dp))
                                OutlinedButton(
                                    onClick = { onMarkDelete(entry.media.id) },
                                    modifier = Modifier.fillMaxWidth(),
                                    enabled = !isMarkedDelete
                                ) {
                                    Text(if (isMarkedDelete) "Marked Delete" else "Mark Delete")
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End
                ) {
                    TextButton(onClick = onDismiss) {
                        Text("Close")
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
            Text(
                text = "Detected & Suggested Folders",
                style = MaterialTheme.typography.labelMedium
            )
            Spacer(Modifier.height(4.dp))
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
                        label = { Text(folder) }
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
                    label = { Text("Custom folder path") },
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
                    Text(folder, style = MaterialTheme.typography.bodyMedium)
                    TextButton(onClick = { onRemoveFolder(folder) }) {
                        Text("Remove")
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

private fun formatTimestamp(epochSec: Long): String {
    val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
    return sdf.format(Date(epochSec * 1000L))
}
