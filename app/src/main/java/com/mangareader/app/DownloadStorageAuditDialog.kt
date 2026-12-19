package com.mangareader.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp

@Composable
internal fun DownloadStorageAuditDialog(
    audit: DownloadStorageAudit,
    onDismiss: () -> Unit,
    onRecover: () -> Unit,
    onDryRunRecovery: () -> Unit,
    onReviewedRecovery: () -> Unit,
    dryRunBusy: Boolean = false,
    rehearsalReportSha: String? = null,
) {
    val clipboard = LocalClipboardManager.current
    var copied by remember(audit) { mutableStateOf(false) }
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Download storage audit") },
        text = {
            LazyColumn(
                modifier = Modifier.fillMaxWidth().heightIn(max = 420.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                item {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        TextButton(
                            onClick = {
                                clipboard.setText(AnnotatedString(audit.toPlainText()))
                                copied = true
                            },
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(if (copied) "Full report copied" else "Copy full report")
                        }
                        Text("${formatBytes(audit.totalBytes)} · ${audit.totalFiles} observed files")
                        DownloadAuditKind.values().forEach { kind ->
                            Text("${kind.label}: ${formatBytes(audit.bytes(kind))} · ${audit.count(kind)} folders")
                        }
                        if (audit.indexReadable && audit.bindingsAvailable) {
                            Text("${audit.unmatchedRecords} index records not verified in this inventory")
                        } else if (!audit.indexReadable) {
                            Text("The identity index could not be read. Folder classifications do not establish index ownership; the index has not been replaced.")
                        } else {
                            Text("Folder mapping is not ready. Physical totals are available, but index ownership is not established. Run the audit again after indexing to compare bindings.")
                        }
                        Text(
                            "Only known download roots are included. Files may change during the scan. " +
                                "No files are deleted, moved or downloaded by this audit.",
                            style = MaterialTheme.typography.bodySmall,
                        )
                        if (audit.selectedUnavailable) {
                            Text("Selected storage is not currently writable; results may be partial.")
                        }
                    }
                }
                items(audit.roots) { root ->
                    Text(
                        when {
                            !root.accessible -> "Not present or inaccessible: ${root.path}"
                            root.alreadyIncluded -> "Already counted: ${root.path}"
                            else -> "${formatBytes(root.bytes)} · ${root.files} files: ${root.path}"
                        },
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                items(audit.folders) { folder ->
                    Column(modifier = Modifier.padding(vertical = 4.dp)) {
                        Text(
                            "${folder.kind.label} · ${formatBytes(folder.bytes)}",
                            style = MaterialTheme.typography.titleSmall,
                        )
                        SelectionContainer { Text(folder.path, style = MaterialTheme.typography.bodySmall) }
                        Text("${folder.files} files · ${folder.detail}", style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
        },
        confirmButton = {
            Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                TextButton(enabled = !dryRunBusy, onClick = onDryRunRecovery) {
                    Text(if (dryRunBusy) "Generating report…" else "Generate recovery dry-run TXT")
                }
                if (BuildConfig.REHEARSAL && rehearsalReportSha != null) {
                    TextButton(onClick = { clipboard.setText(AnnotatedString(rehearsalReportSha)) }) {
                        Text("Copy saved rehearsal TXT SHA-256")
                    }
                }
                TextButton(enabled = audit.indexReadable && !dryRunBusy, onClick = onReviewedRecovery) {
                    Text("Import reviewed recovery report")
                }
                if (!BuildConfig.REHEARSAL) {
                    TextButton(enabled = audit.indexReadable, onClick = onRecover) { Text("Rescan identities") }
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Close") }
        },
    )
}
