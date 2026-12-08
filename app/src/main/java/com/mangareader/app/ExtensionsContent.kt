package com.mangareader.app

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp

@Composable
internal fun ExtensionsContent(
    modifier: Modifier,
    reposEmpty: Boolean,
    loading: Boolean,
    loadedOnce: Boolean,
    error: String?,
    filter: String,
    onFilterChange: (String) -> Unit,
    installedOnly: Boolean,
    onToggleInstalledOnly: () -> Unit,
    mediaFilter: String,
    onMediaFilterChange: (String) -> Unit,
    onClearView: () -> Unit,
    shownExtensions: List<Extension>,
    availableCount: Int,
    scroll: ScrollMemory,
    diagnosticsRunning: Boolean,
    onDiagnose: () -> Unit,
    onInstall: (Extension) -> Unit,
    blockedCount: Int,
    onReviewBlocked: () -> Unit,
    onUninstall: (String) -> Unit,
    bulkProgress: ExtensionBatchProgress?,
    onUpdateAll: (List<Extension>) -> Unit,
    onCancelBulk: () -> Unit,
    onDismissBulk: () -> Unit,
) {
    Column(modifier = modifier) {
        if (loading) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
        }
        ErrorBanner(error)

        if (blockedCount > 0) {
            Surface(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 4.dp),
                shape = MaterialTheme.shapes.medium,
                color = MaterialTheme.colorScheme.errorContainer,
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(
                        if (blockedCount == 1) "1 installed extension is blocked: its signing key is not trusted."
                        else "$blockedCount installed extensions are blocked: their signing keys are not trusted.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        modifier = Modifier.weight(1f),
                    )
                    TextButton(onClick = onReviewBlocked) { Text("Review") }
                }
            }
        }

        TextButton(
            onClick = onDiagnose,
            enabled = !diagnosticsRunning,
            modifier = Modifier.padding(horizontal = 8.dp),
        ) {
            Text(
                if (diagnosticsRunning) "Checking extensions…"
                else "Why isn't my extension showing?"
            )
        }

        if (reposEmpty) {
            Box(
                modifier = Modifier.fillMaxSize(),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    "No repositories configured.\nAdd one in More → Browse → Extension repositories.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    modifier = Modifier.padding(horizontal = 32.dp),
                )
            }
            return@Column
        }

        OutlinedTextField(
            value = filter,
            onValueChange = onFilterChange,
            label = { Text("Search extensions") },
            singleLine = true,
            leadingIcon = {
                Icon(Icons.Default.Search, contentDescription = null)
            },
            trailingIcon = {
                if (filter.isNotBlank()) {
                    TextButton(onClick = { onFilterChange("") }) {
                        Text("Clear")
                    }
                }
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 4.dp),
        )

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .horizontalScroll(rememberScrollState())
                .padding(horizontal = 16.dp, vertical = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            FilterChip(
                selected = installedOnly,
                onClick = onToggleInstalledOnly,
                label = { Text("Installed only") },
            )
            listOf("All", "Manga", "Anime").forEach { label ->
                FilterChip(
                    selected = mediaFilter == label,
                    onClick = { onMediaFilterChange(label) },
                    label = { Text(label) },
                )
            }
            if (extensionsViewIsActive(filter, installedOnly, mediaFilter)) {
                TextButton(onClick = onClearView) {
                    Text("Clear view")
                }
            }
            Text(
                "${shownExtensions.size} of $availableCount",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }

        if (bulkProgress != null) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val state = bulkProgress
                Text(
                    if (state.finished) {
                        "Bulk update complete: ${state.updated} updated, ${state.failures.size} failed, ${state.skipped} skipped"
                    } else {
                        "Updating extensions: ${state.attempted} / ${state.total} checked"
                    },
                    style = MaterialTheme.typography.titleSmall,
                )
                if (state.total > 0) {
                    LinearProgressIndicator(
                        progress = { state.attempted.toFloat() / state.total },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (state.currentName != null) {
                    Text(
                        "${state.currentName}: ${if (state.phase == ExtensionBatchPhase.DOWNLOADING) "Downloading" else "Waiting for Android installer"}",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (state.failures.isNotEmpty()) {
                    Text(
                        state.failures.joinToString("\n") { "${it.name}: ${it.reason}" },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
                if (state.finished) {
                    TextButton(onClick = onDismissBulk) { Text("Dismiss summary") }
                } else {
                    TextButton(
                        onClick = onCancelBulk,
                        enabled = !state.cancelRequested,
                    ) { Text(if (state.cancelRequested) "Stopping after current…" else "Cancel remaining") }
                }
            }
        }

        if (shownExtensions.isEmpty() && !loading) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(32.dp),
                contentAlignment = Alignment.Center,
            ) {
                Text(
                    if (availableCount == 0) "Nothing in the index yet."
                    else "No extension matches that.",
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }

        // ExtensionManager already resolves duplicate package IDs before filtering.
        val uniqueExtensions = shownExtensions

        val (updatable, installed, available) = remember(uniqueExtensions) {
            Triple(
                uniqueExtensions
                    .filter { it.hasUpdate }
                    .sortedBy { it.name.lowercase() },
                uniqueExtensions
                    .filter { it.isInstalled && !it.hasUpdate }
                    .sortedBy { it.name.lowercase() },
                uniqueExtensions
                    .filterNot { it.isInstalled }
                    .sortedBy { it.name.lowercase() },
            )
        }

        if (!loadedOnce) {
            Spacer(modifier = Modifier.fillMaxSize())
            return@Column
        }

        val extensionsOrdering = remember(uniqueExtensions) {
            uniqueExtensions.map { Triple(it.pkgName, it.isInstalled, it.hasUpdate) }
        }
        scroll.sync(extensionsOrdering)
        val listState = rememberRestoredListState(
            scroll,
            "extensions",
            extensionsOrdering,
        )
        Box(modifier = Modifier.fillMaxSize()) {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
            ) {
                if (updatable.isNotEmpty()) {
                    item(
                        key = "extensions:update-header",
                        contentType = "header",
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 12.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Text(
                                "Update available (${updatable.size})",
                                style = MaterialTheme.typography.titleSmall,
                            )
                            Button(
                                onClick = { onUpdateAll(updatable) },
                                enabled = bulkProgress?.finished != false,
                            ) {
                                Text("Update all")
                            }
                        }
                    }
                    items(
                        updatable,
                        key = { "extensions:update:${it.pkgName}" },
                        contentType = { "extension" },
                    ) { ext ->
                        ExtensionRow(
                            ext = ext,
                            enabled = bulkProgress?.finished != false,
                            onInstall = { onInstall(ext) },
                            onUninstall = { onUninstall(ext.pkgName) },
                        )
                    }
                }

                if (installed.isNotEmpty()) {
                    item(
                        key = "extensions:installed-header",
                        contentType = "header",
                    ) { SectionHeader("Installed") }
                    items(
                        installed,
                        key = { "extensions:installed:${it.pkgName}" },
                        contentType = { "extension" },
                    ) { ext ->
                        ExtensionRow(
                            ext = ext,
                            enabled = bulkProgress?.finished != false,
                            onInstall = {},
                            onUninstall = { onUninstall(ext.pkgName) },
                        )
                    }
                }

                if (available.isNotEmpty()) {
                    item(
                        key = "extensions:available-header",
                        contentType = "header",
                    ) { SectionHeader("Available") }
                    items(
                        available,
                        key = { "extensions:available:${it.pkgName}" },
                        contentType = { "extension" },
                    ) { ext ->
                        ExtensionRow(
                            ext = ext,
                            enabled = bulkProgress?.finished != false,
                            onInstall = { onInstall(ext) },
                        )
                    }
                }
            }

            ListScrollHandle(
                state = listState,
                modifier = Modifier.align(Alignment.CenterEnd),
            )
        }
    }
}

@Composable
internal fun ExtensionDiagnosticsDialog(
    report: String?,
    onDismiss: () -> Unit,
) {
    if (report == null) return

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Extension diagnostics") },
        text = {
            SelectionContainer {
                Text(
                    report,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .heightIn(max = 420.dp)
                        .verticalScroll(rememberScrollState()),
                )
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text("Close")
            }
        },
    )
}

internal fun extensionsViewIsActive(
    filter: String,
    installedOnly: Boolean,
    mediaFilter: String,
): Boolean =
    filter.isNotBlank() ||
        installedOnly ||
        normalizeExtensionsMediaFilter(mediaFilter) != "All"
