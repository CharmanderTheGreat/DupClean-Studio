package com.example.mediadeduplicator.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.DeleteSweep
import androidx.compose.material.icons.filled.Image
import androidx.compose.material.icons.filled.Movie
import androidx.compose.material.icons.filled.Radar
import androidx.compose.material.icons.filled.Screenshot
import androidx.compose.material3.AssistChip
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil.compose.AsyncImage
import com.example.mediadeduplicator.model.DuplicateGroup
import com.example.mediadeduplicator.model.MatchStrictness
import com.example.mediadeduplicator.model.MediaItem
import com.example.mediadeduplicator.model.MediaKind
import com.example.mediadeduplicator.model.MediaSourceCategory

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DeduplicatorScreen(
    uiState: DeduplicatorUiState,
    hasMediaPermission: Boolean,
    onRequestPermission: () -> Unit,
    onStartScan: () -> Unit,
    onSelectStrictness: (MatchStrictness) -> Unit,
    onSelectFilter: (MediaFilter) -> Unit,
    onToggleItem: (android.net.Uri) -> Unit,
    onPromoteOriginal: (groupId: String, keeperUri: android.net.Uri) -> Unit,
    onSelectGroupDuplicates: (DuplicateGroup) -> Unit,
    onSelectScreenshotsOnly: () -> Unit,
    onDeleteSelected: () -> Unit
) {
    val visibleGroups = when (uiState.filter) {
        MediaFilter.ALL -> uiState.groups
        MediaFilter.IG_VS_SCREENSHOT -> uiState.groups.filter { group ->
            group.items.any { it.sourceCategory == MediaSourceCategory.SCREENSHOT_OR_RECORDING }
        }
        MediaFilter.IMAGES -> uiState.groups.filter { it.kind == MediaKind.IMAGE }
        MediaFilter.VIDEOS -> uiState.groups.filter { it.kind == MediaKind.VIDEO }
    }

    val selectedBytes = uiState.groups
        .flatMap { it.items }
        .filter { it.uri in uiState.selectedForDeletion }
        .sumOf { it.sizeBytes }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = "DupClean Studio",
                            style = MaterialTheme.typography.titleLarge,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = "Smart Original (IG/Camera) vs Screenshot Cleaner",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            )
        },
        bottomBar = {
            if (uiState.selectedForDeletion.isNotEmpty()) {
                Surface(
                    tonalElevation = 4.dp,
                    shadowElevation = 8.dp,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = "${uiState.selectedForDeletion.size} duplicate/SS selected",
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold
                            )
                            Text(
                                text = "Free up ${FormatUtils.formatBytes(selectedBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                        Button(
                            onClick = onDeleteSelected,
                            colors = ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error
                            )
                        ) {
                            Icon(
                                imageVector = Icons.Default.DeleteSweep,
                                contentDescription = null,
                                modifier = Modifier.size(18.dp)
                            )
                            Spacer(modifier = Modifier.width(6.dp))
                            Text("Delete")
                        }
                    }
                }
            }
        }
    ) { paddingValues ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(paddingValues),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            if (!hasMediaPermission) {
                item {
                    PermissionBannerCard(onRequestPermission = onRequestPermission)
                }
            }

            item {
                ScanControlCard(
                    uiState = uiState,
                    enabled = hasMediaPermission && !uiState.isScanning,
                    onStartScan = onStartScan,
                    onSelectStrictness = onSelectStrictness
                )
            }

            if (uiState.groups.isNotEmpty()) {
                item {
                    SummaryMetricsRow(uiState = uiState)
                }

                item {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            modifier = Modifier
                                .fillMaxWidth()
                                .horizontalScroll(rememberScrollState())
                        ) {
                            val ssGroupCount = uiState.groups.count { g ->
                                g.items.any { it.sourceCategory == MediaSourceCategory.SCREENSHOT_OR_RECORDING }
                            }
                            MediaFilter.entries.forEach { filter ->
                                FilterChip(
                                    selected = uiState.filter == filter,
                                    onClick = { onSelectFilter(filter) },
                                    label = {
                                        Text(
                                            when (filter) {
                                                MediaFilter.ALL -> "All (${uiState.groups.size})"
                                                MediaFilter.IG_VS_SCREENSHOT -> "Orig vs SS ($ssGroupCount)"
                                                MediaFilter.IMAGES -> "Images (${uiState.groups.count { it.kind == MediaKind.IMAGE }})"
                                                MediaFilter.VIDEOS -> "Videos (${uiState.groups.count { it.kind == MediaKind.VIDEO }})"
                                            }
                                        )
                                    }
                                )
                            }
                        }

                        AssistChip(
                            onClick = onSelectScreenshotsOnly,
                            leadingIcon = {
                                Icon(
                                    imageVector = Icons.Default.Screenshot,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp)
                                )
                            },
                            label = { Text("Select Screenshots Only (Keep IG / Originals)") }
                        )
                    }
                }

                items(visibleGroups, key = { it.groupId }) { group ->
                    DuplicateGroupCard(
                        group = group,
                        selectedUris = uiState.selectedForDeletion,
                        onToggleItem = onToggleItem,
                        onPromoteOriginal = { uri -> onPromoteOriginal(group.groupId, uri) },
                        onSelectAllDuplicates = { onSelectGroupDuplicates(group) }
                    )
                }
            } else if (!uiState.isScanning && uiState.statusMessage != null) {
                item {
                    Card(
                        colors = CardDefaults.cardColors(
                            containerColor = MaterialTheme.colorScheme.surfaceVariant
                        ),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = uiState.statusMessage,
                            style = MaterialTheme.typography.bodyMedium,
                            modifier = Modifier.padding(16.dp)
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionBannerCard(onRequestPermission: () -> Unit) {
    Card(
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.errorContainer
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Media Access Required",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Spacer(modifier = Modifier.height(4.dp))
            Text(
                text = "Grant photo and video access so DupClean can compare Instagram/original saves against screenshots.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer
            )
            Spacer(modifier = Modifier.height(10.dp))
            Button(onClick = onRequestPermission) {
                Text("Grant Permissions")
            }
        }
    }
}

@Composable
private fun ScanControlCard(
    uiState: DeduplicatorUiState,
    enabled: Boolean,
    onStartScan: () -> Unit,
    onSelectStrictness: (MatchStrictness) -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            Text(
                text = "Detection Mode",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold
            )
            Spacer(modifier = Modifier.height(8.dp))

            MatchStrictness.entries.forEach { mode ->
                val isSelected = uiState.strictness == mode
                Surface(
                    onClick = { onSelectStrictness(mode) },
                    shape = RoundedCornerShape(10.dp),
                    color = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        MaterialTheme.colorScheme.surface
                    },
                    border = BorderStroke(
                        width = 1.dp,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.outlineVariant
                        }
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp)
                ) {
                    Column(modifier = Modifier.padding(12.dp)) {
                        Text(
                            text = mode.label,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = mode.description,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            Spacer(modifier = Modifier.height(12.dp))

            Button(
                onClick = onStartScan,
                enabled = enabled,
                modifier = Modifier.fillMaxWidth()
            ) {
                Icon(imageVector = Icons.Default.Radar, contentDescription = null)
                Spacer(modifier = Modifier.width(8.dp))
                Text(if (uiState.isScanning) "Scanning..." else "Scan Photos & Videos")
            }

            if (uiState.isScanning) {
                Spacer(modifier = Modifier.height(10.dp))
                LinearProgressIndicator(
                    progress = { uiState.scanProgress },
                    modifier = Modifier.fillMaxWidth()
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = uiState.scanPhase,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun SummaryMetricsRow(uiState: DeduplicatorUiState) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        MetricCard(
            title = "Groups",
            value = uiState.summary.duplicateGroupsCount.toString(),
            modifier = Modifier.weight(1f)
        )
        MetricCard(
            title = "Copies / SS",
            value = uiState.summary.duplicateFilesCount.toString(),
            modifier = Modifier.weight(1f)
        )
        MetricCard(
            title = "Savings",
            value = FormatUtils.formatBytes(uiState.summary.potentialSavingsBytes),
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun MetricCard(title: String, value: String, modifier: Modifier = Modifier) {
    Card(
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.secondaryContainer),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = value,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSecondaryContainer
            )
        }
    }
}

@Composable
private fun DuplicateGroupCard(
    group: DuplicateGroup,
    selectedUris: Set<android.net.Uri>,
    onToggleItem: (android.net.Uri) -> Unit,
    onPromoteOriginal: (android.net.Uri) -> Unit,
    onSelectAllDuplicates: () -> Unit
) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        elevation = CardDefaults.cardElevation(defaultElevation = 2.dp)
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = if (group.kind == MediaKind.VIDEO) Icons.Default.Movie else Icons.Default.Image,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary
                    )
                    Spacer(modifier = Modifier.width(8.dp))
                    Column {
                        Text(
                            text = "${group.items.size} items • ${group.visualSimilarityPercent}% visual match",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold
                        )
                        Text(
                            text = group.matchReason,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                }

                OutlinedButton(
                    onClick = onSelectAllDuplicates,
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text("Check Copies", style = MaterialTheme.typography.labelSmall)
                }
            }

            Spacer(modifier = Modifier.height(10.dp))
            HorizontalDivider()
            Spacer(modifier = Modifier.height(8.dp))

            group.items.forEachIndexed { index, item ->
                val isOriginalKeeper = index == 0
                val isChecked = item.uri in selectedUris
                MediaCandidateRow(
                    item = item,
                    isOriginalKeeper = isOriginalKeeper,
                    isChecked = isChecked,
                    onToggle = { onToggleItem(item.uri) },
                    onMakeOriginal = { onPromoteOriginal(item.uri) }
                )
                if (index < group.items.lastIndex) {
                    Spacer(modifier = Modifier.height(8.dp))
                }
            }
        }
    }
}

@Composable
private fun MediaCandidateRow(
    item: MediaItem,
    isOriginalKeeper: Boolean,
    isChecked: Boolean,
    onToggle: () -> Unit,
    onMakeOriginal: () -> Unit
) {
    Surface(
        shape = RoundedCornerShape(10.dp),
        color = if (isOriginalKeeper) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.surface
        },
        border = BorderStroke(
            width = if (isOriginalKeeper) 1.5.dp else 1.dp,
            color = if (isOriginalKeeper) {
                MaterialTheme.colorScheme.primary
            } else {
                MaterialTheme.colorScheme.outlineVariant
            }
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.padding(8.dp)
        ) {
            AsyncImage(
                model = item.uri,
                contentDescription = item.displayName,
                contentScale = ContentScale.Crop,
                modifier = Modifier
                    .size(60.dp)
                    .clip(RoundedCornerShape(8.dp))
            )

            Spacer(modifier = Modifier.width(10.dp))

            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = item.displayName,
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f, fill = false)
                    )
                    if (isOriginalKeeper) {
                        Spacer(modifier = Modifier.width(6.dp))
                        Icon(
                            imageVector = Icons.Default.CheckCircle,
                            contentDescription = "Kept original",
                            tint = MaterialTheme.colorScheme.primary,
                            modifier = Modifier.size(16.dp)
                        )
                    }
                }

                // Source Tag Badge: e.g., [Instagram / Saved] vs [Screenshot / ScreenRec]
                Text(
                    text = item.sourceCategory.badgeLabel,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (item.sourceCategory == MediaSourceCategory.SCREENSHOT_OR_RECORDING) {
                        MaterialTheme.colorScheme.error
                    } else {
                        MaterialTheme.colorScheme.primary
                    }
                )

                val specLine = buildString {
                    append(FormatUtils.formatBytes(item.sizeBytes))
                    if (item.kind == MediaKind.VIDEO) {
                        append(" • Dur: ${FormatUtils.formatDuration(item.durationMs)}")
                    }
                    if (item.width > 0 && item.height > 0) {
                        append(" • ${item.width}x${item.height}")
                    }
                }

                Text(
                    text = specLine,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )

                if (item.relativePath.isNotBlank()) {
                    Text(
                        text = item.relativePath,
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            if (!isOriginalKeeper) {
                Column(horizontalAlignment = Alignment.End) {
                    Checkbox(
                        checked = isChecked,
                        onCheckedChange = { onToggle() }
                    )
                    TextButton(
                        onClick = onMakeOriginal,
                        contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp)
                    ) {
                        Text("Set Orig", style = MaterialTheme.typography.labelSmall)
                    }
                }
            } else {
                Column(
                    horizontalAlignment = Alignment.CenterHorizontally,
                    modifier = Modifier.padding(horizontal = 8.dp)
                ) {
                    Text(
                        text = "ORIG",
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "KEEP",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                }
            }
        }
    }
}
