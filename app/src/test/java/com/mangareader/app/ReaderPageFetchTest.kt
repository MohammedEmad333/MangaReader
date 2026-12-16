package com.mangareader.app

import eu.kanade.tachiyomi.network.HttpException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files
import java.util.concurrent.atomic.AtomicInteger
import eu.kanade.tachiyomi.source.model.Page as TachiPage

class ReaderPageFetchTest {

    // --- bounded recovery ---------------------------------------------------------

    private class Wrapped(cause: Exception) : Exception(cause)

    private class Run(
        val failures: List<Exception>,
        val refreshSucceeds: Boolean = true,
        val refreshThrows: Boolean = false,
        val deadHost: Boolean = false,
    ) {
        var fetches = 0
        var refreshes = 0
        val retryAttempts = mutableListOf<Int>()

        fun execute(): Result<String> = runBlocking {
            runCatching {
                fetchWithBoundedRecovery(
                    maxAttempts = 3,
                    fetch = {
                        val failure = failures.getOrNull(fetches)
                        fetches++
                        if (failure != null) throw failure
                        "image"
                    },
                    isTransient = { e ->
                        when (e) {
                            is HttpException -> isRetryablePageHttpStatus(e.code)
                            is IOException -> true
                            else -> false
                        }
                    },
                    isDeadHost = { deadHost },
                    canRefresh = { e -> e is HttpException && isStaleImageUrlStatus(e.code) },
                    refresh = {
                        refreshes++
                        if (refreshThrows) throw IOException("page list request failed")
                        refreshSucceeds
                    },
                    beforeRetry = { attempt -> retryAttempts += attempt },
                    giveUp = ::Wrapped,
                )
            }
        }
    }

    private fun http(code: Int) = HttpException(code)

    private fun Result<String>.failureCode(): Int? =
        ((exceptionOrNull() as? Wrapped)?.cause as? HttpException)?.code

    @Test fun aValidUrlIsFetchedOnce() {
        val run = Run(emptyList())
        assertEquals("image", run.execute().getOrThrow())
        assertEquals(1, run.fetches)
        assertEquals(0, run.refreshes)
    }

    @Test fun anExpiredSignedUrlIsRefreshedOnceAndRetried() {
        val run = Run(listOf(http(403)))
        assertEquals("image", run.execute().getOrThrow())
        assertEquals(2, run.fetches)
        assertEquals(1, run.refreshes)
        assertEquals("a refresh retry spends no transient attempt and no backoff", emptyList<Int>(), run.retryAttempts)
    }

    @Test fun http410IsTreatedAsAStaleUrlToo() {
        val run = Run(listOf(http(410)))
        assertEquals("image", run.execute().getOrThrow())
        assertEquals(1, run.refreshes)
    }

    @Test fun aRefreshThatFindsNothingNewReportsTheOriginal403() {
        val run = Run(listOf(http(403)), refreshSucceeds = false)
        val result = run.execute()
        assertEquals(403, result.failureCode())
        assertEquals(1, run.fetches)
        assertEquals(1, run.refreshes)
    }

    @Test fun aRefreshThatFailsReportsTheOriginal403() {
        val run = Run(listOf(http(403)), refreshThrows = true)
        assertEquals(403, run.execute().failureCode())
        assertEquals(1, run.fetches)
    }

    @Test fun aPersistent403IsNotALoop() {
        // Hotlink protection or a Cloudflare block: refreshing does not help.
        val run = Run(List(50) { http(403) })
        assertEquals(403, run.execute().failureCode())
        assertEquals("one original try plus one after the refresh", 2, run.fetches)
        assertEquals(1, run.refreshes)
    }

    @Test fun http401IsAuthenticationAndNeitherRefreshedNorRetried() {
        val run = Run(List(5) { http(401) })
        assertEquals(401, run.execute().failureCode())
        assertEquals(1, run.fetches)
        assertEquals(0, run.refreshes)
    }

    @Test fun http404IsNeitherRefreshedNorRetried() {
        val run = Run(List(5) { http(404) })
        assertEquals(404, run.execute().failureCode())
        assertEquals(1, run.fetches)
        assertEquals(0, run.refreshes)
    }

    @Test fun http400IsNeverRetried() {
        // The CDN-tuned policy: 400 means the request shape was refused.
        val run = Run(List(5) { http(400) })
        assertEquals(400, run.execute().failureCode())
        assertEquals(1, run.fetches)
        assertEquals(0, run.refreshes)
    }

    @Test fun throttlingAndServerErrorsKeepTheirThreeAttemptsWithBackoff() {
        for (code in listOf(429, 500, 503)) {
            val run = Run(List(5) { http(code) })
            assertEquals(code, run.execute().failureCode())
            assertEquals("HTTP $code", 3, run.fetches)
            assertEquals(0, run.refreshes)
            assertEquals(listOf(1, 2), run.retryAttempts)
        }
    }

