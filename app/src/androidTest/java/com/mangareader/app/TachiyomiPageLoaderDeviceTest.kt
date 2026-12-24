package com.mangareader.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.network.HttpException
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.online.HttpSource
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

/**
 * TachiyomiPageLoader end to end against a deterministic fake extension: no
 * network, no installed extensions. Covers cache leases, the preload memo,
 * stale signed-URL recovery and same-page transfer sharing.
 */
@RunWith(AndroidJUnit4::class)
class TachiyomiPageLoaderDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val chapters = mutableListOf<Chapter>()

    @After fun cleanUp() {
        chapters.forEach { Downloads.cacheDirFor(context, it.id).deleteRecursively() }
    }

    private fun chapter(): Chapter {
        val handle = SChapter.create().apply {
            url = "/chapter/" + UUID.randomUUID()
            name = "Device test chapter"
        }
        return Chapter(id = "devtest-" + UUID.randomUUID(), name = "Device test", handle = handle)
            .also { chapters += it }
    }

    private fun png(index: Int) =
        byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) + ByteArray(256) { index.toByte() }

    /** A fake extension. Every image goes through its own getImage, like a real one. */
    private class FakeSource : HttpSource() {
        override val name = "Device fake"
        override val lang = "en"
        override val baseUrl = "https://fake.invalid"
        override val supportsLatest = false
        override val client: OkHttpClient = OkHttpClient()

        @Volatile var pageList: (call: Int) -> List<Page> = { emptyList() }
        @Volatile var image: (url: String) -> Int = { 200 }
        val pageListCalls = AtomicInteger()
        val imageUrlCalls = AtomicInteger()
        val imageRequests: MutableList<String> = Collections.synchronizedList(mutableListOf())
        val imageDelayMs = AtomicInteger(0)
        var onImage: () -> Unit = {}
        var beforeImage: suspend (Int) -> Unit = {}
        var imageBytes: (Int) -> ByteArray = { index ->
            byteArrayOf(0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) +
                ByteArray(256) { index.toByte() }
        }

        override suspend fun getPageList(chapter: SChapter): List<Page> = pageList(pageListCalls.incrementAndGet())

        override suspend fun getImageUrl(page: Page): String =
            "https://img.fake.invalid/two-step/${page.index}.png?sig=${imageUrlCalls.incrementAndGet()}"

        override suspend fun getImage(page: Page): Response {
            val url = page.imageUrl!!
            imageRequests += url
            onImage()
            val index = url.substringAfterLast('/').substringBefore('.').toInt()
            beforeImage(index)
            delay(imageDelayMs.get().toLong())
            val code = image(url)
            if (code != 200) throw HttpException(code)
            val request = Request.Builder().url(url).header("Referer", baseUrl).build()
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(imageBytes(index).toResponseBody())
                .build()
        }

        private fun no(): Nothing = throw UnsupportedOperationException()
        override fun popularMangaRequest(page: Int): Request = no()
        override fun popularMangaParse(response: Response): MangasPage = no()
        override fun searchMangaRequest(page: Int, query: String, filters: eu.kanade.tachiyomi.source.model.FilterList): Request = no()
        override fun searchMangaParse(response: Response): MangasPage = no()
        override fun latestUpdatesRequest(page: Int): Request = no()
        override fun latestUpdatesParse(response: Response): MangasPage = no()
        override fun mangaDetailsParse(response: Response): SManga = no()
        override fun chapterListParse(response: Response): List<SChapter> = no()
        override fun chapterPageParse(response: Response): SChapter = no()
        override fun pageListParse(response: Response): List<Page> = no()
        override fun imageUrlParse(response: Response): String = no()
    }

    private fun direct(count: Int, generation: Int) =
        List(count) { Page(it, "", "https://img.fake.invalid/c/$it.png?sig=$generation") }

    private fun twoStep(count: Int) = List(count) { Page(it, "https://fake.invalid/read/$it", null) }

    private fun load(loader: TachiyomiPageLoader, chapter: Chapter, onUpdate: (List<File?>) -> Unit = {}): List<File?> {
        var last: List<File?> = emptyList()
        runBlocking {
            loader.loadPagesProgressively(chapter, persist = false, startAt = 0) {
                last = it
                onUpdate(it)
            }
        }
        return last
    }

    private fun key(chapter: Chapter) = ReaderPageCache.keyFor(chapter.id)

    private fun pageColor(index: Int): Int = 0xff000000.toInt() or index

    private fun decodablePng(index: Int): ByteArray = ByteArrayOutputStream().use { stream ->
        val pixel = Bitmap.createBitmap(1, 1, Bitmap.Config.ARGB_8888)
        try {
            pixel.eraseColor(pageColor(index))
            check(pixel.compress(Bitmap.CompressFormat.PNG, 100, stream))
            stream.toByteArray()
        } finally {
            pixel.recycle()
        }
    }

    private fun assertPageImage(index: Int, file: File?) {
        val pixel = checkNotNull(BitmapFactory.decodeFile(checkNotNull(file).absolutePath))
        try {
            assertEquals("image in slot $index", pageColor(index), pixel.getPixel(0, 0))
        } finally {
            pixel.recycle()
        }
    }

    @Test fun openingPageArrivesBeforeItsBatchPartner() = assertOpeningPageArrivesEarly(startAt = 0)

    @Test fun resumedPageArrivesBeforeItsBatchPartner() = assertOpeningPageArrivesEarly(startAt = 2)

    private fun assertOpeningPageArrivesEarly(startAt: Int) = runBlocking {
        val siblingEntered = CompletableDeferred<Unit>()
        val releaseSibling = CompletableDeferred<Unit>()
        val earlyUpdate = CompletableDeferred<List<File?>>()
        val source = FakeSource().apply {
            pageList = { direct(4, 1) }
            imageBytes = ::decodablePng
            beforeImage = { index ->
                if (index == startAt + 1) {
                    siblingEntered.complete(Unit)
                    releaseSibling.await()
                }
            }
        }
        val snapshots = mutableListOf<List<File?>>()
        val loader = TachiyomiPageLoader(source, context)
        val load = async {
            loader.loadPagesProgressively(chapter(), persist = false, startAt = startAt) { pages ->
                snapshots += pages
                if (pages[startAt] != null) earlyUpdate.complete(pages)
            }
        }
        val early = withTimeout(5_000) {
            siblingEntered.await()
            earlyUpdate.await()
        }
        assertEquals(4, early.size)
        assertEquals(listOf(startAt), early.indices.filter { early[it] != null })
        assertPageImage(startAt, early[startAt])
        assertEquals(2, source.imageRequests.size)
        assertTrue("load must still be waiting for the sibling", load.isActive)
        releaseSibling.complete(Unit)
        load.await()

        assertEquals(listOf(0, 1, 2, 4), snapshots.map { pages -> pages.count { it != null } })
        snapshots.last().forEachIndexed(::assertPageImage)
        assertEquals((0..3).toList(), source.imageRequests.map { it.substringAfterLast('/').substringBefore('.').toInt() }.sorted())
        assertEquals(1, source.pageListCalls.get())
    }

    @Test fun cancellingAfterTheEarlyUpdateDoesNotDeliverAnotherSnapshot() = runBlocking {
        val siblingEntered = CompletableDeferred<Unit>()
        val releaseSibling = CompletableDeferred<Unit>()
        val earlyUpdate = CompletableDeferred<Unit>()
        val source = FakeSource().apply {
            pageList = { direct(2, 1) }
            beforeImage = { index ->
                if (index == 1) {
                    siblingEntered.complete(Unit)
                    releaseSibling.await()
                }
            }
        }
        val snapshots = mutableListOf<List<File?>>()
        val chapter = chapter()
        val load = async {
            TachiyomiPageLoader(source, context).loadPagesProgressively(chapter, false, 0) { pages ->
                snapshots += pages
                if (pages[0] != null) earlyUpdate.complete(Unit)
            }
        }
        withTimeout(5_000) {
            siblingEntered.await()
            earlyUpdate.await()
            load.cancelAndJoin()
        }
        releaseSibling.complete(Unit)
        assertEquals(listOf(0, 1), snapshots.map { pages -> pages.count { it != null } })
        assertNull(snapshots.last()[1])
        assertEquals(0, ReaderPageCache.leases.count(key(chapter)))
    }

    @Test fun aFailedBatchPartnerKeepsItsRetryWithoutRepeatingTheEarlySnapshot() = runBlocking {
        val earlyUpdate = CompletableDeferred<Unit>()
        val source = FakeSource().apply {
            pageList = { direct(2, 1) }
            beforeImage = { index -> if (index == 1) earlyUpdate.await() }
            image = { url -> if ("/c/1.png" in url) 404 else 200 }
        }
        val snapshots = mutableListOf<List<File?>>()
        withTimeout(5_000) {
            TachiyomiPageLoader(source, context).loadPagesProgressively(chapter(), false, 0) { pages ->
                snapshots += pages
                if (pages[0] != null) earlyUpdate.complete(Unit)
            }
        }
        assertEquals(listOf(0, 1), snapshots.map { pages -> pages.count { it != null } })
        assertNull(snapshots.last()[1])
        assertEquals(2, source.imageRequests.count { "/c/1.png" in it })
        assertEquals(1, source.imageRequests.count { "/c/0.png" in it })
    }

    @Test fun aReaderLoadHoldsItsCacheLeaseOnlyWhileItRuns() {
        val source = FakeSource().apply { pageList = { direct(3, 1) } }
        val chapter = chapter()
        val seen = mutableListOf<Int>()
        val pages = load(TachiyomiPageLoader(source, context), chapter) {
            seen += ReaderPageCache.leases.count(key(chapter))
        }
        assertTrue(seen.isNotEmpty() && seen.all { it >= 1 })
        assertEquals(0, ReaderPageCache.leases.count(key(chapter)))
        pages.forEachIndexed { i, file -> assertArrayEquals(png(i), file!!.readBytes()) }
    }

    @Test fun anExpiredSignedUrlIsRecoveredFromARefreshedPageList() {
        val source = FakeSource().apply {
            pageList = { call -> direct(4, generation = call) }
            // Page 2's first signature has expired; the refreshed one works.
            image = { url -> if ("/c/2.png?sig=1" in url) 403 else 200 }
        }
        val chapter = chapter()
        val pages = load(TachiyomiPageLoader(source, context), chapter)
        assertEquals(2, source.pageListCalls.get())
        pages.forEachIndexed { i, file -> assertArrayEquals("page $i", png(i), file!!.readBytes()) }
        assertTrue(source.imageRequests.any { it.endsWith("/c/2.png?sig=2") })
    }

    @Test fun aTwoStepPageIsRecoveredThroughTheSourcesOwnGetImageUrl() {
        val source = FakeSource().apply {
            pageList = { twoStep(3) }
            var expired: String? = null
            image = { url ->
                if (expired == null && "/two-step/1.png" in url) { expired = url; 403 } else 200
            }
        }
        val pages = load(TachiyomiPageLoader(source, context), chapter())
        assertEquals("no page-list refresh needed", 1, source.pageListCalls.get())
        assertEquals("one extra resolution for the expired page", 4, source.imageUrlCalls.get())
        pages.forEachIndexed { i, file -> assertArrayEquals(png(i), file!!.readBytes()) }
    }

    @Test fun aReorderedRefreshIsNeverReusedByIndex() {
        val source = FakeSource().apply {
            pageList = { call -> if (call == 1) direct(3, 1) else direct(3, 2).reversed().mapIndexed { i, p -> Page(i, "", p.imageUrl) } }
            image = { url -> if ("sig=1" in url && "/c/1.png" in url) 403 else 200 }
        }
        val pages = load(TachiyomiPageLoader(source, context), chapter())
        assertEquals(2, source.pageListCalls.get())
        assertNull("misaligned list: the page fails rather than showing another image", pages[1])
        assertArrayEquals(png(0), pages[0]!!.readBytes())
        assertArrayEquals(png(2), pages[2]!!.readBytes())
    }

    @Test fun aPersistent403IsBoundedToOneRefreshPerLoad() {
        val source = FakeSource().apply {
            pageList = { call -> direct(3, call) }
            image = { 403 }
        }
        val pages = load(TachiyomiPageLoader(source, context), chapter())
        assertTrue(pages.all { it == null })
        assertEquals("the page list is refreshed once for the whole load", 2, source.pageListCalls.get())
        // Per page: the first try and one retry after the refresh. The reader's
        // single failed-page retry pass then tries once more; that page was
        // already refreshed, so it is not refreshed again.
        assertEquals(3 * 2 + 3, source.imageRequests.size)
    }

    @Test fun http404And401AreNotRetried() {
        for (code in listOf(404, 401)) {
            val source = FakeSource().apply {
                pageList = { direct(2, 1) }
                image = { url -> if ("/c/1.png" in url) code else 200 }
            }
            val pages = load(TachiyomiPageLoader(source, context), chapter())
            assertNull(pages[1])
            assertEquals("HTTP $code: once, plus the reader's one retry pass", 2,
                source.imageRequests.count { "/c/1.png" in it })
            assertEquals(1, source.pageListCalls.get())
        }
    }

    @Test fun anEmptyPreloadIsNotMemoizedAndTheReaderAsksAgain() {
        val source = FakeSource().apply { pageList = { call -> if (call == 1) emptyList() else direct(2, call) } }
        val chapter = chapter()
        val loader = TachiyomiPageLoader(source, context)
        runBlocking { loader.preloadLeadingPages(chapter, PRELOAD_PAGE_COUNT) }
        val pages = load(loader, chapter)
        assertEquals(2, source.pageListCalls.get())
        assertEquals(2, pages.size)
        assertTrue(pages.all { it != null })
    }

    @Test fun aSuccessfulPreloadIsUsedOnceAndItsPagesAreReused() {
        val source = FakeSource().apply { pageList = { call -> direct(5, call) } }
        val chapter = chapter()
        val leaseDuringPreload = AtomicInteger(-1)
        source.onImage = { leaseDuringPreload.compareAndSet(-1, ReaderPageCache.leases.count(key(chapter))) }
        runBlocking { TachiyomiPageLoader(source, context).preloadLeadingPages(chapter, PRELOAD_PAGE_COUNT) }
        assertTrue("the preload holds a lease while it writes", leaseDuringPreload.get() >= 1)
        assertEquals("and releases it", 0, ReaderPageCache.leases.count(key(chapter)))
        assertEquals(3, source.imageRequests.size)

        // A different loader instance, as after the adapter is rebuilt.
        val pages = load(TachiyomiPageLoader(source, context), chapter)
        assertEquals("memoized list used", 1, source.pageListCalls.get())
        assertEquals("only the two pages the preload did not fetch", 5, source.imageRequests.size)
        pages.forEachIndexed { i, file -> assertArrayEquals(png(i), file!!.readBytes()) }

        load(TachiyomiPageLoader(source, context), chapter)
        assertEquals("the memo is single-use", 2, source.pageListCalls.get())
    }

    @Test fun aPreloadThatHitAFailedPageIsNotMemoized() {
        val source = FakeSource().apply {
            pageList = { call -> direct(4, call) }
            image = { url -> if ("/c/1.png?sig=1" in url) 404 else 200 }
        }
        val chapter = chapter()
        runBlocking { TachiyomiPageLoader(source, context).preloadLeadingPages(chapter, PRELOAD_PAGE_COUNT) }
        val pages = load(TachiyomiPageLoader(source, context), chapter)
        assertEquals("the reader fetched a fresh list", 2, source.pageListCalls.get())
        pages.forEachIndexed { i, file -> assertArrayEquals(png(i), file!!.readBytes()) }
    }

    @Test fun aReaderAndAPreloadFetchingTheSamePagesDownloadEachOnce() {
        val source = FakeSource().apply {
            pageList = { call -> direct(3, call) }
            imageDelayMs.set(150)
        }
        val chapter = chapter()
        val perPage = ConcurrentHashMap<String, AtomicInteger>()
        val pages = runBlocking {
            val preload = async { TachiyomiPageLoader(source, context).preloadLeadingPages(chapter, PRELOAD_PAGE_COUNT) }
            delay(50)
            val reader = async { load(TachiyomiPageLoader(source, context), chapter) }
            listOf(preload, reader).awaitAll()
            reader.await()
        }
        source.imageRequests.forEach { url ->
            perPage.getOrPut(url.substringAfterLast('/').substringBefore('?')) { AtomicInteger() }.incrementAndGet()
        }
        assertEquals("each page downloaded once: $perPage", setOf(1), perPage.values.map { it.get() }.toSet())
        pages.forEachIndexed { i, file -> assertArrayEquals(png(i), file!!.readBytes()) }
        val leftovers = Downloads.cacheDirFor(context, chapter.id).listFiles()!!.filter { it.name.endsWith(".part") }
        assertEquals(emptyList<File>(), leftovers)
    }
}
