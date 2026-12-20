package com.mangareader.app

import android.content.Context
import java.io.File

internal fun queueSeriesDownloads(
    context: Context,
    series: Series?,
    source: Source,
    chapters: List<Chapter>
): Int {
    val added = DownloadQueue.enqueue(context, seriesDownloadItems(series, source, chapters))
    if (added > 0) {
        if (DownloadQueue.paused) DownloadQueue.setPaused(context, false)
        DownloadService.start(context)
    }
    return added
}

internal fun seriesDownloadItems(series: Series?, source: Source, chapters: List<Chapter>): List<DownloadItem> {
    val seriesTitle = series?.title.orEmpty()
    val seriesId = series?.id.orEmpty()
    val cover = when (val value = series?.cover) {
        is File -> value.absolutePath
        is String -> value
        else -> ""
    }

    return chapters.map { chapter ->
        DownloadItem(source.id, chapter.id, chapter.name, seriesTitle, seriesId, cover)
    }
}

internal fun cancelSeriesDownloadsAction(
    context: Context,
    sourceId: String,
    seriesId: String
): Boolean {
    val active = DownloadQueue.activeId
    val removed = DownloadQueue.removeSeries(context, sourceId, seriesId)
    if (removed.isEmpty()) return false

    if (active != null && active in removed) {
        DownloadService.start(
            context,
            DownloadService.ACTION_SKIP,
            active
        )
    }

    return true
}
