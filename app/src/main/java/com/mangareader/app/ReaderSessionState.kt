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

    var hasDemandLoadedPages by mutableStateOf(false)
        private set
    var demandFailedPages by mutableStateOf<Set<Int>>(emptySet())
        private set
    private var cbzDemand: ReaderCbzDemand? = null
    private var cbzReader: SavedCbzReader? = null

    suspend fun verifyCbzCompletion(): Boolean {
        val archive = cbzReader ?: return false
        return archive.verifyCompletion() && cbzReader === archive
    }

    fun requestVisiblePages(visible: List<Int>) { cbzDemand?.visible(visible) }
    fun requestCurrentPage(page: Int) { cbzDemand?.current(page) }

    private var loadJob: Job? = null
    private var preloadJob: Job? = null
    private var preloadSource: Source? = null
    private var preloadChapters: List<Chapter> = emptyList()
    private var preloadedChapterId: String? = null

    /**
     * Page-cache protection for the chapter on screen, held from open until
     * another chapter opens or the reader closes: a finished chapter can stay
     * on screen for hours after its loader returned.
     */
    private var chapterLease: ReaderPageCacheLease? = null

    /** Protection for the preloaded next chapter, until it is opened or abandoned. */
    private var preloadLease: ReaderPageCacheLease? = null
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
            cbzDemand?.let { demand ->
                if (retryAt in pages.indices) {
                    onClearError()
                    demand.retry(retryAt)
                }
                return
            }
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
        cbzDemand = null
        cbzReader = null
        hasDemandLoadedPages = false
        demandFailedPages = emptySet()
        // Take the new chapter's lease before dropping the old ones, so
        // reopening the same chapter, or opening the one just preloaded,
        // never leaves its folder unprotected in between.
        val cacheKey = ReaderPageCache.keyFor(chapter.id)
        if (chapterLease?.key != cacheKey || chapterLease?.isReleased != false) {
            val previous = chapterLease
            chapterLease = ReaderPageCache.acquire(cacheKey)
            previous?.close()
        }
        // A preload in flight is cut short: opening any chapter, or retrying a
        // page, must not compete with it. Its finished pages stay cached, and
        // transfers are serialized per file, so nothing is lost or torn. One
        // cut short before finishing may run again for the same chapter.
        val preloadInterrupted = preloadJob?.isActive == true
        preloadJob?.cancel()
        preloadJob = null
        if (retryAt == null || preloadInterrupted) preloadedChapterId = null
        if (retryAt == null) {
            preloadLease?.close()
            preloadLease = null
        }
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
                val cbz = streamChapterPages(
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

                if (cbz != null && token == loadSequence) {
                    val demand = ReaderCbzDemand(resumeAt)
                    cbzDemand = demand
                    cbzReader = cbz
                    hasDemandLoadedPages = true
                    demand.load(cbz.pageCount, cbz::page) { updated, failed ->
                        if (token == loadSequence) {
                            pages = updated
                            demandFailedPages = failed
                            if (!opened) {
                                opened = true
                                chapterIndex = index
                                loading = false
                                onRootLoadingChanged(false)
                                rootLoadingCallback = null
                            }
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
                    cbzDemand = null
                    cbzReader = null
                    hasDemandLoadedPages = false
                    onError(
                        if (error is SavedChapterOpenException) error.message.orEmpty()
                        else sourceFailureMessage(error, "Could not open this chapter")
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
     * Warm the chapter after the one on screen. Called by the reader once
     * [shouldPreloadNextChapter] and [isChapterReadyForPreload] agree for
     * [currentChapterId]; runs at most once per opened chapter and is
     * cancelled by opening another chapter, retrying a page, or closing.
     *
     * Ignored when the session has moved on since the reader asked (another
     * chapter, a load in progress), so a late call never preloads the wrong
     * chapter.
     */
    fun preloadNext(scope: CoroutineScope, currentChapterId: String) {
        val index = chapterIndex ?: return
        if (loading || activeIdentity?.chapterId != currentChapterId) return
        val source = preloadSource ?: return
        val next = preloadChapters.getOrNull(index + 1) ?: return
        if (preloadedChapterId == next.id || preloadJob?.isActive == true) return
        preloadedChapterId = next.id
        val lease = ReaderPageCache.acquire(ReaderPageCache.keyFor(next.id))
        preloadLease?.close()
        preloadLease = lease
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
        cbzDemand = null
        cbzReader = null
        hasDemandLoadedPages = false
        demandFailedPages = emptySet()
        preloadJob?.cancel()
        preloadJob = null
        preloadSource = null
        preloadChapters = emptyList()
        preloadedChapterId = null
        // Both folders become evictable; their release schedules a prune.
        preloadLease?.close()
        preloadLease = null
        chapterLease?.close()
        chapterLease = null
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
