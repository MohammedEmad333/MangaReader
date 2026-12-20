package com.mangareader.app

import android.net.Uri
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import java.io.File

@Composable
internal fun DataSettingsDialogs(
    askAccess: Boolean,
    onDismissAccess: () -> Unit,
    onGrantAccess: () -> Unit,
    importOpen: Boolean,
    onDismissImport: () -> Unit,
    confirmReorganise: Boolean,
    onDismissReorganise: () -> Unit,
    onConfirmReorganise: () -> Unit,
    pendingMove: Pair<File, File>?,
    onDismissMove: () -> Unit,
    onConfirmMove: (Pair<File, File>) -> Unit,
    message: String?,
    onDismissMessage: () -> Unit,
    pendingRestore: Uri?,
    restoreVerification: BackupVerificationReport?,
    restoreImpact: BackupRestoreImpact?,
    onDismissRestore: () -> Unit,
    onConfirmRestore: (Uri) -> Unit,
    confirmDownloads: Boolean,
    onDismissDownloads: () -> Unit,
    onConfirmDownloads: () -> Unit,
    confirmChapterLists: Boolean,
    onDismissChapterLists: () -> Unit,
    onConfirmChapterLists: () -> Unit,
) {
    if (askAccess) {
        AlertDialog(
            onDismissRequest = onDismissAccess,
            title = { Text("Allow access to storage?") },
            text = {
                Text(
                    "To keep downloads in a folder you choose, Yomu needs " +
                        "permission to manage files. Android grants this on its own " +
                        "settings screen rather than in a dialog, so this opens that " +
                        "screen — come back here afterwards and pick the folder.",
                )
            },
            confirmButton = {
                Button(onClick = onGrantAccess) {
                    Text("Open settings")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissAccess) {
                    Text("Cancel")
                }
            },
        )
    }

    if (importOpen) {
        TachiyomiImportDialog(onDismiss = onDismissImport)
    }

    if (confirmReorganise) {
        AlertDialog(
            onDismissRequest = onDismissReorganise,
            title = { Text("Reorganise downloads?") },
            text = {
                Text(
                    "Chapters downloaded before this layout sit in a folder named " +
                        "after a hash, which is unreadable but works. This files them " +
                        "under source and series instead.\n\nA chapter can only be " +
                        "placed if the app still knows what it was — anything it " +
                        "can’t identify is left where it is and keeps working.",
                )
            },
            confirmButton = {
                Button(onClick = onConfirmReorganise) {
                    Text("Reorganise")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissReorganise) {
                    Text("Cancel")
                }
            },
        )
    }

    if (pendingMove != null) {
        AlertDialog(
            onDismissRequest = onDismissMove,
            title = { Text("Move existing downloads?") },
            text = {
                Text(
                    "Downloads and backups already written are still in the old " +
                        "folder. Moving them keeps them readable; leaving them means " +
                        "they stay on disk taking up space but stop appearing in " +
                        "Downloads. On a large library this takes a while, and moving " +
                        "to an SD card is a copy rather than a rename, so give it time.",
                )
            },
            confirmButton = {
                Button(onClick = { onConfirmMove(pendingMove) }) {
                    Text("Move")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissMove) {
                    Text("Leave them")
                }
            },
        )
    }

    if (message != null) {
        AlertDialog(
            onDismissRequest = onDismissMessage,
            title = { Text("Backup") },
            text = { Text(message) },
            confirmButton = {
                Button(onClick = onDismissMessage) {
                    Text("Done")
                }
            },
        )
    }

    if (pendingRestore != null && restoreVerification != null) {
        NativeBackupReplacementDialog(
            restoreVerification = restoreVerification,
            restoreImpact = restoreImpact,
            onDismissRestore = onDismissRestore,
            onConfirmRestore = { onConfirmRestore(pendingRestore) },
        )
    }

    if (confirmDownloads) {
        AlertDialog(
            onDismissRequest = onDismissDownloads,
            title = { Text("Delete all downloads?") },
            text = {
                Text("Every downloaded chapter goes. This can't be undone.")
            },
            confirmButton = {
                Button(onClick = onConfirmDownloads) {
                    Text("Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissDownloads) {
                    Text("Cancel")
                }
            },
        )
    }

    if (confirmChapterLists) {
        AlertDialog(
            onDismissRequest = onDismissChapterLists,
            title = { Text("Clear chapter lists?") },
            text = {
                Text(
                    "A downloaded chapter stays on disk, but the series it belongs to " +
                        "won't open offline again until it's been opened once with a " +
                        "connection.",
                )
            },
            confirmButton = {
                Button(onClick = onConfirmChapterLists) {
                    Text("Clear")
                }
            },
            dismissButton = {
                TextButton(onClick = onDismissChapterLists) {
                    Text("Cancel")
                }
            },
        )
    }
}

internal fun BackupProtection.label(): String = when (this) {
    BackupProtection.NONE -> "none (unencrypted)"
    BackupProtection.PASSWORD -> "password-encrypted"
    BackupProtection.DEVICE -> "encrypted with this device's key"
}


/** The existing full-replacement warning and confirmation, separate from Add. */
@Composable
internal fun NativeBackupReplacementDialog(
    restoreVerification: BackupVerificationReport,
    restoreImpact: BackupRestoreImpact?,
    onDismissRestore: () -> Unit,
    onConfirmRestore: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRestore,
        title = { Text("Restore this backup?") },
        text = {
            Text(
                (if (restoreVerification.protection == BackupProtection.NONE) {
                    "WARNING: this backup is not encrypted. Anyone who had a copy of " +
                        "this file could read its saved source logins and settings. " +
                        "Restore it only if you trust where it came from, and delete " +
                        "unprotected copies afterwards.\n\n"
                } else "") +
                "Backup verified (read-only).\n" +
                    "Protection: ${restoreVerification.protection.label()}\n" +
                    "Created by Yomu: ${restoreVerification.appVersion.ifBlank { "unknown" }}\n" +
                    "Preference stores: ${restoreVerification.storeCount}\n" +
                    "Settings: ${restoreVerification.settingCount}\n" +
                    "Size: ${restoreVerification.byteCount} bytes\n" +
                    "Fingerprint: ${restoreVerification.fingerprint.take(12)}…\n\n" +
                    (restoreImpact?.let {
                        "Estimated changes in ${it.storesReplaced} backup stores:\n" +
                            "${it.settingsAdded} new settings, ${it.settingsChanged} changed, " +
                            "${it.settingsRemoved} removed, ${it.settingsUnchanged} unchanged.\n\n"
                    } ?: "") +
                    "Confirming will REPLACE your library, categories, history, " +
                    "read marks and source settings. Downloads stay on disk. " +
                    "The file is checked again before any settings are replaced.",
            )
        },
        confirmButton = {
            Button(onClick = { onConfirmRestore() }) {
                Text("Restore")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRestore) {
                Text("Cancel")
            }
        },
    )
}
