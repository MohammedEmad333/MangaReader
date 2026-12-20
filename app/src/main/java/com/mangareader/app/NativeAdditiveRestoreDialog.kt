package com.mangareader.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp

@Composable
internal fun NativeAdditiveRestoreDialog(
    report: BackupVerificationReport,
    plan: NativeAdditiveRestorePlan?,
    onAdd: (NativeRestoreSelection) -> Unit,
    onReplace: () -> Unit,
    onDismiss: () -> Unit,
) {
    var selection by remember(report.fingerprint) { mutableStateOf(NativeRestoreSelection()) }
    var showDetails by remember(report.fingerprint) { mutableStateOf(false) }
    val selected = plan?.selected(selection).orEmpty()
    val canAdd = selected.any { it.writes.isNotEmpty() }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Add missing library data") },
        text = {
            LazyColumn(
                modifier = Modifier.heightIn(max = 490.dp).testTag("native-additive-restore-content"),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item { Text("Backup verified. ${report.protection.label()}.") }
                if (report.protection == BackupProtection.NONE) item {
                    Text("This backup isn't encrypted. Restore it only if you trust where it came from.", color = MaterialTheme.colorScheme.error)
                }
                item { Text("Keep your current library and recover only missing data. Reading positions, downloads and settings stay as they are.") }
                if (plan == null) item {
                    Text("Yomu couldn't preview add-only recovery for this backup. Nothing will be added.", color = MaterialTheme.colorScheme.error)
                } else {
                    item {
                        val categories = plan.library.categoriesAdded
                        val assignments = plan.library.membershipsAdded
                        val categoryLabel = if (categories == 1) "category" else "categories"
                        val assignmentLabel = if (assignments == 1) "assignment" else "assignments"
                        RestoreDataChoice("Library & categories", selection.library, plan.library,
                            onToggle = { selection = selection.copy(library = it) },
                            extra = "$categories new $categoryLabel · $assignments $assignmentLabel to add",
                            countPrefix = "Titles: ")
                    }
                    item {
                        RestoreDataChoice("Read marks", selection.readMarks, plan.readMarks,
                            onToggle = { selection = selection.copy(readMarks = it) }, extra = "Chapters marked unread here stay unread.")
                    }
                    item {
                        RestoreDataChoice("Bookmarks", selection.bookmarks, plan.bookmarks,
                            onToggle = { selection = selection.copy(bookmarks = it) },
                            extra = "Optional. A bookmark removed here may return if it was in the backup.",
                            uncheckedCountLabel = "available if selected")
                    }
                    if (selected.any { it.details.isNotEmpty() }) item {
                        TextButton(onClick = { showDetails = !showDetails }) {
                            Text(if (showDetails) "Hide recovery details" else "Show recovery details")
                        }
                    }
                    if (showDetails) {
                        selected.flatMap(NativeRestoreLane::details).forEach { reason -> item { Text(reason) } }
                    }
                    if (!canAdd) item { Text("No missing data selected to add.") }
                }
            }
        },
        confirmButton = { Button(enabled = canAdd, onClick = { onAdd(selection) }) { Text("Add selected data") } },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
            TextButton(onClick = onReplace) { Text("Replace from backup…") }
        },
    )
}

@Composable
private fun RestoreDataChoice(
    title: String,
    selected: Boolean,
    lane: NativeRestoreLane,
    onToggle: (Boolean) -> Unit,
    extra: String,
    countPrefix: String = "",
    uncheckedCountLabel: String = "to add",
) {
    val tally = lane.primary
    Row(
        modifier = Modifier.fillMaxWidth()
            .toggleable(selected && lane.blockedReason == null, enabled = lane.blockedReason == null,
                role = Role.Checkbox, onValueChange = onToggle)
            .padding(vertical = 3.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.Top,
    ) {
        Checkbox(checked = selected && lane.blockedReason == null, enabled = lane.blockedReason == null, onCheckedChange = null)
        Column {
            Text(title, style = MaterialTheme.typography.labelLarge)
            val blocked = lane.blockedReason
            if (blocked != null) Text(blocked, color = MaterialTheme.colorScheme.error)
            else {
                val countLabel = if (selected) "to add" else uncheckedCountLabel
                Text("$countPrefix${tally.added} $countLabel · ${tally.present} already here · ${tally.skipped} skipped")
                Text(extra)
            }
        }
    }
}
