package com.mangareader.app

import android.content.Context
import android.util.Log
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.selects.select
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeout
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.WeakHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicReference
import java.util.concurrent.atomic.AtomicReferenceArray
import kotlin.coroutines.coroutineContext
import kotlin.random.Random
import eu.kanade.tachiyomi.source.model.Page as TachiPage

/**
 * Owns page-list validation, progressive page loading, retries, connection
 * recycling and persistence for one Tachiyomi extension source.
 */
internal class TachiyomiPageLoader(
    private val delegate: CatalogueSource,
    private val context: Context,
) {
    suspend fun loadPagesProgressively(
        chapter: Chapter,
        persist: Boolean,
        startAt: Int,
        onUpdate: suspend (List<File?>) -> Unit,
    ) = loadPagesProgressively(chapter, persist, startAt, onUpdate, saveAsCbz = false)

    suspend fun loadPagesProgressively(
        chapter: Chapter,
        persist: Boolean,
        startAt: Int,
        onUpdate: suspend (List<File?>) -> Unit,
        saveAsCbz: Boolean,
        onSavedCbz: ((SavedCbzReader) -> Unit)? = null,
    ) = coroutineScope {
        val job = coroutineContext
        if (!persist) {
            val saved = Downloads.readerChapterOrNull(context, chapter.id, deferCbz = onSavedCbz != null) { job.ensureActive() }
            when (saved) {
                is SavedReaderChapter.Files -> {
                    onUpdate(saved.pages)
                    return@coroutineScope
                }
                is SavedReaderChapter.Cbz -> {
                    checkNotNull(onSavedCbz)(saved.reader)
                    return@coroutineScope
                }
                null -> Unit
            }
        } else if (Downloads.isComplete(context, chapter.id)) {
            // The queue does not need extracted files if the chapter already finished.
            return@coroutineScope
        }

        val sChapter = chapter.handle as? SChapter
        if (sChapter == null) {
            onUpdate(emptyList())
            if (persist) {
                throw ChapterDownloadException(
                    0,
                    0,
                    IllegalStateException("No chapter handle")
                )
            }
            return@coroutineScope
        }

        // The reader path may reuse a page list the preloader fetched moments
        // ago; downloads always ask the source, since they persist the result.
        val memoKey = preloadKey(chapter)
        val memoized = if (persist) null else preloadedPageLists.take(memoKey)
        val pages = memoized ?: cappedPageList(sChapter).also {
            // A preload cancelled by this very open may still have stored its
            // list after the take above missed; this fresh list supersedes it.
            if (!persist) preloadedPageLists.remove(memoKey)
        }
        val stored = if (persist) Downloads.dirFor(context, chapter.id) else null
        if (stored != null) {
            val marker = File(stored, DOWNLOAD_COMPLETE_MARKER)
            if (marker.exists()) {
                if (isCbzCompletionMarker(readDownloadCompletionMarker(stored))) {
                    throw DownloadedCbzException("This CBZ is damaged. Delete it before downloading the chapter again")
                }
                if (!canSafelyRepairOfflineChapter(stored, pages.size)) {
                    throw ChapterDownloadException(
                        0, pages.size,
                        IllegalStateException(
                            "Stored chapter needs manual review: ambiguous files or page count changed"
                        )
                    )
                }
            }
        }
        val staging = stored?.let {
            try {
                prepareCbzStaging(it, chapter.id, pages.size, saveAsCbz)
            } catch (error: IOException) {
                if (error is DownloadedCbzException) throw error
                throw DownloadedCbzException("Could not prepare the CBZ download: ${error.message ?: "storage error"}", error)
            }
        }
        val dir = staging ?: stored ?: Downloads.cacheDirFor(context, chapter.id)
        // Held for the whole transfer, so a prune or a manual clear can never
        // remove files this load is writing. The reader session holds its own
        // lease on the chapter it displays, which outlives this one.
        val recovery = StaleUrlRecovery(chapter, sChapter, pages)
        val done = arrayOfNulls<File>(pages.size)
        val firstError = AtomicReference<Throwable?>(null)
        val cacheLease = if (persist) null else ReaderPageCache.acquire(dir.name)
        try {
        dir.mkdirs()
        if (!persist) ReaderPageCache.touch(dir)
        discardAbandonedPartials(dir)
        onUpdate(done.toList())

        val priorityKey = chapterKeyOf("tachi:${delegate.id}", chapter)
        val priorityTicket = if (persist) null else ReaderPagePriority.begin(priorityKey, startAt)
        val started = mutableSetOf<Int>()
        var attempted = 0
        var failedSoFar = 0
        var batch = 0
        val hostFailures = ConcurrentHashMap<String, Int>()

        try {
        while (started.size < pages.size) {
            // Re-evaluate at every batch, so a jump to page 10 does not
            // wait for pages 3-9 to finish before page 10 is requested.
            val chunk = prioritizedPageOrder(
                pages.size, priorityTicket?.get() ?: startAt, started,
                if (priorityTicket == null) emptyList() else ReaderPagePriority.visiblePages(priorityKey),
                if (priorityTicket == null) 1 else ReaderPagePriority.direction(priorityKey),
                if (priorityTicket == null) 1 else ReaderPagePriority.stride(priorityKey)
            ).take(PAGE_CONCURRENCY)
            if (chunk.isEmpty()) break
            started.addAll(chunk)
            val downloads = chunk.map { index ->
                async {
                    val outcome = try {
                        Result.success(downloadPage(recovery, index, dir, hostFailures))
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Result.failure<File>(error)
                    }
                    outcome.exceptionOrNull()?.let {
                        firstError.compareAndSet(null, it)
                    }
                    index to outcome.getOrNull()
                }
            }

            // The first slot in the opening batch is the initial or resume page.
            // Publish it once it is on disk if its partner is still fetching.
            // Keep callbacks on this coroutine so snapshots cannot race each other.
            val shownEarly = if (!persist && batch == 0 && downloads.size == 2) {
                val priority = select<Pair<Int, File?>?> {
                    downloads[0].onAwait { it }
                    downloads[1].onAwait { null }
                }
                if (priority != null && priority.second != null && !downloads[1].isCompleted) {
                    coroutineContext.ensureActive()
                    val (index, file) = priority
                    done[index] = file
                    onUpdate(done.toList())
                    index
                } else null
            } else null

            val results = downloads.awaitAll()
            results.forEach { (index, file) -> done[index] = file }
            attempted += results.size
            failedSoFar += results.count { (_, file) -> file == null }

            results.mapNotNull { (index, file) ->
                if (file != null) hostOf(recovery[index].imageUrl) else null
            }.toSet().forEach { hostFailures.remove(it) }

            if (shownEarly == null || results.any { (index, file) -> index != shownEarly && file != null }) {
                onUpdate(done.toList())
            }

            val dead = hostFailures.entries
                .firstOrNull { it.value >= HOST_CONNECT_FAILURE_LIMIT }
            if (dead != null) {
                val stopped = IOException(
                    "Could not connect to ${dead.key} — gave up after " +
                        "${dead.value} consecutive failures across $attempted " +
                        "of ${pages.size} pages"
                )
                if (persist) {
                    throw ChapterDownloadException(
                        failedSoFar,
                        pages.size,
                        stopped
                    )
                }
                throw stopped
            }

            batch++
            if (started.size < pages.size) {
                if (batch % CONNECTION_RECYCLE_BATCHES == 0) {
                    recycleConnections()
                }
                delay(BATCH_GAP_MS)
            }
        }

        // Retry failed reader pages once, without re-fetching successful pages.
        // Keep user-visible pages first, and leave persistent downloads alone.
        if (!persist && done.any { it == null }) {
            val retryOrder = readerFailedPageRetryOrder(
                done.map { it != null },
                priorityTicket?.get() ?: startAt,
                ReaderPagePriority.visiblePages(priorityKey),
                ReaderPagePriority.direction(priorityKey)
            )
            for (index in retryOrder) {
                if (hostFailures.values.any { it >= HOST_CONNECT_FAILURE_LIMIT }) break
                val recovered = try {
                    downloadPage(recovery, index, dir, hostFailures)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
                if (recovered != null) {
                    done[index] = recovered
                    onUpdate(done.toList())
                }
            }
        }
        } finally {
            if (priorityTicket != null) ReaderPagePriority.finish(priorityKey, priorityTicket)
        }
        } finally {
            cacheLease?.close()
            if (!persist) {
                // Whatever a preload stored for this chapter meanwhile is superseded.
                preloadedPageLists.remove(memoKey)
                // The cache just grew by a chapter; enforce the budget soon (coalesced).
                ReaderPageCache.requestPrune()
            }
        }

        if (!persist) return@coroutineScope

        val failed = done.count { it == null }
        if (pages.isNotEmpty() && failed == 0) {
            if (staging != null) {
                Downloads.markCbzComplete(context, chapter.id, stored, done.filterNotNull()) { job.ensureActive() }
            } else {
                Downloads.markComplete(context, chapter.id, pages.size)
            }
        } else {
            throw ChapterDownloadException(failed, pages.size, firstError.get())
        }
    }

    suspend fun loadPages(chapter: Chapter): List<File> {
        val job = coroutineContext
        Downloads.readerPagesOrNull(context, chapter.id) { job.ensureActive() }?.let { return it }
        val sChapter = chapter.handle as? SChapter ?: return emptyList()
        val pages = cappedPageList(sChapter)

        val dir = Downloads.cacheDirFor(context, chapter.id)
        val hostFailures = ConcurrentHashMap<String, Int>()
        val lease = ReaderPageCache.acquire(dir.name)
        try {
            dir.mkdirs()
            val fixed = PageSlots(pages)
            return pages.indices.mapNotNull { index ->
                try {
                    downloadPage(fixed, index, dir, hostFailures)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    null
                }
            }
        } finally {
            lease.close()
        }
    }

    /**
     * Fetch the page list and the first [count] images of [chapter] into the
     * reader page cache, so opening it next is immediate. Best effort: it stops
     * at the first failure and leaves the real load to report errors, which is
     * where the reader is looking. See [shouldPreloadNextChapter].
     *
     * The page list is offered to the reader only if it is usable
     * ([isMemoizablePageList]) and every leading page arrived: a failure may
     * mean the list's image URLs are already bad, and a fresh request costs
     * less than a broken chapter. It is stored last, after this preload has
     * stopped touching its pages, and never by a cancelled preload.
     */
    suspend fun preloadLeadingPages(chapter: Chapter, count: Int) {
        if (Downloads.isComplete(context, chapter.id)) return
        val sChapter = chapter.handle as? SChapter ?: return
        val key = preloadKey(chapter)
        val dir = Downloads.cacheDirFor(context, chapter.id)
        val lease = ReaderPageCache.acquire(dir.name)
        try {
            val pages = try {
                cappedPageList(sChapter)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(TAG, "Next-chapter preload could not list pages of ${chapter.id}", error)
                return
            }
            if (!isMemoizablePageList(pages, PAGE_LIST_MAX)) {
                Log.w(TAG, "Next-chapter preload got an unusable page list (${pages.size} pages) for ${chapter.id}")
                return
            }
            dir.mkdirs()
            ReaderPageCache.touch(dir)
            val fixed = PageSlots(pages)
            val hostFailures = ConcurrentHashMap<String, Int>()
            for (index in 0 until minOf(count, pages.size)) {
                try {
                    downloadPage(fixed, index, dir, hostFailures)
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (error: Exception) {
                    Log.w(TAG, "Next-chapter preload stopped at page $index of ${chapter.id}", error)
                    return
                }
            }
            coroutineContext.ensureActive()
            preloadedPageLists.put(key, pages)
        } finally {
            lease.close()
            ReaderPageCache.requestPrune()
        }
    }

    private fun preloadKey(chapter: Chapter): String = "${delegate.id}\u0000${chapter.id}"

    private suspend fun cappedPageList(sChapter: SChapter): List<TachiPage> {
        val pages = try {
            withTimeout(PAGE_LIST_TIMEOUT_MS) {
                delegate.getPageList(sChapter)
            }
        } catch (e: TimeoutCancellationException) {
            throw IOException(
                "This source took more than ${PAGE_LIST_TIMEOUT_MS / 1000}s to list " +
                    "the pages of one chapter and was given up on. The extension may be " +
                    "stuck following its own pagination."
            )
        }

        if (pages.size > PAGE_LIST_MAX) {
            throw IOException(
                "This source returned ${pages.size} pages for one chapter, past the " +
                    "$PAGE_LIST_MAX-page limit. That is almost certainly the extension " +
                    "walking the site rather than the chapter."
            )
        }
        return pages
    }

    private val httpClient: OkHttpClient?
        get() = (delegate as? HttpSource)?.client

    private fun recycleConnections() {
        runCatching { httpClient?.connectionPool?.evictAll() }
    }

    private fun hostOf(url: String?): String? =
        if (url.isNullOrBlank()) null
        else runCatching { java.net.URI(url).host }.getOrNull()

    private fun isConnectFailure(error: Throwable?): Boolean {
        var e = error
        var depth = 0
        while (e != null && depth++ < CAUSE_CHAIN_LIMIT) {
            if (e is java.net.SocketTimeoutException || e is java.net.ConnectException) {
                return true
            }
            e = e.cause
        }
        return false
    }

    /** Where [downloadPage] reads a page from: fixed, or replaceable by a refresh. */
    private open inner class PageSlots(pages: List<TachiPage>) {
        protected val live = AtomicReferenceArray<TachiPage>(pages.toTypedArray())

        operator fun get(index: Int): TachiPage = live.get(index)

        /** Replace stale page information for [index]; true if something new was installed. */
        open suspend fun refresh(index: Int): Boolean = false
    }

    /**
     * Recovery for image URLs that went stale while a page list was held: a
     * signed URL that expired between the preload and the open, or during a
     * long chapter. Two ways, both bounded:
     *
     * - A page whose image URL this app resolved through `getImageUrl` (the
     *   source lists reader pages, not images) is simply resolved again,
     *   through the source's own API.
     * - Otherwise the page list is fetched again, at most once per load, and
     *   its page installed in place of the stale one only when
     *   [pageListsAlign] proves the lists are the same pages in the same
     *   order. If not, the page fails with its original error, as before.
     *
     * Images are still fetched with `HttpSource.getImage`, so the extension's
     * own `imageRequest`, headers, cookies and interceptors (Cloudflare
     * included) apply to the retried request unchanged.
     */
    private inner class StaleUrlRecovery(
        private val chapter: Chapter,
        private val sChapter: SChapter,
        private val original: List<TachiPage>,
    ) : PageSlots(original) {
        private val listRefresh = Mutex()
        private var listRefreshed = false
        private var refreshedList: List<TachiPage>? = null

        override suspend fun refresh(index: Int): Boolean {
            // Whatever the preloader left for this chapter is older still.
            preloadedPageLists.remove(preloadKey(chapter))
            val page = live.get(index)
            if (delegate is HttpSource && page.url.isNotBlank() && resolvedImageUrls.containsKey(page)) {
                page.imageUrl = null
                return true
            }
            val fresh = listRefresh.withLock {
                if (!listRefreshed) {
                    listRefreshed = true
                    refreshedList = try {
                        cappedPageList(sChapter).takeIf { pageListsAlign(original, it) }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (error: Exception) {
                        Log.w(TAG, "Could not refresh the page list of ${chapter.id}", error)
                        null
                    }
                    if (refreshedList == null) {
                        Log.w(TAG, "Refreshed page list of ${chapter.id} does not match; not reusing it")
                    }
                }
                refreshedList
            } ?: return false
            val replacement = fresh[index]
            if (replacement === page) return false
            live.set(index, replacement)
            return true
        }
    }

    private suspend fun downloadPage(
        slots: PageSlots,
        index: Int,
        dir: File,
        hostFailures: ConcurrentHashMap<String, Int>,
    ): File = fetchWithBoundedRecovery(
        maxAttempts = PAGE_ATTEMPTS,
        fetch = { fetchPage(slots[index], dir, index) },
        isTransient = ::isTransient,
        isDeadHost = { e ->
            isConnectFailure(e) &&
                hostOf(slots[index].imageUrl)?.let { host ->
                    hostFailures.merge(host, 1, Int::plus)!! >= CONNECT_RETRY_GIVE_UP_AT
                } == true
        },
        canRefresh = { e -> e is HttpException && isStaleImageUrlStatus(e.code) },
        refresh = { slots.refresh(index) },
        beforeRetry = { attempt ->
            recycleConnections()
            delay(
                PAGE_RETRY_BASE_MS * (1L shl (attempt - 1)) +
                    Random.nextLong(PAGE_RETRY_JITTER_MS)
            )
        },
        giveUp = { e -> PageDownloadException(index, slots[index].imageUrl, e) },
    )

    private fun isTransient(e: Throwable): Boolean = when (e) {
        is HttpException -> isRetryablePageHttpStatus(e.code)
        is IOException -> true
        else -> false
    }

    private suspend fun fetchPage(page: TachiPage, dir: File, index: Int): File {
        val target = File(dir, "%04d".format(index))
        // One transfer per file: a reader and a preload asking for the same
        // page share one download, and the second finds the first's file.
        return pageTransfers.withLock(target.absolutePath) { transferPage(page, dir, index, target) }
    }

    private suspend fun transferPage(page: TachiPage, dir: File, index: Int, target: File): File {
        val http = delegate as? HttpSource

        if (target.exists()) {
            // A zero-byte file is also a failed previous download, not a cache hit.
            if (isValidPublishedPage(target)) return target
            if (!target.delete()) {
                throw IOException("Could not remove invalid cached chapter page")
            }
        }

        if (page.imageUrl.isNullOrEmpty() && http != null) {
            page.imageUrl = http.getImageUrl(page)
            resolvedImageUrls[page] = Unit
        }
        page.imageUrl = page.imageUrl?.repointFromLoopback()

        val body = if (http != null) {
            http.getImage(page).body!!
        } else {
            val url = page.imageUrl ?: error("No image url for page $index")
            val response = fallbackClient.newCall(
                Request.Builder().url(url).build()
            ).execute()
            if (!response.isSuccessful) {
                // Same contract as HttpSource.getImage: an error status is an
                // HttpException, not an error page saved and then rejected.
                response.close()
                throw HttpException(response.code)
            }
            response.body!!
        }

        // A unique temporary file per transfer, validated, then atomically
        // renamed over the target; the response is closed on every path.
        val context = coroutineContext
        return publishPageAtomically(dir, index, target, body.byteStream()) { context.ensureActive() }
    }

    /** Remove temporary page files a killed process left behind. */
    private fun discardAbandonedPartials(dir: File) {
        runCatching {
            abandonedPartials(dir, System.currentTimeMillis(), ABANDONED_PARTIAL_MS).forEach { it.delete() }
        }
    }

    private fun String.repointFromLoopback(): String {
        val url = toHttpUrlOrNull() ?: return this
        if (!url.host.isLoopback()) return this
        val base = (delegate as? HttpSource)?.baseUrl?.toHttpUrlOrNull() ?: return this
        if (base.host.isLoopback()) return this
        return url.newBuilder()
            .scheme(base.scheme)
            .host(base.host)
            .port(base.port)
            .build()
            .toString()
    }

    private fun String.isLoopback(): Boolean =
        this == "localhost" ||
            this == "::1" ||
            this == "0.0.0.0" ||
            startsWith("127.")

    private companion object {
        const val TAG = "TachiyomiPageLoader"

        /** Shared by every loader instance: the source adapter may be rebuilt between chapters. */
        val preloadedPageLists = PageListMemo<List<TachiPage>>(PRELOADED_PAGE_LIST_TTL_MS, capacity = 4)

        /** Shared too: the reader and the preloader hold different loader instances. */
        val pageTransfers = KeyedMutex()

        /**
         * Pages whose image URL this app resolved with `getImageUrl`, so a
         * stale one can be resolved again the same way. Weak and by identity
         * (Page does not override equals): it never keeps a page alive.
         */
        val resolvedImageUrls: MutableMap<TachiPage, Unit> = Collections.synchronizedMap(WeakHashMap())

        /** A temporary page file untouched this long has no writer left. */
        const val ABANDONED_PARTIAL_MS = 15L * 60 * 1000
        const val PAGE_CONCURRENCY = 2
        const val PAGE_ATTEMPTS = 3
        const val PAGE_LIST_MAX = 2000
        const val PAGE_LIST_TIMEOUT_MS = 180_000L
        const val PAGE_RETRY_BASE_MS = 750L
        const val PAGE_RETRY_JITTER_MS = 250L
        const val BATCH_GAP_MS = 200L
        const val CONNECTION_RECYCLE_BATCHES = 4
        const val HOST_CONNECT_FAILURE_LIMIT = 4
        const val CONNECT_RETRY_GIVE_UP_AT = 2
        const val CAUSE_CHAIN_LIMIT = 6
        val fallbackClient = OkHttpClient()
    }
}

/**
 * Read only the first page bytes using InputStream APIs available on Android 7+.
 * InputStream.readNBytes was introduced in Android API 33 and cannot be called
 * directly by this application's minSdk 24 users.
 */
internal fun InputStream.readPagePrefix(): ByteArray {
    val prefix = ByteArray(128)
    var total = 0
    var emptyReads = 0
    while (total < prefix.size) {
        val read = read(prefix, total, prefix.size - total)
        if (read < 0) break
        if (read == 0) {
            // Some extension-provided streams temporarily yield zero bytes.
            // Bound retries to avoid looping forever on a broken stream.
            if (++emptyReads >= 3) break
            continue
        }
        emptyReads = 0
        total += read
    }
    return prefix.copyOf(total)
}

/** Retry network/server throttling; a malformed request (HTTP 400) is not transient. */
internal fun isRetryablePageHttpStatus(code: Int): Boolean =
    code in setOf(408, 425, 429, 500, 502, 503, 504) || code in 520..524

/**
 * A 200 response can still contain a CDN block/rate-limit document instead of an image.
 * Keep only unmistakable text/error signatures: image bytes are still accepted by
 * their decoders, including extensionless AVIF/HEIF, JPEG, PNG and WebP.
 */
internal fun isObviouslyInvalidPage(prefix: ByteArray): Boolean {
    if (prefix.isEmpty()) return true
    val start = prefix.toString(Charsets.UTF_8)
        .trimStart('\uFEFF', ' ', '\t', '\r', '\n')
        .lowercase()
    if (start.isEmpty()) return true
    if (start.startsWith("{") || start.startsWith("[")) return true // JSON error payload
    if (listOf("<!doctype html", "<html", "<head", "<body", "<script", "<?xml")
            .any(start::startsWith)) return true
    return listOf(
        "access denied", "access forbidden", "forbidden", "unauthorized",
        "403 forbidden", "404 not found", "429 too many requests",
        "502 bad gateway", "503 service unavailable", "504 gateway timeout",
        "too many requests", "rate limit exceeded", "error 403",
        "error 404", "error 500", "500 internal server error",
        "520 web server returns an unknown error", "522 connection timed out",
        "524 a timeout occurred", "service unavailable", "bad gateway",
        "gateway timeout", "upstream connect error", "cloudflare",
    ).any(start::startsWith)
}


/**
 * Detect unmistakably incomplete image headers without rejecting unfamiliar
 * formats (including extensionless AVIF/HEIF and newer codec variants).
 */
internal fun isTruncatedKnownImage(prefix: ByteArray, fileSize: Long): Boolean {
    fun begins(vararg bytes: Int): Boolean =
        prefix.size >= bytes.size &&
            bytes.indices.all { prefix[it].toInt() and 0xff == bytes[it] }
    return when {
        begins(0x89, 0x50, 0x4e, 0x47) -> fileSize < 24L // PNG IHDR
        begins(0xff, 0xd8, 0xff) -> fileSize < 4L // JPEG marker
        begins(0x47, 0x49, 0x46, 0x38) -> fileSize < 10L // GIF header and dimensions
        begins(0x52, 0x49, 0x46, 0x46) &&
            prefix.size >= 12 &&
            prefix.copyOfRange(8, 12).contentEquals("WEBP".toByteArray()) -> fileSize < 16L
        prefix.size >= 8 &&
            prefix.copyOfRange(4, 8).contentEquals("ftyp".toByteArray()) -> fileSize < 12L
        else -> false
    }
}
