package com.mangareader.app

import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.ui.platform.LocalContext
import coil.imageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun DownloadSettings(onOpenDownloadQueue: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var tick by remember { mutableIntStateOf(0) }
    var confirmDelete by remember { mutableStateOf(false) }
    var deleting by remember { mutableStateOf(false) }
    var scheduledAutoDownloads by remember { mutableStateOf(AutoDownloadPrefs.scheduledEnabled(context)) }
    val chapterCheckFrequency = ChapterUpdateSchedulePrefs.frequency(context)
    var autoDownloadWifiOnly by remember {
        mutableStateOf(AutoDownloadPrefs.wifiOnly(context))
    }
    var autoDownloadLimit by remember {
        mutableStateOf(AutoDownloadPrefs.limit(context))
    }
    var saveAsCbz by remember { mutableStateOf(DownloadFormatPrefs.saveAsCbz(context)) }
    val use = rememberStorageUse(tick)

    val queued = DownloadQueue.items.size
    val failed = DownloadQueue.failed.size
    val scheduled = DownloadQueue.items.count { it.isScheduledAutoDownload() }

    SettingsColumn {
        SectionHeader("Queue")
        SettingsSearchAnchor(SettingsSearchTarget.DOWNLOAD_QUEUE) {
            SettingsActionCard(
                title = SettingsSearchTarget.DOWNLOAD_QUEUE.label,
                summary = when {
                    failed > 0 && queued > 0 -> "$queued waiting · $failed failed"
                    failed > 0 -> "$failed failed"
                    queued == 0 -> "Nothing queued"
                    DownloadQueue.paused -> "$queued waiting · paused"
                    scheduled == queued && DownloadQueue.activeId == null -> "$scheduled scheduled"
                    queued == 1 && DownloadQueue.activeId != null -> "1 chapter downloading"
                    queued == 1 -> "1 chapter queued"
                    else -> "$queued chapters queued"
                },
                onClick = onOpenDownloadQueue,
            )
        }

        SectionHeader("Automatic downloads")
        SettingsSearchAnchor(SettingsSearchTarget.BACKGROUND_DOWNLOADS) {
            PrefSwitchRow(
                title = SettingsSearchTarget.BACKGROUND_DOWNLOADS.label,
                checked = scheduledAutoDownloads,
                summary = if (chapterCheckFrequency == ChapterUpdateFrequency.OFF) {
                    "Set a chapter check frequency in Library settings to use this."
                } else {
                    "Saves new manga chapters in the background for titles you've opted in."
                },
                onChange = { value ->
                    scheduledAutoDownloads = value
                    AutoDownloadPrefs.setScheduledEnabled(context, value)
                    ScheduledAutoDownloads.settingsChanged(context)
                },
            )
        }
        PrefNote("The first check sets a baseline without saving older chapters. " +
            "Android may delay checks, and force-stopping Yomu stops background work until you open it again.")
        SettingsSearchAnchor(SettingsSearchTarget.DOWNLOAD_WIFI) {
            PrefSwitchRow(
                title = SettingsSearchTarget.DOWNLOAD_WIFI.label,
                checked = autoDownloadWifiOnly,
                summary = "Scheduled downloads wait for unmetered Wi-Fi when this is on.",
                onChange = { value ->
                    autoDownloadWifiOnly = value
                    AutoDownloadPrefs.setWifiOnly(context, value)
                    if (scheduledAutoDownloads) ScheduledAutoDownloads.settingsChanged(context, networkChanged = true)
                },
            )
        }
        SettingsSearchAnchor(SettingsSearchTarget.DOWNLOAD_CAP) {
            SettingsActionCard(
                title = SettingsSearchTarget.DOWNLOAD_CAP.label,
                summary = autoDownloadLimit.label,
                onClick = {
                    val next = autoDownloadLimit.next()
                    autoDownloadLimit = next
                    AutoDownloadPrefs.setLimit(context, next)
                },
            )
        }
        PrefNote(
            "Opt in to automatic downloads from a manga title’s ⋮ menu."
        )

        SectionHeader("Format")
        SettingsSearchAnchor(SettingsSearchTarget.CBZ) {
            PrefSwitchRow(
                title = SettingsSearchTarget.CBZ.label,
                checked = saveAsCbz,
                summary = "Saves each new chapter as one archive. Existing downloads and the current queue keep their format.",
                onChange = { value ->
                    DownloadFormatPrefs.setSaveAsCbz(context, value)
                    saveAsCbz = value
                },
            )
        }

        SectionHeader("On device")
        SettingsSearchAnchor(SettingsSearchTarget.SAVED_DOWNLOADS) {
            SettingsActionCard(
                title = SettingsSearchTarget.SAVED_DOWNLOADS.label,
                summary = if (deleting) {
                    "Deleting…"
                } else {
                    storageLine(use?.downloadCount, use?.downloads, "chapters")
                },
                trailing = {
                    when {
                        deleting -> TextButton(onClick = {}, enabled = false) { Text("Deleting…") }
                        (use?.downloadCount ?: 0) > 0 -> {
                            TextButton(onClick = { confirmDelete = true }) { Text("Delete all") }
                        }
                    }
                },
            )
        }
        PrefNote(
            if (StorageLocation.chosen(context) == null) {
                "Downloads live in the app's own storage, so only this button and " +
                    "uninstalling reclaim them — the system won't evict them the way " +
                    "it evicts the reading cache."
            } else {
                "Downloads are saved in the folder you chose under Data and storage. " +
                    "They stay there if you uninstall Yomu, and the system won't clear " +
                    "them the way it clears the reading cache."
            }
        )
    }

    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            title = { Text("Delete all downloads?") },
            text = {
                Text(
                    "Every downloaded chapter goes, including anything only readable " +
                        "offline. This can't be undone."
                )
            },
            confirmButton = {
                Button(onClick = {
                    confirmDelete = false
                    deleting = true
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) {
                                Downloads.deleteAll(context.applicationContext)
                            }
                        } finally {
                            deleting = false
                            tick++
                        }
                    }
                }) { Text("Delete") }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { Text("Cancel") }
            }
        )
    }
}

internal data class StorageUse(
    val downloadCount: Int,
    val downloads: Long,
    val pageCache: Long,
    val chapterLists: Long,
    val images: Long,
)

@Composable
internal fun rememberStorageUse(tick: Int): StorageUse? {
    val context = LocalContext.current
    var use by remember { mutableStateOf<StorageUse?>(null) }
    LaunchedEffect(tick, DownloadQueue.tick) {
        use = withContext(Dispatchers.IO) {
            StorageUse(
                downloadCount = runCatching { Downloads.count(context) }.getOrDefault(0),
                downloads = runCatching { Downloads.sizeBytes(context) }.getOrDefault(0L),
                pageCache = dirSize(File(context.cacheDir, "pages")),
                chapterLists = dirSize(File(context.filesDir, "chapterlists")),
                images = runCatching { context.imageLoader.diskCache?.size ?: 0L }.getOrDefault(0L),
            )
        }
    }
    return use
}

private fun dirSize(dir: File): Long = runCatching {
    if (!dir.exists()) 0L
    else dir.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
}.getOrDefault(0L)

internal fun storageLine(count: Int?, bytes: Long?, noun: String): String = when {
    count == null || bytes == null -> "Measuring…"
    count == 0 -> "Nothing downloaded"
    count == 1 -> "1 chapter · ${formatBytes(bytes)}"
    else -> "$count $noun · ${formatBytes(bytes)}"
}
