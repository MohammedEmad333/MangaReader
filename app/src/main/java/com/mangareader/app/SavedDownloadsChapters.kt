package com.mangareader.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.ListItemDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

internal fun savedChapterProgressLabel(read: Boolean, savedPage: Int, pageCount: Int?): String = when {
    read -> "Read"
    savedPage <= 0 -> "Unread"
    pageCount != null && pageCount > 0 -> "In progress · page ${savedPage.coerceAtMost(pageCount - 1) + 1} of $pageCount"
    else -> "In progress · page ${savedPage.toLong() + 1}"
}

internal fun savedChapterInfoLabel(metadata: DownloadedChapter?): String? = listOfNotNull(
    metadata?.pageCount?.let { if (it == 1) "1 page" else "$it pages" },
    metadata?.sizeBytes?.let(::formatBytes),
).takeIf { it.isNotEmpty() }?.joinToString(" · ")

/** Browses published metadata without invoking an extension or checking untapped chapters. */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalFoundationApi::class)
@Composable
internal fun SavedDownloadsChapters(
    title: String,
    chapters: List<Chapter>,
    loading: Boolean,
    error: String?,
    source: SavedDownloadsSource,
    readTick: Int,
    onOpen: (Int) -> Unit,
    onBack: () -> Unit,
    onDelete: suspend (Set<String>) -> SavedChapterDeleteResult,
) {
    val scope = rememberCoroutineScope()
    val snapshot by DownloadDisplayCache.snapshots.collectAsState()
    val metadataById = remember(source, snapshot) { source.displayMetadata(snapshot) }
    var selected by remember(source) { mutableStateOf(emptySet<String>()) }
    var confirmIds by remember(source) { mutableStateOf<Set<String>?>(null) }
    var deleting by remember(source) { mutableStateOf(false) }
    var deleteError by remember(source) { mutableStateOf<String?>(null) }
    val selecting = selected.isNotEmpty()
    val busy = loading || deleting
    fun goBack() {
        if (deleting) return
        if (selecting) selected = emptySet() else onBack()
    }
    fun toggle(id: String) {
        selected = if (id in selected) selected - id else selected + id
        deleteError = null
    }
    BackHandler { goBack() }
    Surface(modifier = Modifier.fillMaxSize()) {
        Column {
            TopAppBar(
                title = { Text(if (selecting) "${selected.size} selected" else "Saved chapters") },
                navigationIcon = { BackButton(::goBack) },
                actions = {
                    if (selecting) FilledTonalIconButton(
                        enabled = !busy,
                        onClick = { confirmIds = selected.toSet() },
                    ) { Icon(Icons.Default.Delete, contentDescription = "Delete selected downloads") }
                },
            )
            if (busy) {
                LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                Text(
                    if (deleting) "Checking and deleting downloads…" else "Checking saved chapter…",
                    modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
            ErrorBanner(error = deleteError ?: error)
            LazyColumn {
                item(key = "saved-series-heading") {
                    Column(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 12.dp)) {
                        Text(title, style = MaterialTheme.typography.headlineSmall)
                        Text(
                            if (chapters.isEmpty()) "No saved chapters"
                            else if (selecting) "Tap chapters to change the selection."
                            else "Long-press a chapter to select downloads to delete.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp),
                        )
                    }
                }
                itemsIndexed(chapters, key = { _, chapter -> "saved-chapter:${chapter.id}" }) { index, chapter ->
                    val metadata = metadataById[chapter.id]
                    val progress = remember(source, chapter.id, readTick, metadata?.pageCount) {
                        source.progressLabel(chapter, metadata?.pageCount)
                    }
                    val isSelected = chapter.id in selected
                    ListItem(
                        headlineContent = { Text(chapter.name) },
                        supportingContent = {
                            Column {
                                savedChapterInfoLabel(metadata)?.let { Text(it) }
                                Text(progress)
                            }
                        },
                        trailingContent = if (selecting) {
                            { Checkbox(checked = isSelected, onCheckedChange = null) }
                        } else null,
                        colors = ListItemDefaults.colors(
                            containerColor = if (isSelected) MaterialTheme.colorScheme.secondaryContainer
                            else MaterialTheme.colorScheme.surface,
                        ),
                        modifier = Modifier.semantics { if (selecting) this.selected = isSelected }.combinedClickable(
                            enabled = !busy,
                            role = if (selecting) Role.Checkbox else Role.Button,
                            onLongClickLabel = if (selecting) null else "Select chapter",
                            onLongClick = { toggle(chapter.id) },
                            onClick = { if (selecting) toggle(chapter.id) else onOpen(index) },
                        ),
                    )
                }
            }
        }
    }
    confirmIds?.let { ids ->
        val single = chapters.singleOrNull { it.id in ids }
        AlertDialog(
            onDismissRequest = { confirmIds = null },
            title = { Text(if (ids.size == 1) "Delete this download?" else "Delete ${ids.size} downloads?") },
            text = {
                Text(
                    (single?.name?.let { "Delete the saved copy of \"$it\"? " }
                        ?: "Delete the selected saved chapters from \"$title\"? ") +
                        "Yomu checks each selected download before removing it. Read marks and saved places stay.",
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    confirmIds = null
                    deleteError = null
                    deleting = true
                    scope.launch {
                        try {
                            val result = onDelete(ids)
                            selected = selected - result.removedIds
                            deleteError = result.error
                        } finally {
                            deleting = false
                        }
                    }
                }) { Text("Delete") }
            },
            dismissButton = { TextButton(onClick = { confirmIds = null }) { Text("Cancel") } },
        )
    }
}