    @Test fun aTransientFailureThenSuccessRecovers() {
        val run = Run(listOf(http(503), IOException("reset")))
        assertEquals("image", run.execute().getOrThrow())
        assertEquals(3, run.fetches)
    }

    @Test fun aRefreshDoesNotResetTheTransientBudget() {
        val run = Run(listOf(http(403), http(503), http(503), http(503), http(503)))
        assertEquals(503, run.execute().failureCode())
        assertEquals(4, run.fetches) // 403, refresh, then 503 x3
        assertEquals(1, run.refreshes)
    }

    @Test fun aSecondStaleResponseAfterARefreshIsNotRefreshedAgain() {
        val run = Run(listOf(http(503), http(403), http(403)))
        assertEquals(403, run.execute().failureCode())
        assertEquals(1, run.refreshes)
        assertEquals(3, run.fetches)
    }

    @Test fun aDeadHostStopsAtTheFirstFailure() {
        val run = Run(List(5) { IOException("timeout") }, deadHost = true)
        assertTrue(run.execute().exceptionOrNull() is Wrapped)
        assertEquals(1, run.fetches)
    }

    @Test fun cancellationIsNeverRetriedOrWrapped() {
        var fetches = 0
        val result = runBlocking {
            runCatching {
                fetchWithBoundedRecovery(
                    maxAttempts = 3,
                    fetch = { fetches++; throw CancellationException("closed") },
                    isTransient = { true },
                    isDeadHost = { false },
                    canRefresh = { true },
                    refresh = { true },
                    beforeRetry = {},
                    giveUp = ::Wrapped,
                )
            }
        }
        assertTrue(result.exceptionOrNull() is CancellationException)
        assertEquals(1, fetches)
    }

    @Test fun onlyForbiddenAndGoneAreStaleUrlStatuses() {
        val stale = (100..599).filter(::isStaleImageUrlStatus)
        assertEquals(listOf(403, 410), stale)
    }

    // --- page identity -------------------------------------------------------------

    private fun page(index: Int, url: String = "", imageUrl: String? = null) = TachiPage(index, url, imageUrl)

    @Test fun imageIdentityIgnoresHostAndSignature() {
        assertEquals("p01.webp", imageIdentity("https://node-a.cdn.example/data/abc/p01.webp?sig=1&exp=2"))
        assertEquals(
            imageIdentity("https://node-a.cdn.example/token1/data/abc/p01.webp?sig=1"),
            imageIdentity("https://node-b.cdn.example/token2/data/abc/p01.webp?sig=9"),
        )
        assertNull(imageIdentity(null))
        assertNull(imageIdentity(""))
        assertNull(imageIdentity("not a url"))
        assertNull(imageIdentity("https://cdn.example/"))
    }

    @Test fun listsWithTheSamePageUrlsAlign() {
        val old = List(3) { page(it, url = "/read/$it", imageUrl = "https://a/$it.jpg?sig=old") }
        val fresh = List(3) { page(it, url = "/read/$it", imageUrl = null) }
        assertTrue(pageListsAlign(old, fresh))
    }

    @Test fun reorderedPageUrlsDoNotAlign() {
        val old = List(3) { page(it, url = "/read/$it") }
        val fresh = listOf(page(0, "/read/0"), page(1, "/read/2"), page(2, "/read/1"))
        assertFalse(pageListsAlign(old, fresh))
    }

    @Test fun aChangedPageCountNeverAligns() {
        val old = List(3) { page(it, url = "/read/$it") }
        assertFalse(pageListsAlign(old, List(4) { page(it, url = "/read/$it") }))
        assertFalse(pageListsAlign(old, old.take(2)))
        assertFalse(pageListsAlign(emptyList(), emptyList()))
    }

    @Test fun directImageListsAlignByFileNameAcrossNewSignatures() {
        val old = List(3) { page(it, imageUrl = "https://cdn.example/c/$it.jpg?Expires=1&Signature=old") }
        val fresh = List(3) { page(it, imageUrl = "https://edge.cdn.example/c/$it.jpg?Expires=9&Signature=new") }
        assertTrue(pageListsAlign(old, fresh))
    }

    @Test fun reorderedDirectImagesDoNotAlign() {
        val old = List(3) { page(it, imageUrl = "https://cdn.example/c/$it.jpg") }
        val fresh = listOf(2, 1, 0).mapIndexed { i, n -> page(i, imageUrl = "https://cdn.example/c/$n.jpg") }
        assertFalse(pageListsAlign(old, fresh))
    }

