package com.dupclean.studio

import android.app.Activity
import android.os.Build
import android.provider.MediaStore
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.IntentSenderRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DupCleanScreen() {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val exclusionPrefs = remember { FolderExclusionPrefs(context) }

    var groups by remember { mutableStateOf<List<DuplicateGroup>>(emptyList()) }
    var isScanning by remember { mutableStateOf(false) }
    var comparingGroup by remember { mutableStateOf<DuplicateGroup?>(null) }
    var showExclusionSheet by remember { mutableStateOf(false) }
    var excludedFolders by remember { mutableStateOf(exclusionPrefs.getExcludedFolders().toList()) }

    fun triggerScan() {
        scope.launch {
            isScanning = true
            groups = withContext(Dispatchers.IO) {
                MediaScanner.scanDuplicates(context.contentResolver, exclusionPrefs)
            }
            isScanning = false
        }
    }

    val deleteLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartIntentSenderForResult()
    ) { result ->
        if (result.resultCode == Activity.RESULT_OK) {
            triggerScan()
        }
    }

    fun requestBatchDelete(targetEntries: List<DuplicateEntry>) {
        val uris = targetEntries.map { it.media.uri }
        if (uris.isEmpty()) return
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val pendingIntent = MediaStore.createDeleteRequest(context.contentResolver, uris)
            deleteLauncher.launch(IntentSenderRequest.Builder(pendingIntent.intentSender).build())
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

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text("DupClean Studio v3", fontWeight = FontWeight.Bold) },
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
                        text = "Duplicate & Screenshot Scanner",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold
                    )
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "Groups found: ${groups.size} | Excluded folders: ${excludedFolders.size}",
                        style = MaterialTheme.typography.bodySmall
                    )
                    Spacer(Modifier.height(12.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Button(onClick = { triggerScan() }, enabled = !isScanning) {
                            Text(if (isScanning) "Scanning..." else "Scan Now")
                        }
                        OutlinedButton(onClick = { showExclusionSheet = true }) {
                            Text("Exclude Folders")
                        }
                        val markedAll = groups.flatMap { g ->
                            g.entries.filter { it.role == SourceRole.MARKED_DELETE }
                        }
                        if (markedAll.isNotEmpty()) {
                            FilledTonalButton(onClick = { requestBatchDelete(markedAll) }) {
                                Icon(Icons.Default.Delete, contentDescription = null)
                                Spacer(Modifier.width(4.dp))
                                Text("Clean (${markedAll.size})")
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(12.dp))

            LazyColumn(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                items(groups, key = { it.groupId }) { group ->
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
                    text = group.matchReason,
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
    val rightItem = group.entries.firstOrNull { it.media.id != leftItem.media.id } ?: group.entries.last()

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = MaterialTheme.shapes.large,
            tonalElevation = 6.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "Side-by-Side Comparison",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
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
    onAddFolder: (String) -> Unit,
    onRemoveFolder: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var customPath by remember { mutableStateOf("") }
    val presets = listOf("DCIM/Camera", "Pictures/WhatsApp Images", "Pictures/Instagram")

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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                presets.forEach { preset ->
                    AssistChip(
                        onClick = { onAddFolder(preset) },
                        label = { Text(preset) }
                    )
                }
            }
            Spacer(Modifier.height(8.dp))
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
    return if (mb >= 1.0) String.format(Locale.US, "%.2f MB", mb)
    else String.format(Locale.US, "%.1f KB", kb)
}

private fun formatTimestamp(epochSec: Long): String {
    val sdf = SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.US)
    return sdf.format(Date(epochSec * 1000L))
}
