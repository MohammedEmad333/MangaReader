package com.mangareader.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files
import eu.kanade.tachiyomi.source.model.Page as TachiPage

class ReaderChapterPreloadTest {

    // --- trigger -------------------------------------------------------------

    @Test fun preloadStartsOnlyNearTheEndOfAFullyLoadedChapter() {
        assertFalse(shouldPreloadNextChapter(observedPage = 0, totalPages = 30, stillLoading = false, hasNext = true))
        assertFalse(shouldPreloadNextChapter(observedPage = 24, totalPages = 30, stillLoading = false, hasNext = true))
        assertTrue(shouldPreloadNextChapter(observedPage = 25, totalPages = 30, stillLoading = false, hasNext = true))
        assertTrue(shouldPreloadNextChapter(observedPage = 29, totalPages = 30, stillLoading = false, hasNext = true))
    }

    @Test fun preloadWaitsForTheCurrentChapterAndNeedsANextOne() {
        assertFalse(shouldPreloadNextChapter(observedPage = 29, totalPages = 30, stillLoading = true, hasNext = true))
        assertFalse(shouldPreloadNextChapter(observedPage = 29, totalPages = 30, stillLoading = false, hasNext = false))
    }

    @Test fun shortChaptersPreloadFromTheFirstPageButInvalidPositionsNever() {
        assertTrue(shouldPreloadNextChapter(observedPage = 0, totalPages = 3, stillLoading = false, hasNext = true))
        assertFalse(shouldPreloadNextChapter(observedPage = -1, totalPages = 3, stillLoading = false, hasNext = true))
        assertFalse(shouldPreloadNextChapter(observedPage = 3, totalPages = 3, stillLoading = false, hasNext = true))
        assertFalse(shouldPreloadNextChapter(observedPage = 0, totalPages = 0, stillLoading = false, hasNext = true))
    }

    @Test fun theTriggerIsTheLastFivePages() {
        assertEquals(5, PRELOAD_TRIGGER_PAGES)
        assertTrue(shouldPreloadNextChapter(observedPage = 0, totalPages = 5, stillLoading = false, hasNext = true))
        assertFalse(shouldPreloadNextChapter(observedPage = 0, totalPages = 6, stillLoading = false, hasNext = true))
    }

    // --- current chapter completeness ------------------------------------------

    private val png = byteArrayOf(
        0x89.toByte(), 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a,
    ) + ByteArray(64) { 1 }

    private fun tempPage(bytes: ByteArray): File =
        Files.createTempFile("page", "").toFile().apply {
            writeBytes(bytes)
            deleteOnExit()
        }

    @Test fun anEmptyChapterIsNeverReady() {
        assertFalse(isChapterReadyForPreload(emptyList()))
    }

    @Test fun aChapterWithAFailedSlotIsNotReady() {
        assertFalse(isChapterReadyForPreload(listOf(tempPage(png), null, tempPage(png))))
    }

    @Test fun aChapterWithAnErrorPageSavedAsAnImageIsNotReady() {
        val html = tempPage("<!DOCTYPE html><html>403 Forbidden</html>".toByteArray())
        assertFalse(isChapterReadyForPreload(listOf(tempPage(png), html)))
    }

    @Test fun aChapterWhosePageWasRemovedIsNotReady() {
        val gone = tempPage(png).apply { delete() }
        assertFalse(isChapterReadyForPreload(listOf(tempPage(png), gone)))
    }

    @Test fun aCompletelyLoadedChapterIsReady() {
        assertTrue(isChapterReadyForPreload(List(4) { tempPage(png) }))
    }

    @Test fun readinessChecksEverySlot() {
        val checked = mutableListOf<File?>()
        val pages = List(3) { File("p$it") }
        assertTrue(isChapterReadyForPreload(pages) { checked += it; true })
        assertEquals(pages, checked)
    }

    // --- page-list validity ------------------------------------------------------

    private fun page(index: Int, url: String = "", imageUrl: String? = "https://cdn.example/$index.jpg") =
        TachiPage(index, url, imageUrl)

