package com.mangareader.app

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.ListItem
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Composable
internal fun LibraryRefreshSettingsSection() {
    val context = LocalContext.current
    var sourcePickerOpen by remember { mutableStateOf(false) }
    var scheduleFrequency by remember { mutableStateOf(ChapterUpdateSchedulePrefs.frequency(context)) }
    var scheduleWifiOnly by remember { mutableStateOf(ChapterUpdateSchedulePrefs.wifiOnly(context)) }
    var automaticSummaryReload by remember { mutableIntStateOf(0) }
    var skipCompleted by remember {
        mutableStateOf(LibraryRefreshPrefs.skipCompleted(context))
    }
    var minimumAge by remember {
        mutableStateOf(LibraryRefreshPrefs.minimumAge(context))
    }

    data class RefreshSettingsSnapshot(
        val entryCount: Int,
        val eligibleCount: Int,
        val uncountedCount: Int,
        val sweepStartedAt: Long,
        val alreadyCounted: Int,
    )

    val snapshot by produceState<RefreshSettingsSnapshot?>(
        initialValue = null,
        LibraryRefresh.finishedAt,
        LibraryRefresh.running,
        skipCompleted,
        minimumAge,
    ) {
        val appContext = context.applicationContext
        value = withContext(Dispatchers.IO) {
            val entries = Library.list(appContext)
            val counts = SeriesIndex.all(appContext)
            val known = counts.keys
            val startedAt = RefreshCursor.startedAt(appContext)
            RefreshSettingsSnapshot(
                entryCount = entries.size,
                eligibleCount = LibraryRefreshPrefs.eligibleForFullRefresh(
                    context = appContext,
                    entries = entries,
                    counts = counts,
                ).size,
                uncountedCount = entries.count { it.seriesId !in known },
                sweepStartedAt = startedAt,
                alreadyCounted = if (startedAt <= 0L) {
                    0
                } else {
                    SeriesIndex.sweptSince(appContext, startedAt).size
                },
            )
        }
    }
    val entryCount = snapshot?.entryCount ?: 0
    val eligibleCount = snapshot?.eligibleCount ?: entryCount
    val uncountedCount = snapshot?.uncountedCount ?: 0

    LaunchedEffect(Unit) {
        withContext(Dispatchers.IO) {
            LibraryRefresh.loadSummary(context.applicationContext)
        }
    }

    SectionHeader("Automatic chapter checks")
    SettingsSearchAnchor(SettingsSearchTarget.CHECK_FREQUENCY) {
        ListItem(
            headlineContent = { Text(SettingsSearchTarget.CHECK_FREQUENCY.label) },
            supportingContent = { Text(scheduleFrequency.label) },
            modifier = Modifier.clickable {
                scheduleFrequency = scheduleFrequency.next()
                ChapterUpdateSchedulePrefs.setFrequency(context, scheduleFrequency)
                ScheduledAutoDownloads.settingsChanged(context)
                ChapterUpdateScheduler.schedule(context)
            },
        )
    }
    SettingsSearchAnchor(SettingsSearchTarget.CHECK_WIFI) {
        PrefSwitchRow(
            title = SettingsSearchTarget.CHECK_WIFI.label,
            checked = scheduleWifiOnly,
            summary = "Schedule checks only over Wi-Fi.",
            onChange = {
                scheduleWifiOnly = it
                ChapterUpdateSchedulePrefs.setWifiOnly(context, it)
                ChapterUpdateScheduler.schedule(context)
            },
        )
    }
    PrefNote("Each scheduled check scans up to 12 series, continuing through the library over later runs. Android may delay scheduled checks to save battery. Manual full-library refresh is unchanged.")

    val automaticSummary = remember(LibraryRefresh.finishedAt, scheduleFrequency, automaticSummaryReload) {
        ChapterUpdateCheckSummaryStore.load(context)
    }
    PrefNote("Last scheduled check: " + scheduledCheckOutcomeLabel(automaticSummary))
    TextButton(onClick = { automaticSummaryReload++ }) {
        Text("Refresh automatic-check status")
    }
    automaticSummary?.let {
        PrefNote("Finished: " + java.text.DateFormat.getDateTimeInstance(
            java.text.DateFormat.MEDIUM, java.text.DateFormat.SHORT,
        ).format(java.util.Date(it.completedAt)))
    }

    SectionHeader("Refresh policy")

    SettingsSearchAnchor(SettingsSearchTarget.SKIP_COMPLETE) {
        PrefSwitchRow(
            title = SettingsSearchTarget.SKIP_COMPLETE.label,
            checked = skipCompleted,
            summary = "Leave fully read series out of a full-library refresh.",
            onChange = { value ->
                skipCompleted = value
                LibraryRefreshPrefs.setSkipCompleted(context, value)
            },
        )
    }

    SettingsSearchAnchor(SettingsSearchTarget.REFRESH_AGAIN) {
        ListItem(
            headlineContent = { Text(SettingsSearchTarget.REFRESH_AGAIN.label) },
            supportingContent = {
                Text(
                    if (minimumAge == LibraryRefreshAge.ALL) {
                        "Every full refresh"
                    } else {
                        "${minimumAge.label} since the last successful check"
                    }
                )
            },
            modifier = Modifier.clickable {
                val next = minimumAge.next()
                minimumAge = next
                LibraryRefreshPrefs.setMinimumAge(context, next)
            },
        )
    }

    PrefNote(
        "These limits apply only to a full-library refresh. Refreshing a series " +
            "directly, refreshing selected sources, and filling missing counts " +
            "always follow your explicit request.",
    )

    SectionHeader("Chapter counts")
    if (LibraryRefresh.running) {
        val total = LibraryRefresh.total
        val done = LibraryRefresh.done
        ListItem(
            headlineContent = { Text("Refreshing…") },
            supportingContent = {
                Text(
                    listOfNotNull(
                        if (total > 0) "$done of $total" else "Starting",
                        LibraryRefresh.currentTitle.ifBlank { null },
                    ).joinToString(" • "),
                )
            },
        )
        LinearProgressIndicator(
            progress = { if (total <= 0) 0f else done.toFloat() / total },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp),
        )
        Row(modifier = Modifier.padding(16.dp)) {
            OutlinedButton(onClick = { LibraryRefreshService.stop(context) }) {
                Text("Stop")
            }
        }
        if (LibraryRefresh.scopeLabel.isNotBlank()) {
            PrefNote(
                "Only ${LibraryRefresh.scopeLabel}. This one can't be resumed — " +
                    "it is short enough to just run again.",
            )
        }
        PrefNote(
            if (LibraryRefresh.resumed > 0) {
                "Resumed — ${LibraryRefresh.resumed} series were already counted " +
                    "and are not being fetched again. This keeps going with the app " +
                    "closed, and stopping picks up here."
            } else {
                "This keeps going with the app closed. Stopping keeps whatever it " +
                    "has already counted, and starting again picks up where it stopped " +
                    "rather than from the top."
            },
        )
    } else {
        val sweepStartedAt = snapshot?.sweepStartedAt ?: 0L
        val alreadyCounted = snapshot?.alreadyCounted ?: 0
        val unfinished = sweepStartedAt > 0L

        ListItem(
            headlineContent = {
                Text(if (unfinished) "Resume refresh" else "Refresh library")
            },
            supportingContent = {
                Text(
                    when {
                        unfinished -> listOfNotNull(
                            "$alreadyCounted of $entryCount counted",
                            LibraryRefresh.coversRepaired.get()
                                .takeIf { it > 0 }
                                ?.let { "$it covers fixed" },
                        ).joinToString(" • ") + " — carries on from there"

                        LibraryRefresh.finishedAt > 0L -> listOfNotNull(
                            "${LibraryRefresh.counted} counted",
                            "${LibraryRefresh.newChapters.get()} new chapters",
                            if (LibraryRefresh.failed > 0) {
                                "${LibraryRefresh.failed} failed"
                            } else null,
                            if (LibraryRefresh.skipped > 0) {
                                "${LibraryRefresh.skipped} skipped"
                            } else null,
                            if (LibraryRefresh.resumed > 0) {
                                "${LibraryRefresh.resumed} resumed"
                            } else null,
                            LibraryRefresh.coversRepaired.get()
                                .takeIf { it > 0 }
                                ?.let { "$it covers fixed" },
                        ).joinToString(" • ")

                        else -> if (eligibleCount == entryCount) {
                            "Fetch chapter lists for all $entryCount series"
                        } else {
                            "Fetch $eligibleCount of $entryCount series under the current policy"
                        }
                    },
                )
            },
            modifier = Modifier.clickable {
                LibraryRefreshService.start(context)
            },
        )

        if (uncountedCount > 0) {
            ListItem(
                headlineContent = { Text("Refresh what's missing") },
                supportingContent = {
                    Text(
                        "$uncountedCount series have no chapter count yet — " +
                            "usually ones whose extension wasn't installed when " +
                            "the last refresh ran, or ones it failed on.",
                    )
                },
                modifier = Modifier.clickable {
                    LibraryRefreshService.startUncounted(context, uncountedCount)
                },
            )
        }

        ListItem(
            headlineContent = { Text("Refresh some sources") },
            supportingContent = {
                Text(
                    "Pick which sources to fetch instead of the whole library — " +
                        "useful when the summary above names one that failed.",
                )
            },
            modifier = Modifier.clickable { sourcePickerOpen = true },
        )

        if (unfinished) {
            Row(modifier = Modifier.padding(horizontal = 16.dp)) {
                TextButton(onClick = { LibraryRefreshService.startOver(context) }) {
                    Text("Start over")
                }
            }
            PrefNote(
                "A refresh was stopped before it finished. Resuming fetches only " +
                    "the series it hadn't reached; starting over fetches every " +
                    "series again, which is what you want if the counts are old " +
                    "rather than incomplete.",
            )
        } else if (LibraryRefresh.finishedAt > 0L) {
            Row(modifier = Modifier.padding(horizontal = 16.dp)) {
                TextButton(onClick = { LibraryRefresh.clearSummary(context) }) {
                    Text("Dismiss")
                }
            }
        }

        lastRefreshLabel(LibraryRefresh.finishedAt)?.let { PrefNote(it) }

        LibraryRefresh.firstError?.let { PrefNote("First error: $it") }

        val failures = remember(
            LibraryRefresh.finishedAt,
            LibraryRefresh.running,
        ) {
            LibraryRefresh.failureCounts()
        }
        if (failures.isNotEmpty()) {
            PrefNote(
                "Failures by source: " + failures.take(8).joinToString(" • ") {
                    "${SourceNames.nameOf(context, it.first)} ×${it.second}"
                } + if (failures.size > 8) " …" else "",
            )
        }

        PrefNote(
            "Unread counts, the unread badge and the Unread, Started and " +
                "Completed filters only know about series you have opened. This " +
                "fetches a chapter list for every series so they know about all " +
                "of them. It is one network request per series, so on a large " +
                "library it takes a while and is best left running on Wi‑Fi. " +
                "Nothing is downloaded — only the chapter lists.",
        )
    }

    if (sourcePickerOpen) {
        RefreshSourcePicker(
            onDismiss = { sourcePickerOpen = false },
            onStart = { ids, label ->
                sourcePickerOpen = false
                LibraryRefreshService.start(context, ids, label)
            },
        )
    }
}

/** Completed runs only; an unfinished or dismissed refresh has no timestamp. */
internal fun lastRefreshLabel(finishedAt: Long): String? {
    if (finishedAt <= 0L) return null
    val formatted = java.text.DateFormat.getDateTimeInstance(
        java.text.DateFormat.MEDIUM,
        java.text.DateFormat.SHORT,
    ).format(java.util.Date(finishedAt))
    return "Last refresh finished: $formatted"
}
