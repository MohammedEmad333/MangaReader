package com.mangareader.app

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/**
 * Lists installed extensions that were not loaded because their signing key
 * is not trusted, and lets the user trust or uninstall each one. Trusting is
 * per package and per key: a later key change blocks it again.
 */
@Composable
internal fun BlockedExtensionsDialog(
    blocked: List<ExtensionLoader.LoadResult>,
    onTrust: (ExtensionLoader.LoadResult) -> Unit,
    onUninstall: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Blocked extensions") },
        text = {
            Column(
                modifier = Modifier
                    .heightIn(max = 440.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "Extensions run inside Yomu with access to its data and your source logins. " +
                        "These were installed outside Yomu or changed signing key, so they were not " +
                        "loaded. Trust one only if you know where it came from.",
                    style = MaterialTheme.typography.bodySmall,
                )
                if (blocked.isEmpty()) Text("Nothing is blocked.")
                blocked.forEach { result ->
                    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                        Text(result.label, style = MaterialTheme.typography.titleSmall)
                        Text(result.pkgName, style = MaterialTheme.typography.bodySmall)
                        Text(
                            result.error?.message.orEmpty(),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.error,
                        )
                        Row(modifier = Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(onClick = { onUninstall(result.pkgName) }) { Text("Uninstall") }
                            TextButton(onClick = { onTrust(result) }) { Text("Trust this key") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = onDismiss) { Text("Close") } },
    )
}
