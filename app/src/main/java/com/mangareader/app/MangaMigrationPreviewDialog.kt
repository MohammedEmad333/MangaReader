package com.mangareader.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

@Composable
internal fun MangaMigrationPreviewDialog(
    load: suspend () -> MangaMigrationPreview,
    apply: suspend (MangaMigrationPlan, MangaMigrationMode) -> MangaMigrationResult,
    onApplied: (MangaMigrationMode) -> Unit,
    onDismiss: () -> Unit,
) {
    var preview by remember { mutableStateOf<MangaMigrationPreview?>(null) }
    var reload by remember { mutableIntStateOf(0) }
    var moving by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var saveFailed by remember { mutableStateOf(false) }
    var showDetails by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    LaunchedEffect(reload) { preview = load() }

    val ready = preview as? MangaMigrationPreview.Ready
    val plan = ready?.plan
    fun save(mode: MangaMigrationMode) {
        val reviewed = plan ?: return
        if (saving || (mode == MangaMigrationMode.Move && !reviewed.canMove)) return
        moving = false
        saving = true
        saveFailed = false
        scope.launch {
            when (val result = apply(reviewed, mode)) {
                MangaMigrationResult.Applied -> onApplied(mode)
                MangaMigrationResult.WriteFailed -> saveFailed = true
                is MangaMigrationResult.ReviewAgain -> preview = result.preview
            }
            saving = false
        }
    }

    if (moving && plan != null) {
        AlertDialog(
            onDismissRequest = { moving = false },
            title = { Text("Move original out of your library?") },
            text = { Text("“${plan.origin.title}” will be removed from your library after the destination is saved. Its downloads and exact reading positions will stay where they are.") },
            confirmButton = { Button(onClick = { save(MangaMigrationMode.Move) }) { Text("Confirm move") } },
            dismissButton = { TextButton(onClick = { moving = false }) { Text("Back to preview") } },
        )
        return
    }
    AlertDialog(
        onDismissRequest = { if (!saving) onDismiss() },
        title = { Text("Migration preview") },
        text = {
            when (val state = preview) {
                null -> Text("Loading chapter lists…")
                is MangaMigrationPreview.Blocked -> Text(state.reason)
                is MangaMigrationPreview.Ready -> MigrationPreviewContent(
                    plan = state.plan,
                    updated = state.updated,
                    saving = saving,
                    saveFailed = saveFailed,
                    showDetails = showDetails,
                    toggleDetails = { showDetails = !showDetails },
                )
            }
        },
        confirmButton = {
            when (val state = preview) {
                is MangaMigrationPreview.Ready -> Button(
                    enabled = !saving,
                    onClick = { save(MangaMigrationMode.Copy) },
                ) { Text("Copy") }
                is MangaMigrationPreview.Blocked -> if (state.retry) {
                    Button(onClick = { preview = null; reload++ }) { Text("Retry") }
                }
                null -> Unit
            }
        },
        dismissButton = {
            TextButton(enabled = !saving, onClick = onDismiss) { Text("Cancel") }
            if (plan != null) {
                TextButton(enabled = plan.canMove && !saving, onClick = { moving = true }) { Text("Move…") }
            }
        },
    )
}

@Composable
private fun MigrationPreviewContent(
    plan: MangaMigrationPlan,
    updated: Boolean,
    saving: Boolean,
    saveFailed: Boolean,
    showDetails: Boolean,
    toggleDetails: () -> Unit,
) {
    val read = plan.marks.counts { it.read }
    val bookmarks = plan.marks.counts { it.bookmark }
    LazyColumn(
        modifier = Modifier.heightIn(max = 460.dp).testTag("migration-preview-content"),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (saving) item { Text("Checking again and saving…", color = MaterialTheme.colorScheme.primary) }
        if (saveFailed) item { Text("Couldn't save this change. Try again after checking the preview.", color = MaterialTheme.colorScheme.error) }
        if (updated) item { Text("Things changed since the last preview. Review again before continuing.", color = MaterialTheme.colorScheme.primary) }
        item { MigrationPreviewLabel("Original", "${plan.origin.title} · ${plan.originSourceName}") }
        item {
            MigrationPreviewLabel("Destination", "${plan.destination.title} · ${plan.destinationSourceName}")
            if (plan.destinationAlreadySaved) Text("Already in your library")
        }
        item {
            MigrationPreviewLabel("Destination categories", plan.resultingCategoryNames.joinToString().ifEmpty { "Default" })
        }
        item { MigrationPreviewLabel("Read marks", read.description()) }
        item { MigrationPreviewLabel("Bookmarks", bookmarks.description()) }
        if (!plan.originIsLive) item {
            Text("Original chapters are from a saved list. Only verified marks in that list can copy. Move is unavailable.")
        } else if (!plan.canMove) item {
            Text("Move is unavailable because some marked chapters could not be matched.")
        }
        item { Text("Copy keeps the original title. Downloads and exact reading positions stay where they are.") }
        if (plan.marks.isNotEmpty()) item {
            TextButton(onClick = toggleDetails) { Text(if (showDetails) "Hide chapter details" else "Show chapter details") }
        }
        if (showDetails) items(plan.marks.sortedBy { it.problem == null }, key = { it.origin.id }) { mark ->
            val number = migrationChapterNumber(mark.origin)?.let { " (#${it.toString().removeSuffix(".0")})" }.orEmpty()
            val description = listOfNotNull(
                mark.problem?.label,
                mark.destination?.let { "Destination: ${it.name}" },
                mark.read?.let { "Read mark: ${it.label()}" },
                mark.bookmark?.let { "Bookmark: ${it.label()}" },
            ).joinToString("\n")
            MigrationPreviewLabel(mark.origin.name + number, description)
        }
    }
}

@Composable
private fun MigrationPreviewLabel(label: String, value: String) {
    Column {
        Text(label, style = MaterialTheme.typography.labelLarge)
        Text(value, style = MaterialTheme.typography.bodyMedium)
    }
}

private fun MigrationMarkCounts.description(): String =
    "$toCopy to copy · $alreadyPresent already there · $unmatched unmatched"

private fun MigrationMarkState.label(): String = when (this) {
    MigrationMarkState.Copy -> "Will copy"
    MigrationMarkState.AlreadyPresent -> "Already there"
    MigrationMarkState.Unmatched -> "Unmatched"
}
