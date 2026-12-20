package com.mangareader.app

import android.content.Context
import kotlinx.coroutines.CoroutineScope

internal class LibraryActionController(
    context: Context,
    scope: CoroutineScope,
    appState: AppUiState,
    browseState: SourceBrowseState,
    seriesState: SeriesNavigationState,
    readerSession: ReaderSessionState,
    globalSearch: GlobalSearchState,
    migrationState: MigrationNavigationState,
    enrichSeries: (Source, Series) -> Unit,
    openChapter: (Int) -> Unit,
    openEpisode: (Chapter) -> Unit,
) {
    private val bulkActions = LibraryBulkActionController(
        context = context,
        scope = scope,
        appState = appState,
        browseState = browseState,
        seriesState = seriesState,
        globalSearch = globalSearch,
        migrationState = migrationState
    )

    private val savedSeriesActions = SavedSeriesActionController(
        context = context,
        scope = scope,
        appState = appState,
        browseState = browseState,
        seriesState = seriesState,
        readerSession = readerSession,
        enrichSeries = enrichSeries,
        openChapter = openChapter,
        openEpisode = openEpisode,
    )

    fun bulkSetRead(ids: Set<String>, value: Boolean) =
        bulkActions.setRead(ids, value)

    fun bulkDownload(ids: Set<String>) =
        bulkActions.download(ids)

    fun migrateAnime(
        from: MigrateFrom,
        toSource: Source,
        toSeries: Series
    ) = bulkActions.migrateAnime(from, toSource, toSeries)

    fun finishMangaMigration(mode: MangaMigrationMode, sourceName: String) =
        bulkActions.finishMigration(if (mode == MangaMigrationMode.Copy) "Copied to $sourceName" else "Moved to $sourceName")

    fun openUpdateChapter(entry: LibraryEntry, chapterId: String) =
        savedSeriesActions.openLibrary(entry, chapterId)

    fun openFromLibrary(entry: LibraryEntry) =
        savedSeriesActions.openLibrary(entry)

    fun openFromDownloads(entry: DownloadedSeries) =
        savedSeriesActions.openDownloads(entry)

    fun openFromHistory(entry: HistoryEntry) =
        savedSeriesActions.openHistory(entry)
}
