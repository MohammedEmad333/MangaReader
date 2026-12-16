package com.mangareader.app

import org.junit.Assert.assertEquals
import org.junit.Test

/** The pure eviction policy: [planReaderPageCachePrune]. */
class ReaderPageCachePruneTest {
    private val hour = 60L * 60 * 1000
    private val day = 24 * hour
    private val now = 100 * day
    private val mb = 1024L * 1024

    private fun entry(name: String, megabytes: Long, ageMs: Long) =
        ReaderPageCacheEntry(name, megabytes * mb, now - ageMs)

    private fun plan(
        entries: List<ReaderPageCacheEntry>,
        maxMb: Long = 100,
        protected: Set<String> = emptySet(),
    ) = planReaderPageCachePrune(
        entries,
        nowMs = now,
        maxBytes = maxMb * mb,
        maxAgeMs = 7 * day,
        protected = protected,
    )

    @Test fun smallFreshCacheIsLeftAlone() {
        assertEquals(emptySet<String>(), plan(listOf(entry("a", 10, 2 * day), entry("b", 10, 3 * day))))
    }

    @Test fun emptyCacheRemovesNothing() {
        assertEquals(emptySet<String>(), plan(emptyList()))
    }

    @Test fun expiredFoldersAreRemovedEvenUnderTheBudget() {
        assertEquals(setOf("old"), plan(listOf(entry("old", 1, 8 * day), entry("new", 1, 2 * day))))
    }

    @Test fun exactlySevenDaysIsNotYetExpired() {
        assertEquals(emptySet<String>(), plan(listOf(entry("edge", 1, 7 * day))))
        assertEquals(setOf("past"), plan(listOf(entry("past", 1, 7 * day + 1))))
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

    @Test fun exactlyAtTheBudgetIsWithinIt() {
        assertEquals(emptySet<String>(), plan(listOf(entry("a", 50, hour), entry("b", 50, 2 * hour))))
    }

    @Test fun aRecentlyUsedFolderCannotDefeatTheBudget() {
        // Regression: a one-hour "recently used" exemption used to keep these
        // past the budget. Recency now only decides the eviction order.
        val entries = listOf(
            entry("closed-a-minute-ago", 300, 60_000L),
            entry("closed-just-now", 300, 1_000L),
        )
        assertEquals(setOf("closed-a-minute-ago"), plan(entries, maxMb = 400))
    }

    @Test fun leasedFoldersSurviveEvenWhenTheBudgetCannotBeMet() {
        val entries = listOf(
            entry("reading-now", 300, 10 * day),
            entry("preloading", 300, 9 * day),
            entry("stale", 10, 3 * day),
        )
        // The leased folders are old and over budget on their own: still kept,
        // and everything evictable goes.
        assertEquals(setOf("stale"), plan(entries, protected = setOf("reading-now", "preloading")))
    }

    @Test fun leasedBytesCountTowardsTheBudget() {
        val entries = listOf(
            entry("reading-now", 80, 0),
            entry("older", 30, 2 * day),
            entry("newer", 30, 1 * day),
        )
        // 140 MB against 100 with 80 MB leased: dropping "older" leaves 110,
        // so "newer" goes too.
        assertEquals(setOf("older", "newer"), plan(entries, protected = setOf("reading-now")))
    }

    @Test fun expiryDoesNotCountTowardsTheBudgetTwice() {
        val entries = listOf(
            entry("expired", 90, 9 * day),
            entry("keep", 60, 1 * day),
        )
        assertEquals(setOf("expired"), plan(entries))
    }

    @Test fun tiesInLastUseAreBrokenByNameSoThePlanIsDeterministic() {
        val entries = listOf(entry("b", 60, day), entry("a", 60, day), entry("c", 60, day))
        repeat(5) {
            assertEquals(setOf("a", "b"), plan(entries.shuffled(), maxMb = 70))
        }
    }

    @Test fun aStampInTheFutureCountsAsUsedNow() {
        val entries = listOf(
            ReaderPageCacheEntry("clock-skewed", 60 * mb, now + 30 * day),
            entry("yesterday", 60, day),
        )
        assertEquals(setOf("yesterday"), plan(entries))
    }

    @Test fun longSessionOfManyChaptersStaysWithinTheBudget() {
        // Fifty 25 MB chapters read one after another, only the last one open.
        val entries = (0 until 50).map { entry("ch%02d".format(it), 25, (50 - it) * 10 * 60_000L) }
        val doomed = plan(entries, maxMb = 512, protected = setOf("ch49"))
        val kept = entries.filter { it.name !in doomed }
        assertEquals(true, kept.sumOf { it.bytes } <= 512 * mb)
        // The most recent chapters are the ones kept.
        assertEquals((30 until 50).map { "ch%02d".format(it) }, kept.map { it.name })
    }
}