    @Test fun pagesThatCannotBeToldApartNeverAlign() {
        // Every image is "image.php?id=N": order cannot be proven, so no reuse.
        val old = List(3) { page(it, imageUrl = "https://site.example/image.php?id=$it") }
        assertFalse(pageListsAlign(old, old.map { page(it.index, imageUrl = it.imageUrl) }))
        // Shared page URLs (the chapter URL on every page) prove nothing either.
        val shared = List(3) { page(it, url = "/chapter/1", imageUrl = "https://site.example/image.php?id=$it") }
        assertFalse(pageListsAlign(shared, shared.map { page(it.index, it.url, it.imageUrl) }))
    }

    @Test fun nullEntriesNeverAlign() {
        val old = List(2) { page(it, url = "/read/$it") }
        assertFalse(pageListsAlign(old, listOf(page(0, "/read/0"), null)))
    }

    // --- per-page transfer lock -------------------------------------------------------

    @Test fun transfersOfOneFileAreSerializedAndOthersAreNot() = runBlocking {
        val locks = KeyedMutex()
        val inside = AtomicInteger()
        val maxInside = AtomicInteger()
        val sameKey = (0 until 6).map {
            async(Dispatchers.Default) {
                locks.withLock("page-0") {
                    maxInside.accumulateAndGet(inside.incrementAndGet(), ::maxOf)
                    delay(5)
                    inside.decrementAndGet()
                }
            }
        }
        sameKey.awaitAll()
        assertEquals(1, maxInside.get())

        val gate = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.Default) { locks.withLock("page-1") { gate.await() } }
        withTimeout(2_000) { locks.withLock("page-2") { } } // not blocked by page-1
        gate.complete(Unit)
        holder.join()
        assertEquals("entries are dropped when unused", 0, locks.activeKeys)
    }

    @Test fun aWaiterCancelledBeforeItsTurnLeavesNoEntryBehind() = runBlocking {
        val locks = KeyedMutex()
        val gate = CompletableDeferred<Unit>()
        val holder = launch(Dispatchers.Default) { locks.withLock("p") { gate.await() } }
        while (locks.activeKeys == 0) yield()
        val waiter = launch(Dispatchers.Default) { locks.withLock("p") { fail("must not run") } }
        delay(20)
        waiter.cancel()
        waiter.join()
        gate.complete(Unit)
        holder.join()
        assertEquals(0, locks.activeKeys)
    }

    @Test fun anExceptionReleasesTheLock() = runBlocking {
        val locks = KeyedMutex()
        runCatching { locks.withLock("p") { throw IOException("boom") } }
        withTimeout(1_000) { locks.withLock("p") { } }
        assertEquals(0, locks.activeKeys)
    }

    // --- atomic publication ---------------------------------------------------------

    private lateinit var dir: File

    @Before fun setUp() {
        dir = Files.createTempDirectory("page-publish").toFile()
    }

    @After fun tearDown() {
        dir.deleteRecursively()
    }

    private fun png(fill: Int, size: Int = 4_096): ByteArray =
        byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) + ByteArray(size) { fill.toByte() }

    private class TrackedStream(bytes: ByteArray) : InputStream() {
        private val inner = ByteArrayInputStream(bytes)
        var closed = false
        override fun read(): Int = inner.read()
        override fun read(b: ByteArray, off: Int, len: Int): Int = inner.read(b, off, len)
        override fun close() {
            closed = true
        }
    }

    private fun leftovers() = dir.listFiles()!!.filter { it.name.endsWith(".part") }

    @Test fun aValidImageIsPublishedAndTheResponseClosed() {
        val target = File(dir, "0000")
        val body = TrackedStream(png(1))
        assertSame(target, publishPageAtomically(dir, 0, target, body))
        assertArrayEquals(png(1), target.readBytes())
        assertTrue(body.closed)
        assertEquals(emptyList<File>(), leftovers())
    }

    @Test fun anErrorPageIsRejectedWithoutLeavingATemporaryFile() {
        val target = File(dir, "0000")
        val body = TrackedStream("<html><body>403 Forbidden</body></html>".toByteArray())
        assertTrue(runCatching { publishPageAtomically(dir, 0, target, body) }.exceptionOrNull() is IOException)
        assertFalse(target.exists())
        assertTrue(body.closed)
        assertEquals(emptyList<File>(), leftovers())
    }

    @Test fun anInvalidResponseNeverDestroysAnExistingValidPage() {
        val target = File(dir, "0000").apply { writeBytes(png(7)) }
        runCatching { publishPageAtomically(dir, 0, target, TrackedStream("{\"error\":1}".toByteArray())) }
        assertArrayEquals(png(7), target.readBytes())
    }

    @Test fun aTemporaryFileThatCannotBeCreatedStillClosesTheResponse() {
        val notADir = File(dir, "gone").apply { writeText("a file where the folder should be") }
        val body = TrackedStream(png(1))
        val error = runCatching { publishPageAtomically(notADir, 0, File(notADir, "0000"), body) }.exceptionOrNull()
        assertTrue("expected IOException, got $error", error is IOException)
        assertTrue(body.closed)
    }

    @Test fun aCancelledTransferLeavesNeitherTargetNorTemporaryFile() {
        val target = File(dir, "0000")
        val body = TrackedStream(png(1, size = 200_000))
        var chunks = 0
        val error = runCatching {
            publishPageAtomically(dir, 0, target, body) {
                if (++chunks == 3) throw CancellationException("reader closed")
            }
        }.exceptionOrNull()
        assertTrue(error is CancellationException)
        assertEquals("stopped promptly, not after the whole body", 3, chunks)
        assertFalse(target.exists())
        assertTrue(body.closed)
        assertEquals(emptyList<File>(), leftovers())
    }

    @Test fun aReadFailureMidTransferLeavesNoTemporaryFile() {
        val target = File(dir, "0000")
        val failing = object : InputStream() {
            var served = 0
            override fun read(): Int = throw IOException("connection reset")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (served++ > 1) throw IOException("connection reset")
                b.fill(0x41, off, off + len)
                return len
            }
        }
        assertTrue(runCatching { publishPageAtomically(dir, 0, target, failing) }.exceptionOrNull() is IOException)
        assertFalse(target.exists())
        assertEquals(emptyList<File>(), leftovers())
    }

    @Test fun concurrentWritersOfOnePageNeverProduceACorruptFile() {
        val target = File(dir, "0000")
        val images = (1..8).map { png(it, size = 64 * 1024) }
        repeat(20) {
            target.delete()
            val threads = images.map { bytes ->
                Thread { publishPageAtomically(dir, 0, target, ByteArrayInputStream(bytes)) }
            }
            threads.forEach(Thread::start)
            threads.forEach(Thread::join)
            val published = target.readBytes()
            assertTrue("published file must be exactly one writer's image", images.any { it.contentEquals(published) })
        }
        assertEquals(emptyList<File>(), leftovers())
    }

    @Test fun aReaderAndAPreloadAskingForOnePageDownloadItOnce() = runBlocking {
        // The loader's fetchPage contract: lock the destination, reuse a valid
        // file, otherwise download and publish.
        val locks = KeyedMutex()
        val target = File(dir, "0003")
        val downloads = AtomicInteger()
        suspend fun fetch(): File = locks.withLock(target.absolutePath) {
            if (isValidPublishedPage(target)) return@withLock target
            downloads.incrementAndGet()
            delay(20)
            publishPageAtomically(dir, 3, target, ByteArrayInputStream(png(3)))
        }
        val results = listOf(async(Dispatchers.Default) { fetch() }, async(Dispatchers.Default) { fetch() }).awaitAll()
        assertEquals(1, downloads.get())
        assertEquals(results[0], results[1])
        assertArrayEquals(png(3), target.readBytes())
    }

    @Test fun validityRejectsEmptyTruncatedAndErrorFiles() {
        assertFalse(isValidPublishedPage(File(dir, "missing")))
        assertFalse(isValidPublishedPage(File(dir, "empty").apply { writeBytes(ByteArray(0)) }))
        assertFalse(isValidPublishedPage(File(dir, "html").apply { writeText("<!doctype html>") }))
        assertFalse(isValidPublishedPage(File(dir, "png-header-only").apply { writeBytes(png(0, size = 0)) }))
        assertTrue(isValidPublishedPage(File(dir, "ok").apply { writeBytes(png(1)) }))
    }

    // --- abandoned temporary files ----------------------------------------------------

    @Test fun onlyOldTemporaryPageFilesAreAbandoned() {
        val now = 10_000_000L
        fun make(name: String, age: Long) = File(dir, name).apply { writeText("x"); setLastModified(now - age) }
        val oldLegacy = make("0001.part", 20 * 60_000)
        val oldUnique = make("0002.8812345.part", 20 * 60_000)
        make("0003.991.part", 60_000) // being written right now
        make("0004", 20 * 60_000) // a real page
        make("notes.part", 20 * 60_000) // not ours
        make(".complete", 20 * 60_000)
        val abandoned = abandonedPartials(dir, now, staleAfterMs = 15 * 60_000).toSet()
        assertEquals(setOf(oldLegacy, oldUnique), abandoned)
    }

    @Test fun uniqueTemporaryNamesAreNeverMistakenForStoredPages() {
        val partial = File.createTempFile("0007.", ".part", dir).apply { writeBytes(png(1)) }
        assertFalse(isStoredChapterPage(partial))
        assertFalse(isIndexedUnreadableChapterPage(partial))
    }
}
