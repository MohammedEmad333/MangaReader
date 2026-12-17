package com.mangareader.app

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

internal data class LibraryDerivedState(
    val readIds: Set<String>,
    val downloadedIds: Set<String>,
    val counts: Map<String, SeriesCounts>,
    val groups: List<LibraryGroupView>,
    val ordering: List<Any?>,
)

private data class LibraryDerivedInputs(
    val readIds: Set<String>,
    val counts: Map<String, SeriesCounts>,
    val nsfwSources: Map<String, Boolean>,
    val lastReadAt: Map<String, Long>,
)

internal data class LibraryDownloadedIdsState(
    val ids: Set<String>,
    val ready: Boolean,
)

internal fun shouldLoadLibraryDownloadedIds(
    badgeDownloaded: Boolean,
    filterDownloaded: FilterState,
): Boolean = badgeDownloaded || filterDownloaded != FilterState.OFF

internal fun canArrangeLibraryGroups(
    filterDownloaded: FilterState,
    downloadedIdsReady: Boolean,
): Boolean = filterDownloaded == FilterState.OFF || downloadedIdsReady

/**
 * Download verification is deliberately independent from the first library
 * arrangement. DownloadIndex.seriesIds() validates every indexed chapter's
 * files and can take seconds on a large library; the ordinary grid needs those
 * IDs only for optional badges, not to decide which series to show.
 *
 * Keep the previous verified snapshot while a new revision is checked. The
 * Downloaded filter waits for the new snapshot; an unfiltered library can
 * render immediately and its badges update when verification finishes.
 */
@Composable
private fun rememberLibraryDownloadedIds(
    context: Context,
    badgeDl: Boolean,
    filterDownloaded: FilterState,
): LibraryDownloadedIdsState {
    val appContext = context.applicationContext
    val downloadRevision by DownloadIndex.changes.collectAsState()
    val storage = remember(downloadRevision) {
        DownloadStorageKey.current(appContext)
    }
    val shouldLoad = shouldLoadLibraryDownloadedIds(badgeDl, filterDownloaded)

    val state by produceState(
        initialValue = LibraryDownloadedIdsState(emptySet(), ready = !shouldLoad),
        shouldLoad,
        downloadRevision,
        storage,
    ) {
        if (!shouldLoad) {
            value = LibraryDownloadedIdsState(emptySet(), ready = true)
        } else {
            val previous = value
            value = previous.copy(ready = false)
            val verified = withContext(Dispatchers.IO) {
                runCatching {
                    StartupTimings.once("Downloaded ids") {
                        DownloadIndex.seriesIds(appContext)
                    }
                }.getOrNull()
            }
            // Keep the last verified snapshot if storage is temporarily
            // unavailable. On a first load, ready stays false so an explicit
            // Downloaded filter never mistakes an unverified empty set for truth.
            value = verified?.let { LibraryDownloadedIdsState(it, ready = true) }
                ?: previous
        }
    }
    return state
}

@Composable
private fun rememberLibraryDerivedInputs(
    context: Context,
    tick: Int,
    categories: List<Category>,
    sort: LibrarySort,
    badgeUnread: Boolean,
    fUnread: FilterState,
    fStarted: FilterState,
    fCompleted: FilterState,
    fNsfw: FilterState,
): LibraryDerivedInputs? {
    val appContext = context.applicationContext
    val nsfwVersion = SourceNsfw.version

    val state by produceState<LibraryDerivedInputs?>(
        initialValue = null,
        tick,
        categories,
        sort,
        badgeUnread,
        fUnread,
        fStarted,
        fCompleted,
        fNsfw,
        nsfwVersion,
    ) {
        value = withContext(Dispatchers.IO) {
            val readCat = categories.firstOrNull {
                it.name.equals("Read", ignoreCase = true)
            }
            val readIds = if (readCat == null) {
                emptySet()
            } else {
                Categories.seriesIn(appContext, readCat.id)
            }

            val wantsCounts =
                badgeUnread ||
                    sort == LibrarySort.UNREAD_COUNT ||
                    sort == LibrarySort.TOTAL_CHAPTERS ||
                    sort == LibrarySort.LATEST_CHAPTER ||
                    fUnread != FilterState.OFF ||
                    fStarted != FilterState.OFF ||
                    fCompleted != FilterState.OFF
            val counts = if (wantsCounts) {
                SeriesIndex.all(appContext)
            } else {
                emptyMap()
            }

            val nsfwSources = if (fNsfw == FilterState.OFF) {
                emptyMap()
            } else {
                SourceNsfw.all(appContext)
            }

            val lastReadAt = if (sort != LibrarySort.LAST_READ) {
                emptyMap()
            } else {
                // Keep only each series' latest timestamp without allocating
                // a separate history list for each series.
                libraryLastReadIndex(History.list(appContext))
            }

            LibraryDerivedInputs(
                readIds = readIds,
                counts = counts,
                nsfwSources = nsfwSources,
                lastReadAt = lastReadAt,
            )
        }
    }
    return state
}

