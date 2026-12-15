package com.mangareader.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderChapterPreloadTest {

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

    @Test fun memoIsBoundedAndDropsTheOldestEntry() {
        val memo = PageListMemo<Int>(ttlMs = 1_000, capacity = 2) { 0L }
        memo.put("a", 1)
        memo.put("b", 2)
        memo.put("c", 3)
        assertNull(memo.take("a"))
        assertEquals(2, memo.take("b"))
        assertEquals(3, memo.take("c"))
    }
}
