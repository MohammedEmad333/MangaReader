package com.mangareader.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PlainTooltip
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TextField
import androidx.compose.material3.TextFieldDefaults
import androidx.compose.material3.TooltipBox
import androidx.compose.material3.TooltipDefaults
import androidx.compose.material3.rememberTooltipState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun DownloadsHeader(
    queued: Int,
    failedCount: Int,
    onOpenQueue: () -> Unit,
    onCheckOffline: () -> Unit,
    checkingOffline: Boolean,
    onAuditStorage: () -> Unit,
    auditingStorage: Boolean,
    repairEnabled: Boolean = true,
) {
    val busy = auditingStorage || checkingOffline
    val queueLabel = buildString {
        append("Download queue")
        if (queued > 0) append(", $queued queued")
        if (failedCount > 0) append(", $failedCount failed")
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text("Downloads", style = MaterialTheme.typography.headlineSmall, modifier = Modifier.weight(1f))
        DownloadsTooltip("Check offline chapters") {
            IconButton(onClick = onCheckOffline, enabled = repairEnabled && !busy) {
                Icon(painterResource(R.drawable.ic_downloads_check), "Check offline chapters",
                    tint = if (repairEnabled && !busy) MaterialTheme.colorScheme.primary else LocalContentColor.current)
            }
        }
        DownloadsTooltip("Storage audit") {
            IconButton(onClick = onAuditStorage, enabled = !busy) {
                Icon(painterResource(R.drawable.ic_downloads_audit), "Storage audit",
                    tint = if (!busy) MaterialTheme.colorScheme.primary else LocalContentColor.current)
            }
        }
        DownloadsTooltip(queueLabel) {
            FilledTonalIconButton(onClick = onOpenQueue) {
                val count = if (failedCount > 0) failedCount else queued
                BadgedBox(badge = {
                    if (count > 0) {
                        Badge(
                            containerColor = if (failedCount > 0) MaterialTheme.colorScheme.error
                                else MaterialTheme.colorScheme.primary,
                            contentColor = if (failedCount > 0) MaterialTheme.colorScheme.onError
                                else MaterialTheme.colorScheme.onPrimary,
                        ) {
                            Text(if (count > 99) "99+" else count.toString(), modifier = Modifier.clearAndSetSemantics { })
                        }
                    }
                }) {
                    Icon(painterResource(R.drawable.ic_downloads_queue), queueLabel,
                        tint = MaterialTheme.colorScheme.primary)
                }
            }
        }
    }
}

internal fun downloadsSummaryLabel(summary: DownloadsSummary, previousSnapshot: Boolean): String {
    if (summary.seriesCount == 0) return "Your offline manga and anime"
    val label = if (previousSnapshot) "previously verified" else "verified"
    return "${summary.seriesCount} series · ${summary.downloadCount} $label · ${formatBytes(summary.sizeBytes)}"
}

internal fun downloadsStatusMessage(load: DownloadsLoadState): String? {
    if (load.storageUnavailable) {
        return if (load.unverifiedRecords > 0) {
            "Storage access is limited; ${unverifiedDownloadsLabel(load.unverifiedRecords)}."
        } else {
            "The selected folder needs storage access."
        }
    }
    if (load.unverifiedRecords > 0) {
        val records = unverifiedDownloadsLabel(load.unverifiedRecords)
        return if (load.error != null) "Storage check interrupted; $records." else "$records."
    }
    return load.error
}

private fun unverifiedDownloadsLabel(count: Int): String =
    if (count == 1) "1 saved chapter record needs verification"
    else "$count saved chapter records need verification"

@Composable
internal fun DownloadsStatusBanner(message: String?, retryEnabled: Boolean, onRetry: () -> Unit) {
    if (message == null) return
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.large,
    ) {
        Row(
            modifier = Modifier.padding(start = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(painterResource(R.drawable.ic_downloads_warn), null, modifier = Modifier.size(18.dp),
                tint = MaterialTheme.colorScheme.primary)
            Text(message, modifier = Modifier.weight(1f).padding(vertical = 6.dp), style = MaterialTheme.typography.bodySmall)
            DownloadsTooltip("Retry verification") {
                IconButton(onClick = onRetry, enabled = retryEnabled) {
                    Icon(painterResource(R.drawable.ic_downloads_retry), "Retry verification", modifier = Modifier.size(20.dp),
                        tint = if (retryEnabled) MaterialTheme.colorScheme.primary else LocalContentColor.current)
                }
            }
        }
    }
}

