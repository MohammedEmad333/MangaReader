package com.mangareader.app

import android.text.format.DateUtils
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import java.io.File

@Composable
internal fun DataStorageLocationSection(
    locationLabel: String,
    moving: Boolean,
    customDir: File?,
    active: Boolean,
    reorganising: Boolean,
    onChooseLocation: () -> Unit,
    onUseAppStorage: () -> Unit,
    onImport: () -> Unit,
    onReorganise: () -> Unit,
) {
    SectionHeader("Storage location")

    SettingsSearchAnchor(SettingsSearchTarget.STORAGE_LOCATION) {
        DataActionCard(
            title = locationLabel,
            summary = if (moving) "Moving chapters…" else "Chapter downloads and automatic backups",
            actionLabel = "Change",
            enabled = !moving,
            onAction = onChooseLocation,
            onRowClick = onChooseLocation,
        )
    }

    if (customDir != null && !active) {
        PrefNote(
            "⚠ ${customDir.absolutePath} can't be written to right now, so " +
                "downloads are going to app storage instead. Storage permission " +
                "revoked, or the card it's on isn't mounted.",
        )
    }

    if (customDir != null) {
        DataActionCard(
            title = "Use app storage",
            summary = "Back to the default, inside the app",
            actionLabel = "Reset",
            enabled = !moving,
            onAction = onUseAppStorage,
        )
    }

    SettingsSearchAnchor(SettingsSearchTarget.IMPORT_BACKUP) {
        DataActionCard(
            title = SettingsSearchTarget.IMPORT_BACKUP.label,
            summary = "Library, categories, read state and history from a .tachibk file",
            actionLabel = "Scan",
            enabled = !reorganising && !moving,
            onAction = onImport,
        )
    }

    DataActionCard(
        title = "Reorganise downloads",
        summary = if (reorganising) {
            "Filing chapters…"
        } else {
            "File chapters from before this layout under source and series"
        },
        actionLabel = "Run",
        enabled = !reorganising && !moving,
        onAction = onReorganise,
    )

    PrefNote(
        "A “Yomu” folder is created inside whatever you pick, holding " +
            "“downloads” and “backups”. Chapters are filed under source, then " +
            "series, then chapter, so the tree reads the same in a file manager " +
            "as it does in the app. Anything left in app storage doesn't survive " +
            "uninstalling; a folder you picked does.",
    )
}

@Composable
internal fun DataBackupSettingsSection(
    busy: Boolean,
    frequency: BackupFrequency,
    lastBackup: Long,
    lastAttempt: Long,
    lastAttemptSucceeded: Boolean,
    lastFailure: AutomaticBackupFailure?,
    onRetryAutomaticBackup: () -> Unit,
    onCheckSavedBackups: () -> Unit,
    customDirectorySelected: Boolean,
    onCreateBackup: () -> Unit,
    onRestoreBackup: () -> Unit,
    onFrequencyChange: (BackupFrequency) -> Unit,
) {
    SettingsSearchAnchor(SettingsSearchTarget.BACKUP_RESTORE) {
        SectionHeader(SettingsSearchTarget.BACKUP_RESTORE.label)
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Row(
                modifier = Modifier.padding(12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                OutlinedButton(
                    enabled = !busy,
                    onClick = onCreateBackup,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Create backup")
                }
                OutlinedButton(
                    enabled = !busy,
                    onClick = onRestoreBackup,
                    modifier = Modifier.weight(1f),
                ) {
                    Text("Restore backup")
                }
            }
        }
    }

    PrefNote(
        "Manual backups are encrypted with a password you choose and can be restored " +
            "on any device with that password. Yomu cannot recover a forgotten password.",
    )

    SettingsSearchAnchor(SettingsSearchTarget.BACKUP_FREQUENCY) {
        SectionHeader(SettingsSearchTarget.BACKUP_FREQUENCY.label)
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 4.dp),
            shape = MaterialTheme.shapes.medium,
            color = MaterialTheme.colorScheme.surfaceContainerLow,
        ) {
            Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 4.dp)) {
                PrefChipRow(
                    label = "Frequency",
                    options = BackupFrequency.entries.map { it.label },
                    selected = BackupFrequency.entries.indexOf(frequency),
                    onSelect = { onFrequencyChange(BackupFrequency.entries[it]) },
                )
            }
        }
    }

    PrefNote(
        "Automatic backups are encrypted with a key kept on this device by this " +
            "installation of Yomu. They protect against mistakes and damaged data here, " +
            "but cannot be restored after reinstalling Yomu or on another phone — use a " +
            "password-protected manual backup for that. " +
            if (frequency != BackupFrequency.OFF && !customDirectorySelected) {
                "With the default location they also stay inside app storage, where a " +
                    "file manager can't reach them."
            } else {
                "Keeps the five most recent, then deletes the oldest. A backup holds " +
                    "the library, categories, history, read marks, resume positions " +
                    "and every source's settings — not the downloaded pages themselves."
            },
    )

    val backupHealth = automaticBackupHealth(lastBackup, lastAttempt, lastAttemptSucceeded, lastFailure)
    if (backupHealth.retryRecommended) {
        DataActionCard(
            title = "Automatic backup needs attention",
            summary = backupHealth.status,
            actionLabel = "Retry",
            enabled = !busy,
            onAction = onRetryAutomaticBackup,
        )
    }

    SettingsSearchAnchor(SettingsSearchTarget.CHECK_BACKUPS) {
        DataActionCard(
            title = SettingsSearchTarget.CHECK_BACKUPS.label,
            summary = "Verify older backups and identify unreadable or damaged files without deleting anything.",
            actionLabel = "Check",
            enabled = !busy,
            onAction = onCheckSavedBackups,
        )
    }

    DataActionCard(
        title = "Last automatic backup",
        summary = if (lastBackup <= 0L) {
            "Never"
        } else {
            DateUtils.getRelativeTimeSpanString(
                lastBackup,
                System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS,
            ).toString()
        },
    )
}

@Composable
private fun DataActionCard(
    title: String,
    summary: String,
    actionLabel: String? = null,
    enabled: Boolean = true,
    onAction: (() -> Unit)? = null,
    onRowClick: (() -> Unit)? = null,
) {
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 12.dp, vertical = 4.dp),
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.surfaceContainerLow,
        tonalElevation = 1.dp,
    ) {
        ListItem(
            headlineContent = {
                Text(title, style = MaterialTheme.typography.titleSmall)
            },
            supportingContent = {
                Text(summary, color = MaterialTheme.colorScheme.onSurfaceVariant)
            },
            trailingContent = if (actionLabel == null || onAction == null) null else {
                {
                    TextButton(onClick = onAction, enabled = enabled) {
                        Text(actionLabel)
                    }
                }
            },
            colors = ListItemDefaults.colors(containerColor = Color.Transparent),
            modifier = if (onRowClick != null) {
                Modifier.clickable(enabled = enabled, onClick = onRowClick)
            } else {
                Modifier
            },
        )
    }
}
