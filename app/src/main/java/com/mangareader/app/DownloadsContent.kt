package com.mangareader.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DownloadsHeader(
    seriesCount: Int,
    downloadCount: Int,
    totalSize: Long,
    queued: Int,
    failedCount: Int,
    onOpenQueue: () -> Unit,
    onCheckOffline: () -> Unit,
    checkingOffline: Boolean,
    previousSnapshot: Boolean = false,
    onAuditStorage: () -> Unit = {},
    auditingStorage: Boolean = false,
    auditEnabled: Boolean = true,
    repairEnabled: Boolean = auditEnabled,
    checkingIndex: Boolean = false,
    indexProgress: DownloadScanProgress? = null,
    scanSlow: Boolean = false,
) {
    Column(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Downloads", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
            FilledTonalButton(onClick = onOpenQueue) {
                Text(
                    when {
                        failedCount > 0 && queued > 0 -> "$queued queued · $failedCount failed"
                        failedCount > 0 -> "$failedCount failed"
                        queued > 0 -> "$queued queued"
                        else -> "Queue"
                    },
                )
            }
        }
        Surface(
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.surfaceContainerLow,
            shape = MaterialTheme.shapes.large,
        ) {
            Column(
                modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val label = if (previousSnapshot) "previously verified" else "verified"
                Text(
                    if (seriesCount > 0) "$seriesCount series · $downloadCount $label · ${formatBytes(totalSize)}"
                    else "Your offline manga and anime",
                    style = MaterialTheme.typography.labelLarge,
                )
                if (checkingIndex) {
                    Text(
                        indexProgress?.label ?: "Preparing local download check…",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    val total = indexProgress?.total
                    if (indexProgress != null && total != null && total > 0) {
                        LinearProgressIndicator(
                            progress = { (indexProgress.checked.toFloat() / total).coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth(),
                        )
                    } else if (!auditingStorage && !checkingOffline) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                    if (scanSlow) {
                        Text("Indexing continues when you switch apps.", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (auditingStorage || checkingOffline) {
                    Text(
                        if (auditingStorage) "Auditing storage…" else "Checking offline chapters…",
                        style = MaterialTheme.typography.bodySmall,
                    )
                    if (!checkingIndex || (indexProgress?.total ?: 0) <= 0) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
                FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    TextButton(
                        onClick = onCheckOffline,
                        enabled = repairEnabled && !auditingStorage && !checkingOffline,
                    ) { Text("Check offline chapters") }
                    TextButton(
                        onClick = onAuditStorage,
                        enabled = auditEnabled && !auditingStorage && !checkingOffline,
                    ) { Text("Storage audit") }
                }
            }
        }
    }
}

@Composable
internal fun DownloadsTools(
    query: String,
    onQueryChange: (String) -> Unit,
    sortMode: DownloadsSortMode,
    onSortModeChange: (DownloadsSortMode) -> Unit,
    descending: Boolean,
    onDescendingChange: (Boolean) -> Unit,
    mediaFilter: DownloadsMediaFilter,
    onMediaFilterChange: (DownloadsMediaFilter) -> Unit,
    onClear: () -> Unit,
    shownCount: Int,
    totalCount: Int,
    shownDownloadCount: Int,
    shownSize: Long,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 6.dp),
        shape = MaterialTheme.shapes.large,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            OutlinedTextField(
                value = query,
                onValueChange = onQueryChange,
                modifier = Modifier.fillMaxWidth(),
                singleLine = true,
                label = { Text("Search downloads") },
                placeholder = { Text("Series or chapter name") },
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                shape = MaterialTheme.shapes.large,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                DownloadsViewMenu(label = "Type: ${mediaFilter.label}", modifier = Modifier.weight(1f)) { close ->
                    DownloadsMediaFilter.entries.forEach { option ->
                        DownloadsMenuOption(option.label, mediaFilter == option) {
                            onMediaFilterChange(option)
                            close()
                        }
                    }
                }
                val direction = if (descending) "↓" else "↑"
                DownloadsViewMenu(label = "Sort: ${sortMode.label} $direction", modifier = Modifier.weight(1f)) { close ->
                    DownloadsSortMode.entries.forEach { option ->
                        DownloadsMenuOption(option.label, sortMode == option) {
                            onSortModeChange(option)
                            close()
                        }
                    }
                    HorizontalDivider()
                    DownloadsMenuOption("Ascending ↑", !descending) {
                        onDescendingChange(false)
                        close()
                    }
                    DownloadsMenuOption("Descending ↓", descending) {
                        onDescendingChange(true)
                        close()
                    }
                    if (downloadsViewIsActive(query, sortMode, descending, mediaFilter)) {
                        HorizontalDivider()
                        DropdownMenuItem(text = { Text("Reset view") }, onClick = { onClear(); close() })
                    }
                }
            }
            if (query.isNotBlank() || mediaFilter != DownloadsMediaFilter.ALL) {
                Text(
                    "Showing $shownCount of $totalCount · $shownDownloadCount downloads · ${formatBytes(shownSize)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (mediaFilter == DownloadsMediaFilter.ANIME) {
                AnimeOfflineDownloadsPanel(query = query)
            }
        }
    }
}

@Composable
private fun DownloadsViewMenu(
    label: String,
    modifier: Modifier = Modifier,
    content: @Composable (close: () -> Unit) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(modifier = modifier) {
        OutlinedButton(
            onClick = { expanded = true },
            modifier = Modifier.fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp),
        ) {
            Text(label, modifier = Modifier.weight(1f))
            Icon(Icons.Default.ArrowDropDown, contentDescription = null)
        }
        DropdownMenu(expanded = expanded, onDismissRequest = { expanded = false }) {
            content { expanded = false }
        }
    }
}

@Composable
private fun DownloadsMenuOption(label: String, isSelected: Boolean, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(label) },
        onClick = onClick,
        modifier = Modifier.semantics { selected = isSelected },
        trailingIcon = if (isSelected) {
            { Icon(Icons.Default.Check, contentDescription = null) }
        } else null,
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun DownloadsSeriesRow(
    entry: DownloadedSeries,
    dim: Boolean,
    badgeLocal: Boolean,
    unread: Int?,
    onOpen: () -> Unit,
    onDelete: () -> Unit,
    enabled: Boolean = true,
    deleteEnabled: Boolean = enabled,
    allowPagePreview: Boolean = enabled,
) {
    val isAnime = entry.sourceId.isAnimeExtensionSourceId()
    val unit = when {
        isAnime && entry.chapters.size == 1 -> "episode"
        isAnime -> "episodes"
        entry.chapters.size == 1 -> "chapter"
        else -> "chapters"
    }
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                modifier = Modifier.weight(1f)
                    .clickable(enabled = enabled, role = Role.Button, onClick = onOpen)
                    .padding(start = 10.dp, top = 8.dp, bottom = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                DownloadsThumbnail(
                    entry = entry,
                    allowPage = allowPagePreview && !isAnime,
                    modifier = Modifier.width(56.dp).aspectRatio(0.7f).alpha(if (dim) 0.4f else 1f),
                )
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        entry.title,
                        style = MaterialTheme.typography.titleSmall,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.alpha(if (dim) 0.4f else 1f),
                    )
                    Text(
                        "${entry.chapters.size} $unit · ${formatBytes(entry.sizeBytes)}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (badgeLocal || (unread != null && unread > 0)) {
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                            if (unread != null && unread > 0) DownloadLabel("$unread unread")
                            if (badgeLocal) DownloadLabel("Local")
                        }
                    }
                }
            }
            DownloadsDeleteMenu(entry.title, "Delete downloads", onDelete, enabled = deleteEnabled)
        }
    }
}

