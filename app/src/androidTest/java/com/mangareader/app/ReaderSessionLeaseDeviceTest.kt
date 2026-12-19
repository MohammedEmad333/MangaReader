package com.mangareader.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.Collections
import java.util.UUID

/**
 * ReaderSessionState's ownership of page-cache leases and of the next-chapter
 * preload, with a fake source: what is protected while open, what is handed
 * over on a chapter change, and that closing releases everything.
 */
@RunWith(AndroidJUnit4::class)
class ReaderSessionLeaseDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val prefix = "lease-devtest-" + UUID.randomUUID()
    private val chapters = List(3) { Chapter(id = "$prefix-$it", name = "Chapter $it") }
    private val page = File(context.cacheDir, "$prefix.png").apply {
        writeBytes(byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) + ByteArray(64))
    }

    private class FakeSource(private val page: File) : Source {
        override val id = "lease-devtest-source"
        override val name = "Lease device test"
        val preloaded: MutableList<String> = Collections.synchronizedList(mutableListOf())
        @Volatile var gate: CompletableDeferred<Unit>? = null
        @Volatile var preloadGate: CompletableDeferred<Unit>? = null
        override suspend fun listSeries(): List<Series> = emptyList()
        override suspend fun listChapters(series: Series): List<Chapter> = emptyList()
        override suspend fun loadPages(chapter: Chapter): List<File> {
            gate?.await()
            return listOf(page, page)
        }
        override suspend fun preloadChapter(chapter: Chapter) {
            preloaded += chapter.id
            preloadGate?.await()
        }
    }

    @After fun tearDown() {
        scope.cancel()
        page.delete()
    }

    private fun count(index: Int) = ReaderPageCache.leases.count(ReaderPageCache.keyFor(chapters[index].id))

    private fun main(block: () -> Unit) = runBlocking { withContext(Dispatchers.Main) { block() } }

    private fun ReaderSessionState.openAndWait(source: Source, index: Int) {
        main {
            open(context, scope, source, "$prefix-series", chapters, index, {}, {}, {})
        }
        awaitLoaded()
    }

    private fun ReaderSessionState.awaitLoaded() = runBlocking {
        withTimeout(5_000) {
            while (withContext(Dispatchers.Main) { loading || pages.isEmpty() }) delay(10)
        }
    }

    @Test fun theOpenChapterIsLeasedUntilAnotherOpensOrTheReaderCloses() {
        val session = ReaderSessionState()
        val source = FakeSource(page)
        session.openAndWait(source, 0)
        assertEquals(1, count(0))

        session.openAndWait(source, 1)
        assertEquals("the previous chapter is released", 0, count(0))
        assertEquals(1, count(1))

        session.openAndWait(source, 1) // reopening the same chapter
        assertEquals("never doubled, never dropped", 1, count(1))

        main { session.close() }
        assertEquals(0, count(1))
        main { session.close() } // closing twice is harmless
        assertEquals(0, count(1))
    }

    @Test fun thePreloadedChapterIsLeasedAndHandedOverWhenOpened() {
        val session = ReaderSessionState()
        val source = FakeSource(page)
        session.openAndWait(source, 0)

        main { session.preloadNext(scope, chapters[0].id) }
        runBlocking { withTimeout(5_000) { while (source.preloaded.isEmpty()) delay(10) } }
        assertEquals(listOf(chapters[1].id), source.preloaded.toList())
        assertEquals(1, count(1))

        main { session.preloadNext(scope, chapters[0].id) }
        runBlocking { delay(100) }
        assertEquals("at most once per opened chapter", 1, source.preloaded.size)

        session.openAndWait(source, 1)
        assertEquals(0, count(0))
        assertEquals("the preload lease is replaced by the chapter lease, not added to", 1, count(1))

        main { session.close() }
        assertEquals(0, count(1))
        assertEquals(0, count(2))
    }

    @Test fun aLateOrMisdirectedPreloadRequestIsIgnored() {
        val session = ReaderSessionState()
        val source = FakeSource(page)
        session.openAndWait(source, 0)
        main { session.preloadNext(scope, chapters[2].id) } // not the chapter on screen
        runBlocking { delay(100) }
        assertTrue(source.preloaded.isEmpty())
        assertEquals(0, count(1))

        // While a chapter is still loading, no preload either.
        source.gate = CompletableDeferred()
        main { session.open(context, scope, source, "$prefix-series", chapters, 1, {}, {}, {}) }
        runBlocking { withTimeout(5_000) { while (!withContext(Dispatchers.Main) { session.loading }) delay(10) } }
        main { session.preloadNext(scope, chapters[1].id) }
        runBlocking { delay(100) }
        assertTrue(source.preloaded.isEmpty())
        source.gate!!.complete(Unit)
        session.awaitLoaded()
        main { session.close() }
    }

    @Test fun closingCancelsARunningPreloadAndReleasesItsLease() {
        val session = ReaderSessionState()
        val source = FakeSource(page).apply { preloadGate = CompletableDeferred() }
        session.openAndWait(source, 0)
        main { session.preloadNext(scope, chapters[0].id) }
        runBlocking { withTimeout(5_000) { while (source.preloaded.isEmpty()) delay(10) } }
        assertEquals(1, count(1))
        main { session.close() }
        assertEquals(0, count(0))
        assertEquals(0, count(1))
        assertFalse(source.preloadGate!!.isCompleted)
    }
}