@Composable
internal fun rememberLibraryDerivedState(
    context: Context,
    tick: Int,
    entries: List<LibraryEntry>,
    categories: List<Category>,
    grouping: LibraryGroup,
    search: String,
    mediaFilter: String,
    sort: LibrarySort,
    ascending: Boolean,
    randomSeed: Int,
    badgeDl: Boolean,
    badgeUnread: Boolean,
    fDownloaded: FilterState,
    fLocal: FilterState,
    fRead: FilterState,
    fUnread: FilterState,
    fStarted: FilterState,
    fCompleted: FilterState,
    fNsfw: FilterState,
    scroll: ScrollMemory,
): LibraryDerivedState? {
    // Scroll identity is intentionally cheap and synchronous. The lazy grid
    // reads ScrollMemory while it is being composed, so a new ordering has to
    // invalidate the old position before the next grid state is constructed.
    val ordering = remember(
        sort,
        ascending,
        randomSeed,
        grouping,
        search,
        mediaFilter,
        fDownloaded,
        fLocal,
        fRead,
        fUnread,
        fStarted,
        fCompleted,
    ) {
        listOf(
            sort,
            ascending,
            randomSeed,
            grouping,
            search.trim(),
            mediaFilter,
            fDownloaded,
            fLocal,
            fRead,
            fUnread,
            fStarted,
            fCompleted,
        )
    }
    scroll.sync(ordering)

    // Start this independent IO task before awaiting the small derived inputs.
    // The ordinary library grid does not depend on download badge verification.
    val downloadedState = rememberLibraryDownloadedIds(
        context = context,
        badgeDl = badgeDl,
        filterDownloaded = fDownloaded,
    )
    val canArrange = canArrangeLibraryGroups(fDownloaded, downloadedState.ready)
    // When the filter is off, downloaded IDs are presentation-only badges and
    // must not trigger a second full filter/sort pass after they arrive.
    val filterDownloadedIds = if (fDownloaded == FilterState.OFF) {
        emptySet()
    } else {
        downloadedState.ids
    }

    val inputs = rememberLibraryDerivedInputs(
        context = context,
        tick = tick,
        categories = categories,
        sort = sort,
        badgeUnread = badgeUnread,
        fUnread = fUnread,
        fStarted = fStarted,
        fCompleted = fCompleted,
        fNsfw = fNsfw,
    ) ?: return null

    val appContext = context.applicationContext
    val sourceNamesVersion = SourceNames.version
    val groups by produceState<List<LibraryGroupView>?>(
        initialValue = null,
        entries,
        categories,
        tick,
        grouping,
        search,
        sort,
        ascending,
        randomSeed,
        fDownloaded,
        fLocal,
        fRead,
        fUnread,
        fStarted,
        fCompleted,
        fNsfw,
        inputs,
        filterDownloadedIds,
        canArrange,
        sourceNamesVersion,
    ) {
        if (!canArrange) {
            value = null
        } else {
            val spec = LibraryArrangeSpec(
                search = search,
                sort = sort,
                ascending = ascending,
                randomSeed = randomSeed,
                filterDownloaded = fDownloaded,
                filterLocal = fLocal,
                filterRead = fRead,
                filterUnread = fUnread,
                filterStarted = fStarted,
                filterCompleted = fCompleted,
                filterNsfw = fNsfw,
                downloadedIds = filterDownloadedIds,
                readIds = inputs.readIds,
                counts = inputs.counts,
                nsfwSources = inputs.nsfwSources,
                lastReadAt = inputs.lastReadAt,
            )

            value = withContext(Dispatchers.IO) {
                StartupTimings.once("Library groups arrange") {
                    buildLibraryGroups(
                        context = appContext,
                        entries = entries,
                        categories = categories,
                        grouping = grouping,
                        spec = spec,
                    )
                }
            }
        }
    }

    // A filter that explicitly depends on download state must never arrange
    // against an unverified empty/old snapshot. The unfiltered grid is free to
    // render while its optional download badges are still being checked.
    if (!canArrange) return null
    val resolvedGroups = groups ?: return null
    return LibraryDerivedState(
        readIds = inputs.readIds,
        downloadedIds = if (badgeDl) downloadedState.ids else emptySet(),
        counts = inputs.counts,
        groups = resolvedGroups,
        ordering = ordering,
    )
}
