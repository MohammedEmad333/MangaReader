package com.mangareader.app

import android.content.Context
import android.util.Log
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal class ReaderSessionState {
    var chapterIndex by mutableStateOf<Int?>(null)
        private set
    var pages by mutableStateOf<List<File?>>(emptyList())
        private set
    var loading by mutableStateOf(false)
        private set
    var activeIdentity by mutableStateOf<ReaderSessionIdentity?>(null)
        private set

    private var loadJob: Job? = null
    private var preloadJob: Job? = null
    private var preloadSource: Source? = null
    private var preloadChapters: List<Chapter> = emptyList()
    private var preloadedChapterId: String? = null
    private var loadSequence = 0
    private var rootLoadingCallback: ((Boolean) -> Unit)? = null

    fun open(
        context: Context,
        scope: CoroutineScope,
        source: Source,
        seriesId: String,
        chapters: List<Chapter>,
        index: Int,
        onRootLoadingChanged: (Boolean) -> Unit,
        onClearError: () -> Unit,
        onError: (String) -> Unit,
        retryAt: Int? = null,
    ) {
        val chapter = chapters.getOrNull(index) ?: return
        val requestedIdentity = ReaderSessionIdentity(source.id, seriesId, chapter.id)
        if (!requestedIdentity.isValid()) return
        if (retryAt != null) {
            if (!canRetryReaderSession(activeIdentity, requestedIdentity, chapterIndex, index, loading)) return
            val retryFile = pages.getOrNull(retryAt)
            val missingOrInvalid = canRetryReaderPage(pages, loading, chapterIndex, index, retryAt)
            val cacheRedownload = !loading && chapterIndex == index &&
                isReaderCachePage(retryFile, context.cacheDir)
            if (!missingOrInvalid && !cacheRedownload) return
            // The caller explicitly requested this page. Never delete offline downloads.
            if (cacheRedownload && !invalidateReaderCachePage(retryFile, context.cacheDir)) return
        }
        val previousPages = if (retryAt != null) pages.toMutableList().apply {
            if (retryAt in indices) this[retryAt] = null
        } else emptyList()
        onClearError()
        loadJob?.cancel()
        // A preload in flight for this very chapter is cut short too: its page
        // list and finished pages are already cached, and the loader below
        // writes through its own temporary files, so nothing is lost or torn.
        preloadJob?.cancel()
        preloadJob = null
        if (retryAt == null) preloadedChapterId = null
        preloadSource = source
        preloadChapters = chapters
        // Release the previous screen's loading indicator before replacing its callback.
        rootLoadingCallback?.invoke(false)
        rootLoadingCallback = null

        val resumeAt = retryAt ?: savedPage(
            context,
            chapterKeyOf(source.id, chapter)
        )
        val token = ++loadSequence
        activeIdentity = requestedIdentity
        rootLoadingCallback = onRootLoadingChanged
        if (retryAt == null) {
            // Never display the previous series/chapter while a new one loads.
            pages = emptyList()
            chapterIndex = null
        }
        var opened = false

        loadJob = scope.launch {
            // A queued coroutine may begin after the reader was closed or replaced.
            if (token != loadSequence) return@launch
            loading = true
            onRootLoadingChanged(true)
            try {
                streamChapterPages(
                    source = source,
                    chapter = chapter,
                    resumeAt = resumeAt
                ) { partial ->
                    withContext(Dispatchers.Main) {
                        if (token != loadSequence) return@withContext
                        pages = if (retryAt == null) partial else mergeRetriedReaderPages(previousPages, partial)
                        if (!opened && partial.isNotEmpty()) {
                            opened = true
                            chapterIndex = index
                        }
                    }
                }

                if (token == loadSequence && pages.isEmpty()) {
                    // A completed empty stream must not leave a chapter selected.
                    if (retryAt == null) chapterIndex = null
                    onError("This chapter has no pages")
                }
            } catch (error: CancellationException) {
                throw error
            } catch (error: Throwable) {
                if (token == loadSequence) {
                    onError(
                        sourceFailureMessage(
                            error,
                            "Could not open this chapter"
                        )
                    )
                    // Preserve successfully streamed pages on a network failure.
                    // The reader can still display them while reporting the error.
                    if (pages.isEmpty()) {
                        pages = previousPages
                        if (retryAt == null) chapterIndex = null
                    }
                }
            } finally {
                if (token == loadSequence) {
                    loading = false
                    onRootLoadingChanged(false)
                    rootLoadingCallback = null
                    // Do not retain a completed chapter streaming job.
                    loadJob = null
                }
            }
        }
    }

    /**
     * Warm the chapter after the one on screen. Called by the reader when
     * [shouldPreloadNextChapter] says so; runs at most once per opened chapter
     * and is cancelled by opening another chapter or closing the reader.
     */
    fun preloadNext(scope: CoroutineScope) {
        val index = chapterIndex ?: return
        val source = preloadSource ?: return
        val next = preloadChapters.getOrNull(index + 1) ?: return
        if (preloadedChapterId == next.id || preloadJob?.isActive == true) return
        preloadedChapterId = next.id
        preloadJob = scope.launch {
            try {
                source.preloadChapter(next)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                // Nobody waits on a preload; opening the chapter reports
                // the real failure if there is one.
                Log.w(TAG, "Next-chapter preload failed for ${next.id}", error)
            }
        }
    }

    fun close() {
        loadJob?.cancel()
        loadJob = null
        preloadJob?.cancel()
        preloadJob = null
        preloadSource = null
        preloadChapters = emptyList()
        preloadedChapterId = null
        loadSequence++
        rootLoadingCallback?.invoke(false)
        rootLoadingCallback = null
        loading = false
        chapterIndex = null
        activeIdentity = null
        pages = emptyList()
    }

    private companion object {
        const val TAG = "ReaderSessionState"
    }
}
