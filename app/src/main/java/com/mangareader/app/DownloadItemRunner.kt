package com.mangareader.app

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

/**
 * Executes one queued chapter download.
 *
 * This class owns source lookup, handle recovery, page transfer and the
 * per-drain chapter-list cache. [DownloadService] remains responsible for queue
 * lifecycle, pause/skip/cancel semantics and foreground-service state.
 */
internal class DownloadItemRunner(
    private val context: Context,
    private val resolveSource: suspend (String) -> Source? = { id ->
        SourceManager.listAllSources(context).firstOrNull { it.id == id }
    },
    private val notifyProgress: () -> Unit,
) {
    private val chaptersBySeries = mutableMapOf<String, Map<String, Chapter>>()

    fun clearSession() {
        chaptersBySeries.clear()
    }

    suspend fun download(item: DownloadItem): String? {
        if (Downloads.isComplete(context, item.chapterId)) {
            DownloadIndex.record(context, item)
            return null
        }

        val src = resolveSource(item.sourceId) ?: throw IllegalStateException(
                "\"${item.seriesTitle}\" — source is no longer installed"
            )

        if (item.isScheduledAutoDownload() && (!src.supportsDownload || src.isAnime)) {
            return "Source no longer supports manga downloads"
        }
        DownloadPaths.register(context, item, src.name)

        val rebuilt = src.rehydrateChapter(
            Chapter(id = item.chapterId, name = item.chapterName, handle = null)
        )

        try {
            fetchPages(src, item, rebuilt)
        } catch (e: CancellationException) {
            throw e
        } catch (rebuiltFailure: Throwable) {
            if (!blamesTheHandle(rebuiltFailure)) throw rebuiltFailure
            val genuine = genuineChapter(src, item)
            if (genuine == null || genuine.handle == null) throw rebuiltFailure
            Log.w(
                TAG,
                "Rebuilt handle rejected for ${item.chapterId}; " +
                    "retrying with the source's own chapter",
                rebuiltFailure
            )
            fetchPages(src, item, genuine)
        }

        return if (Downloads.isComplete(context, item.chapterId)) {
            DownloadIndex.record(context, item)
            null
        } else {
            "Finished without marking the chapter complete"
        }
    }

    private fun blamesTheHandle(t: Throwable): Boolean =
        t !is DownloadedCbzException && (t !is ChapterDownloadException || t.totalPages == 0)

    private suspend fun fetchPages(src: Source, item: DownloadItem, chapter: Chapter) {
        var retries = 0
        while (true) {
            try {
                val progress: suspend (List<java.io.File?>) -> Unit = { partial ->
                    DownloadQueue.setProgress(
                        item.chapterId,
                        ready = partial.count { it != null },
                        total = partial.size,
                    )
                    notifyProgress()
                }
                if (src is TachiyomiSourceAdapter) {
                    src.downloadPages(chapter, item.saveAsCbz, progress)
                } else {
                    src.loadPagesProgressively(chapter, persist = true, onUpdate = progress)
                }
                return
            } catch (cancelled: CancellationException) {
                // Pause, cancel and skip must never schedule another attempt.
                throw cancelled
            } catch (failure: ChapterDownloadException) {
                if (!shouldRetryTransientChapterFailure(failure, retries)) throw failure
                retries++
                Log.w(TAG, "Temporary page transfer error in ${item.chapterId}; retrying remaining pages", failure)
                // Previously verified pages remain in the chapter directory.
                // The page loader skips those files on the next pass.
                delay(TRANSIENT_CHAPTER_RETRY_DELAY_MS)
            }
        }
    }

    private suspend fun genuineChapter(src: Source, item: DownloadItem): Chapter? {
        if (item.seriesId.isBlank()) return null
        chaptersBySeries[item.seriesId]?.let { return it[item.chapterId] }

        val fetched = try {
            val series = src.restoreSeries(item.seriesId, item.seriesTitle)
            if (series == null) emptyList() else src.listChapters(series)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Log.w(TAG, "Could not re-list chapters for ${item.seriesId}", e)
            emptyList()
        }

        return fetched.associateBy { it.id }
            .also { chaptersBySeries[item.seriesId] = it }[item.chapterId]
    }

    private companion object {
        const val TAG = "DownloadItemRunner"
    }
}