@Composable
internal fun DownloadsDeleteMenu(title: String, actionLabel: String, onDelete: () -> Unit, enabled: Boolean = true) {
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(enabled) { if (!enabled) expanded = false }
    Box {
        IconButton(onClick = { expanded = true }, enabled = enabled) {
            Icon(Icons.Default.MoreVert, contentDescription = "Actions for $title")
        }
        DropdownMenu(expanded = expanded && enabled, onDismissRequest = { expanded = false }) {
            DropdownMenuItem(
                text = { Text(actionLabel, color = MaterialTheme.colorScheme.error) },
                onClick = {
                    expanded = false
                    if (enabled) onDelete()
                },
            )
        }
    }
}

@Composable
private fun DownloadLabel(text: String) {
    Surface(
        shape = MaterialTheme.shapes.small,
        color = MaterialTheme.colorScheme.secondaryContainer,
        contentColor = MaterialTheme.colorScheme.onSecondaryContainer,
    ) {
        Text(text, modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp), style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun DownloadsDeleteDialog(
    entry: DownloadedSeries?,
    onDismiss: () -> Unit,
    onConfirm: (DownloadedSeries) -> Unit,
) {
    if (entry == null) return

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Delete downloads?") },
        text = {
            Text(
                "${entry.chapters.size} downloaded " +
                    (if (entry.chapters.size == 1) "chapter" else "chapters") +
                    " of \"${entry.title}\" will be removed from this device. " +
                    "Reading progress is kept.",
            )
        },
        confirmButton = {
            TextButton(onClick = { onConfirm(entry) }) { Text("Delete") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        },
    )
}

internal fun downloadsViewIsActive(
    query: String,
    sortMode: DownloadsSortMode,
    descending: Boolean,
    mediaFilter: DownloadsMediaFilter,
): Boolean =
    query.isNotBlank() ||
        sortMode != DownloadsSortMode.SIZE ||
        !descending ||
        mediaFilter != DownloadsMediaFilter.ALL
