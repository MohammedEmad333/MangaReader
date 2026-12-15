package com.mangareader.app

import org.junit.Assert.assertEquals
import org.junit.Test

class ReaderPageCachePruneTest {
    private val hour = 60L * 60 * 1000
    private val day = 24 * hour
    private val now = 100 * day

    private fun entry(name: String, mb: Long, ageMs: Long) =
        ReaderPageCacheEntry(name, mb * 1024 * 1024, now - ageMs)

    private fun plan(
        entries: List<ReaderPageCacheEntry>,
        maxMb: Long = 100,
        protected: Set<String> = emptySet(),
    ) = planReaderPageCachePrune(
        entries,
        nowMs = now,
        maxBytes = maxMb * 1024 * 1024,
        maxAgeMs = 7 * day,
        recentGuardMs = hour,
        protected = protected,
    )

    @Test fun smallFreshCacheIsLeftAlone() {
        assertEquals(emptySet<String>(), plan(listOf(entry("a", 10, 2 * day), entry("b", 10, 3 * day))))
    }

    @Test fun expiredFoldersAreRemovedEvenUnderTheBudget() {
        assertEquals(setOf("old"), plan(listOf(entry("old", 1, 8 * day), entry("new", 1, 2 * day))))
    }

    @Test fun overBudgetRemovesLeastRecentlyUsedFirstUntilItFits() {
        val entries = listOf(
            entry("newest", 40, 2 * hour),
            entry("oldest", 40, 5 * day),
            entry("middle", 40, 2 * day),
        )
        // 120 MB against 100: dropping the oldest 40 MB is enough.
        assertEquals(setOf("oldest"), plan(entries))
    }

    @Test fun recentAndProtectedFoldersSurviveEvenWhenTheBudgetCannotBeMet() {
        val entries = listOf(
            entry("reading-now", 300, 10 * day),
            entry("just-closed", 300, 10 * 60 * 1000L),
            entry("stale", 10, 3 * day),
        )
        assertEquals(setOf("stale"), plan(entries, protected = setOf("reading-now")))
    }

    @Test fun expiryDoesNotCountTowardsTheBudgetTwice() {
        val entries = listOf(
            entry("expired", 90, 9 * day),
            entry("keep", 60, 1 * day),
        )
        assertEquals(setOf("expired"), plan(entries))
    }
}
