package com.mangareader.app

import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import androidx.compose.ui.platform.LocalContext
import java.io.File

@Composable
internal fun ReaderRoute(
    pages: List<File?>,
    stillLoading: Boolean,
    hasDemandLoadedPages: Boolean,
    demandFailedPages: Set<Int>,
    onDemandViewport: (List<Int>) -> Unit,
    onDemandPage: (Int) -> Unit,
    verifyDemandCompletion: suspend () -> Boolean,
    sourceId: String,
    series: Series?,
    chapter: Chapter,
    chapters: List<Chapter>,
    chapterIndex: Int,
    onOpenChapter: (Int) -> Unit,
    onRetryPage: (Int) -> Unit,
    onPreloadNext: () -> Unit,
    onClose: () -> Unit
) {
    val context = LocalContext.current
    val chapterKey = chapterKeyOf(sourceId, chapter)
    val routeIdentity = readerRouteIdentity(sourceId, series?.id, chapter.id)
    val total = pages.size

    key(routeIdentity) {
        var observedPage by remember { mutableIntStateOf(-1) }
        val progressWriteGate = remember { ReaderProgressWriteGate() }

        // Check actual files only when the reader reaches the final page.
        // A large chapter can contain hundreds of cached images, so never
        // inspect them synchronously on Compose's UI/progress callback.
        // React to updated page slots as well as the end of streaming so a
        // successful retry can finally mark a previously incomplete chapter.
        LaunchedEffect(observedPage, pages, stillLoading, hasDemandLoadedPages) {
            if (!hasDemandLoadedPages && shouldValidateReaderCompletion(observedPage, pages.size, stillLoading)) {
                val complete = withContext(Dispatchers.IO) {
                    isReaderChapterFullyLoadedAtEnd(observedPage, pages)
                }
                if (complete) ReadState.setRead(context, chapterKey, true)
            }
        }

        // A seek to the last saved CBZ page may leave skipped pages unmaterialized.
        // Keep the existing full validation rule without writing those pages to disk.
        val demandAtEnd = hasDemandLoadedPages && demandFailedPages.isEmpty() &&
            observedPage == pages.lastIndex && pages.lastOrNull() != null
        val demandAllMaterialized = demandAtEnd && pages.all { it != null }
        LaunchedEffect(demandAtEnd, demandAllMaterialized) {
            if (!demandAtEnd) return@LaunchedEffect
            val complete = if (demandAllMaterialized) withContext(Dispatchers.IO) {
                isReaderChapterFullyLoadedAtEnd(observedPage, pages)
            } else verifyDemandCompletion()
            if (complete) ReadState.setRead(context, chapterKey, true)
        }

        // Near the end of a fully streamed chapter, start on the next one so
        // turning the chapter doesn't begin with a page-list request. Only
        // when every page of this one is a usable image: a finished stream
        // can still hold failed slots, and those come first. Re-checked when
        // the slots change (a retried page arriving), on IO, never per frame;
        // the session ignores a call that arrives after it has moved on.
        val preloadDue = shouldPreloadNextChapter(
            observedPage, total, stillLoading, hasNext = chapterIndex < chapters.size - 1
        )
        LaunchedEffect(preloadDue, pages) {
            if (!preloadDue) return@LaunchedEffect
            val ready = withContext(Dispatchers.IO) { isChapterReadyForPreload(pages) }
            if (ready) onPreloadNext()
        }

        ReaderScreen(
            pages = pages,
            stillLoading = stillLoading,
            hasDemandLoadedPages = hasDemandLoadedPages,
            demandFailedPages = demandFailedPages,
            initialPage = safeReaderPageIndex(savedPage(context, chapterKey), total),
            sourceId = sourceId,
            seriesId = series?.id.orEmpty(),
            seriesTitle = series?.title ?: "",
            chapterName = chapter.name,
            chapters = chapters,
            chapterIndex = chapterIndex,
            hasPrev = chapterIndex > 0,
            hasNext = chapterIndex < chapters.size - 1,
            onPrev = { onOpenChapter(chapterIndex - 1) },
            onNext = { onOpenChapter(chapterIndex + 1) },
            onSelectChapter = onOpenChapter,
            onVisiblePages = { visible ->
                ReaderPagePriority.updateVisible(chapterKey, visible)
                onDemandViewport(visible)
            },
            onRetryPage = onRetryPage,
            onProgress = { page ->
                if (!isValidReaderPageIndex(page, total)) return@ReaderScreen
                observedPage = page
                ReaderPagePriority.update(chapterKey, page)
                onDemandPage(page)
                if (!progressWriteGate.shouldPersist(page, total)) return@ReaderScreen
                savePage(context, chapterKey, page)
                if (!isIncognito(context)) {
                    ReaderSessionCheckpointStore.save(
                        context,
                        ReaderSessionCheckpoint(
                            sourceId = sourceId,
                            seriesId = series?.id.orEmpty(),
                            chapterId = chapter.id,
                            page = page,
                        )
                    )
                }
                if (!isIncognito(context)) {
                    ReaderHistoryWriter.submit(
                        context,
                        HistoryEntry(
                            chapterKey = chapterKey,
                            title = listOfNotNull(series?.title, chapter.name)
                                .joinToString(" · "),
                            sourceId = sourceId,
                            seriesId = series?.id ?: "",
                            coverPath = when (val cover = series?.cover) {
                                is File -> cover.absolutePath
                                is String -> cover
                                else -> ""
                            },
                            page = page,
                            total = total,
                            updatedAt = System.currentTimeMillis()
                        )
                    )
                }
            },
            onClose = onClose
        )
    }
}
