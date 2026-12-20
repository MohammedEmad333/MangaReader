package com.mangareader.app

import androidx.compose.runtime.Composable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal enum class TransientRouteResult {
    NONE,
    CONTENT,
    EMBED
}

@Composable
internal fun RootTransientRoute(
    root: RootRouteContext
): TransientRouteResult {
    val context = root.context
    val appState = root.app
    val browseState = root.browse
    val seriesState = root.series
    val readerSession = root.reader
    val mediaState = root.media
    val actions = root.actions
    val embed = mediaState.embed
    if (appState.challengeUrl == null && embed != null) {
        EmbedPlayerRoute(
            embed = embed,
            media = mediaState.media,
            onMediaFound = { mediaState.media = it },
            onDismissMedia = { mediaState.media = null },
            onBack = { mediaState.embed = null },
            onPlayerError = { appState.error = it }
        )
        return TransientRouteResult.EMBED
    }

    val challenge = appState.challengeUrl
    if (challenge != null) {
        ChallengeRoute(
            url = challenge,
            onSolved = {
                appState.challengeUrl = null
                val openSeriesAgain = seriesState.active
                if (openSeriesAgain != null) {
                    val origin = seriesState.origin
                    actions.openSeries(openSeriesAgain)
                    seriesState.origin = origin
                } else {
                    browseState.source?.let {
                        actions.openSource(
                            it,
                            browseState.query,
                            browseState.mode
                        )
                    }
                }
            },
            onBack = { appState.challengeUrl = null }
        )
        return TransientRouteResult.CONTENT
    }

    val chapterIndex = readerSession.chapterIndex
    val chapter = chapterIndex?.let {
        seriesState.chapters.getOrNull(it)
    }
    if (
        chapterIndex != null &&
        chapter != null &&
        readerSession.pages.isNotEmpty() &&
        readerSession.activeIdentity == ReaderSessionIdentity(
            browseState.sourceId.orEmpty(),
            seriesState.active?.id.orEmpty(),
            chapter.id,
        )
    ) {
        ReaderRoute(
            pages = readerSession.pages,
            stillLoading = readerSession.loading,
            hasDemandLoadedPages = readerSession.hasDemandLoadedPages,
            demandFailedPages = readerSession.demandFailedPages,
            onDemandViewport = readerSession::requestVisiblePages,
            onDemandPage = readerSession::requestCurrentPage,
            verifyDemandCompletion = readerSession::verifyCbzCompletion,
            sourceId = browseState.sourceId.orEmpty(),
            series = seriesState.active,
            chapter = chapter,
            chapters = seriesState.chapters,
            chapterIndex = chapterIndex,
            onOpenChapter = { actions.openChapter(it) },
            onRetryPage = { actions.retryChapterPage(chapterIndex, it) },
            onPreloadNext = { readerSession.preloadNext(root.scope, chapter.id) },
            onClose = {
                ReaderSessionCheckpointStore.clear(context)
                readerSession.close()
                appState.readTick++
                root.scope.launch {
                    try {
                        ReaderHistoryWriter.flush()
                    } catch (error: Exception) {
                        // Report a failed history write, but still refresh the
                        // visible history and never leave the reader stuck open.
                        appState.error = "Could not save reading history: " +
                            (error.localizedMessage ?: "Storage error")
                    }
                    appState.history = withContext(Dispatchers.IO) {
                        History.forDisplay(context)
                    }
                }
            }
        )
        return TransientRouteResult.CONTENT
    }

    return TransientRouteResult.NONE
}
