package com.mangareader.app

import androidx.compose.runtime.Composable

@Composable
internal fun RootSeriesRoute(
    root: RootRouteContext
) {
    val appState = root.app
    val browseState = root.browse
    val seriesState = root.series
    val actions = root.actions
    val series = seriesState.active ?: return
    val savedSource = browseState.source as? SavedDownloadsSource
    if (seriesState.origin == SeriesOrigin.DOWNLOADS && savedSource != null) {
        SavedDownloadsChapters(
            title = series.title,
            chapters = seriesState.chapters,
            loading = root.reader.loading,
            error = appState.error,
            source = savedSource,
            readTick = appState.readTick,
            onOpen = actions::openChapter,
            onBack = actions::backFromSeries,
            onDelete = { ids ->
                val generation = seriesState.snapshotGeneration()
                val result = savedSource.deleteChapters(ids)
                if (seriesState.isCurrent(series.id, generation) && browseState.source === savedSource) {
                    seriesState.chapters = seriesState.chapters.filterNot { it.id in result.removedIds }
                    if (result.removedIds.isNotEmpty()) appState.downloadTick++
                }
                result
            },
        )
        return
    }
    val seriesChallengeUrl = browseState.source?.let { source ->
        challengeUrlForSeries(
            seriesUrl = source.seriesUrl(series),
            siteUrl = source.siteUrl(),
        )
    }
    val solveFromSeries: (() -> Unit)? =
        if (seriesChallengeUrl == null) null else fun() {
            appState.challengeUrl = seriesChallengeUrl
        }

    SeriesRoute(
        series = series,
        chapters = seriesState.chapters,
        chaptersFetched = seriesState.fetched,
        source = browseState.source,
        sourceId = browseState.sourceId,
        loading = appState.loading,
        error = appState.error,
        readTick = appState.readTick,
        scroll = root.ui.seriesScroll,
        localDownloadTick = appState.downloadTick,
        onFindVideos = { actions.findVideos(it) },
        onDownload = { source, chapter -> actions.downloadChapter(source, chapter) },
        onDownloadAll = { source, chapters -> actions.downloadAll(source, chapters) },
        onCancelDownloads = { sourceId, seriesId ->
            actions.cancelSeriesDownloads(sourceId, seriesId)
        },
        onDownloadStateChanged = { appState.downloadTick++ },
        onOpenChapter = { actions.openChapter(it) },
        onRefresh = { actions.refreshChapters() },
        onReadStateChanged = { appState.readTick++ },
        onLibraryChanged = { appState.libraryTick++ },
        onSearchTag = actions::searchSeriesTag,
        onLibrarySearchTag = { tag ->
            actions.backFromSeries()
            root.ui.onLibrarySearchChange(tag)
            root.ui.onLibrarySearchOpenChange(true)
            appState.currentTab = 0
        },

        onGlobalSearchTag = actions::searchGlobalTag,

        onMigrate = actions::startMigration,

        onSolveChallenge = solveFromSeries,
        onBack = actions::backFromSeries
    )
}