@Composable
internal fun DownloadsProgress(
    checkingIndex: Boolean,
    indexProgress: DownloadScanProgress?,
    scanSlow: Boolean,
    checkingOffline: Boolean,
    auditingStorage: Boolean,
) {
    if (!checkingIndex && !checkingOffline && !auditingStorage) return
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp),
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        shape = MaterialTheme.shapes.large,
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            if (checkingIndex) {
                Text(indexProgress?.label ?: "Preparing local download check…", style = MaterialTheme.typography.bodySmall)
                val total = indexProgress?.total
                if (indexProgress != null && total != null && total > 0) {
                    LinearProgressIndicator(
                        progress = { (indexProgress.checked.toFloat() / total).coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (scanSlow) Text("Indexing continues when you switch apps.", style = MaterialTheme.typography.bodySmall)
            }
            if (auditingStorage || checkingOffline) {
                Text(if (auditingStorage) "Auditing storage…" else "Checking offline chapters…",
                    style = MaterialTheme.typography.bodySmall)
            }
            if (!checkingIndex || (indexProgress?.total ?: 0) <= 0) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            }
        }
    }
}

@Composable
internal fun DownloadsTools(
    summary: String,
    showControls: Boolean,
    searchOpen: Boolean,
    onSearchToggle: () -> Unit,
    onSearchFocusChanged: (Boolean) -> Unit,
    query: String,
    onQueryChange: (String) -> Unit,
    sortMode: DownloadsSortMode,
    onSortModeChange: (DownloadsSortMode) -> Unit,
    descending: Boolean,
    onDescendingChange: (Boolean) -> Unit,
    mediaFilter: DownloadsMediaFilter,
    onMediaFilterChange: (DownloadsMediaFilter) -> Unit,
    onClear: () -> Unit,
) {
    Row(
        modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp).padding(start = 16.dp, end = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showControls && searchOpen) {
            TextField(
                value = query,
                onValueChange = onQueryChange,
                placeholder = { Text("Search downloads", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                singleLine = true,
                leadingIcon = { Icon(Icons.Default.Search, contentDescription = null) },
                shape = MaterialTheme.shapes.large,
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                    focusedIndicatorColor = Color.Transparent,
                    unfocusedIndicatorColor = Color.Transparent,
                ),
                modifier = Modifier.weight(1f)
                    .onFocusChanged { onSearchFocusChanged(it.isFocused) }
                    .semantics { contentDescription = "Search downloads" },
            )
        } else {
            Text(summary, style = MaterialTheme.typography.labelLarge,
                modifier = Modifier.weight(1f).padding(end = 4.dp))
        }
        if (!showControls) return@Row
        val searchLabel = if (searchOpen) "Close search" else "Search downloads"
        DownloadsTooltip(searchLabel) {
            IconButton(onClick = onSearchToggle) {
                Icon(if (searchOpen) Icons.Default.Close else Icons.Default.Search, searchLabel)
            }
        }
        DownloadsViewMenu(
            label = "Type: ${mediaFilter.label}", iconRes = R.drawable.ic_downloads_filter,
            active = mediaFilter != DownloadsMediaFilter.ALL,
        ) { close ->
            DownloadsMediaFilter.entries.forEach { option ->
                DownloadsMenuOption(option.label, mediaFilter == option) { onMediaFilterChange(option); close() }
            }
        }
        val direction = if (descending) "↓" else "↑"
        DownloadsViewMenu(
            label = "Sort: ${sortMode.label} $direction", iconRes = R.drawable.ic_downloads_sort,
            active = sortMode != DownloadsSortMode.SIZE || !descending,
        ) { close ->
            DownloadsSortMode.entries.forEach { option ->
                DownloadsMenuOption(option.label, sortMode == option) { onSortModeChange(option); close() }
            }
            HorizontalDivider()
            DownloadsMenuOption("Ascending ↑", !descending) { onDescendingChange(false); close() }
            DownloadsMenuOption("Descending ↓", descending) { onDescendingChange(true); close() }
            if (downloadsViewIsActive(query, sortMode, descending, mediaFilter)) {
                HorizontalDivider()
                DropdownMenuItem(text = { Text("Reset view") }, onClick = { onClear(); close() })
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DownloadsTooltip(label: String, content: @Composable () -> Unit) {
    TooltipBox(
        positionProvider = TooltipDefaults.rememberPlainTooltipPositionProvider(),
        tooltip = { PlainTooltip { Text(label) } },
        state = rememberTooltipState(),
        content = content,
    )
}

@Composable
private fun DownloadsViewMenu(
    label: String,
    iconRes: Int,
    active: Boolean,
    content: @Composable (close: () -> Unit) -> Unit,
) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        DownloadsTooltip(label) {
            IconButton(onClick = { expanded = true }) {
                Icon(painterResource(iconRes), label,
                    tint = if (active) MaterialTheme.colorScheme.primary else LocalContentColor.current)
            }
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