    @Test fun anEmptyPageListIsNeverMemoized() {
        assertFalse(isMemoizablePageList(emptyList(), maxPages = 2000))
    }

    @Test fun aPageListWithNullEntriesIsNeverMemoized() {
        assertFalse(isMemoizablePageList(listOf(page(0), null, page(2)), maxPages = 2000))
    }

    @Test fun pagesThatNameNothingAreNeverMemoized() {
        assertFalse(isMemoizablePageList(listOf(page(0), page(1, url = "", imageUrl = null)), maxPages = 2000))
        assertFalse(isMemoizablePageList(listOf(page(0, url = " ", imageUrl = " ")), maxPages = 2000))
    }

    @Test fun anOversizedPageListIsNeverMemoized() {
        assertFalse(isMemoizablePageList(List(3) { page(it) }, maxPages = 2))
    }

    @Test fun directAndTwoStepPagesAreMemoizable() {
        assertTrue(isMemoizablePageList(List(3) { page(it) }, maxPages = 2000))
        assertTrue(
            isMemoizablePageList(
                List(3) { page(it, url = "https://site.example/read/$it", imageUrl = null) },
                maxPages = 2000,
            )
        )
    }

    // --- memo ------------------------------------------------------------------------

    @Test fun memoEntriesAreUsedOnce() {
        val memo = PageListMemo<String>(ttlMs = 1_000, capacity = 4) { 0L }
        memo.put("a", "pages")
        assertTrue(memo.contains("a"))
        assertEquals("pages", memo.take("a"))
        assertNull(memo.take("a"))
    }

    @Test fun memoEntriesExpire() {
        var now = 0L
        val memo = PageListMemo<String>(ttlMs = 1_000, capacity = 4) { now }
        memo.put("a", "pages")
        now = 1_001
        assertFalse(memo.contains("a"))
        assertNull(memo.take("a"))
    }

    @Test fun anExpiredEntryIsDroppedWhenTakenSoItCannotComeBack() {
        var now = 0L
        val memo = PageListMemo<String>(ttlMs = 1_000, capacity = 4) { now }
        memo.put("a", "pages")
        now = 5_000
        assertNull(memo.take("a"))
        now = 0
        assertNull(memo.take("a"))
        assertEquals(0, memo.size)
    }

    @Test fun anEntryExactlyAtItsTtlIsStillFresh() {
        var now = 0L
        val memo = PageListMemo<String>(ttlMs = 1_000, capacity = 4) { now }
        memo.put("a", "pages")
        now = 1_000
        assertEquals("pages", memo.take("a"))
    }

    @Test fun memoIsBoundedAndDropsTheOldestEntry() {
        val memo = PageListMemo<Int>(ttlMs = 1_000, capacity = 2) { 0L }
        memo.put("a", 1)
        memo.put("b", 2)
        memo.put("c", 3)
        assertEquals(2, memo.size)
        assertNull(memo.take("a"))
        assertEquals(2, memo.take("b"))
        assertEquals(3, memo.take("c"))
    }

    @Test fun storingAKeyAgainReplacesItAndRefreshesItsAge() {
        var now = 0L
        val memo = PageListMemo<Int>(ttlMs = 1_000, capacity = 2) { now }
        memo.put("a", 1)
        now = 900
        memo.put("a", 2)
        now = 1_500
        assertEquals(2, memo.take("a"))
    }

    @Test fun aStaleEntryCanBeDroppedExplicitly() {
        val memo = PageListMemo<Int>(ttlMs = 1_000, capacity = 4) { 0L }
        memo.put("a", 1)
        memo.remove("a")
        memo.remove("never-stored")
        assertNull(memo.take("a"))
    }

    @Test fun theProductionMemoKeepsItsCapacityAndTtl() {
        assertEquals(15L * 60 * 1000, PRELOADED_PAGE_LIST_TTL_MS)
        assertEquals(3, PRELOAD_PAGE_COUNT)
    }
}
