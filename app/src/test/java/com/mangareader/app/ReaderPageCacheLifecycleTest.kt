package com.mangareader.app

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Before
import org.junit.Test
import java.io.File
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Leases, prune coalescing and the filesystem store of the reader page cache,
 * against a real temporary directory.
 */
class ReaderPageCacheLifecycleTest {
    private lateinit var root: File
    private val day = 24L * 60 * 60 * 1000
    private var now = 1_000L * day
    private val logged = mutableListOf<String>()

    @Before fun setUp() {
        root = Files.createTempDirectory("reader-page-cache").toFile()
    }

    @After fun tearDown() {
        root.setWritable(true)
        root.deleteRecursively()
    }

    private fun store(leases: ReaderPageCacheLeases, maxBytes: Long = 1_000, maxAgeMs: Long = 7 * day) =
        ReaderPageCacheStore(root, leases, maxBytes, maxAgeMs, { message, _ -> logged += message }, { now })

    private fun folder(name: String, bytes: Int, ageMs: Long = 0, nested: Boolean = false): File =
        File(root, name).apply {
            mkdirs()
            val target = if (nested) File(this, "sub/deeper").apply { mkdirs() } else this
            File(target, "0000").writeBytes(ByteArray(bytes))
            walkBottomUp().forEach { it.setLastModified(now - ageMs) }
        }

    // --- leases -------------------------------------------------------------

    @Test fun aLeaseProtectsUntilItIsReleased() {
        val leases = ReaderPageCacheLeases()
        val lease = leases.acquire("a")
        assertTrue(leases.isLeased("a"))
        lease.close()
        assertFalse(leases.isLeased("a"))
    }

    @Test fun releasingTwiceIsHarmlessAndDoesNotEatAnotherHoldersLease() {
        val leases = ReaderPageCacheLeases()
        val reader = leases.acquire("a")
        val preload = leases.acquire("a")
        preload.close()
        preload.close()
        preload.close()
        assertTrue("the reader's lease must survive the preload's repeated release", leases.isLeased("a"))
        assertEquals(1, leases.count("a"))
        reader.close()
        assertFalse(leases.isLeased("a"))
        reader.close()
        assertEquals(0, leases.count("a"))
    }

    @Test fun onlyTheLastReleaseFreesTheFolderAndRequestsAPrune() {
        val leases = ReaderPageCacheLeases()
        val freed = AtomicInteger()
        leases.onFreed = { freed.incrementAndGet() }
        val first = leases.acquire("a")
        val second = leases.acquire("a")
        first.close()
        assertEquals(0, freed.get())
        assertEquals(emptySet<String>(), leases.drainFreed())
        second.close()
        assertEquals(1, freed.get())
        assertEquals(setOf("a"), leases.drainFreed())
        assertEquals("reported once", emptySet<String>(), leases.drainFreed())
    }

    @Test fun ifUnleasedRunsOnlyForUnleasedKeys() {
        val leases = ReaderPageCacheLeases()
        val lease = leases.acquire("a")
        assertEquals(null, leases.ifUnleased("a") { "ran" })
        assertEquals("ran", leases.ifUnleased("b") { "ran" })
        lease.close()
        assertEquals("ran", leases.ifUnleased("a") { "ran" })
    }

    @Test fun concurrentAcquireAndReleaseKeepsCountsExact() {
        val leases = ReaderPageCacheLeases()
        val threads = (0 until 8).map {
            Thread {
                repeat(5_000) {
                    val lease = leases.acquire("shared")
                    lease.close()
                    lease.close()
                }
            }
        }
        val holder = leases.acquire("shared")
        threads.forEach(Thread::start)
        threads.forEach(Thread::join)
        assertEquals(1, leases.count("shared"))
        holder.close()
        assertEquals(0, leases.count("shared"))
    }

    // --- coalescing ------------------------------------------------------------

    private class FakeScheduler {
        val delays = mutableListOf<Long>()
        val pending = mutableListOf<Runnable>()
        fun schedule(delayMs: Long, task: Runnable) {
            delays += delayMs
            pending += task
        }
        fun runAll() {
            val tasks = pending.toList()
            pending.clear()
            tasks.forEach(Runnable::run)
        }
    }

    @Test fun aBurstOfPruneRequestsIsOneScan() {
        val scheduler = FakeScheduler()
        val runs = AtomicInteger()
        val runner = CoalescingPruneRunner(30_000, scheduler::schedule, { runs.incrementAndGet() }, { now })
        repeat(500) { runner.request() }
        assertEquals(1, scheduler.pending.size)
        assertEquals(listOf(0L), scheduler.delays)
        scheduler.runAll()
        assertEquals(1, runs.get())
    }

    @Test fun scansAreSpacedByTheMinimumInterval() {
        val scheduler = FakeScheduler()
        val runner = CoalescingPruneRunner(30_000, scheduler::schedule, {}, { now })
        runner.request()
        scheduler.runAll()
        now += 10_000
        runner.request()
        runner.request()
        assertEquals("next scan waits out the interval", listOf(0L, 20_000L), scheduler.delays)
        scheduler.runAll()
        now += 60_000
        runner.request()
        assertEquals(0L, scheduler.delays.last())
    }

    @Test fun theFirstScanCanBeDeferredPastStartup() {
        val scheduler = FakeScheduler()
        val runner = CoalescingPruneRunner(30_000, firstRunDelayMs = 10_000, schedule = scheduler::schedule, task = {}, clock = { now })
        runner.request()
        runner.request()
        assertEquals(listOf(10_000L), scheduler.delays)
        scheduler.runAll()
        now += 60_000
        runner.request()
        assertEquals("later scans follow the interval only", 0L, scheduler.delays.last())
        assertEquals(10_000L, ReaderPageCache.FIRST_PRUNE_DELAY_MS)
    }

    @Test fun aRequestDuringAScanSchedulesTheNextOne() {
        val scheduler = FakeScheduler()
        lateinit var runner: CoalescingPruneRunner
        val runs = AtomicInteger()
        runner = CoalescingPruneRunner(30_000, scheduler::schedule, {
            if (runs.incrementAndGet() == 1) runner.request()
        }, { now })
        runner.request()
        scheduler.runAll()
        assertEquals(1, scheduler.pending.size)
        scheduler.runAll()
        assertEquals(2, runs.get())
    }

    @Test fun aRejectedScheduleDoesNotWedgeLaterRequests() {
        var reject = true
        val scheduled = AtomicInteger()
        val runner = CoalescingPruneRunner(30_000, { _, _ ->
            if (reject) throw java.util.concurrent.RejectedExecutionException()
            scheduled.incrementAndGet()
        }, {}, { now })
        runCatching { runner.request() }
        reject = false
        runner.request()
        assertEquals(1, scheduled.get())
    }

    // --- store -----------------------------------------------------------------

    @Test fun missingRootIsNotAnError() {
        root.deleteRecursively()
        val result = store(ReaderPageCacheLeases()).pruneNow()
        assertEquals(0, result.scanned)
        assertEquals(0, result.removed)
    }

    @Test fun nestedFilesCountTowardsTheBudget() {
        // Flat-only accounting saw 10 bytes here and kept everything.
        folder("nested-old", 900, ageMs = 2 * day, nested = true)
        folder("flat-new", 400, ageMs = 1 * day)
        val result = store(ReaderPageCacheLeases(), maxBytes = 1_000).pruneNow()
        assertEquals(1_300L, result.bytesBefore)
        assertFalse(File(root, "nested-old").exists())
        assertTrue(File(root, "flat-new/0000").isFile)
        assertEquals(400L, result.bytesAfter)
    }

    @Test fun anInactiveChapterBecomesEvictableOnceItsLeaseIsReleased() {
        val leases = ReaderPageCacheLeases()
        folder("read-earlier", 800, ageMs = 2 * day)
        folder("reading", 800, ageMs = 3 * day)
        val earlier = leases.acquire("read-earlier")
        val reading = leases.acquire("reading")
        store(leases).pruneNow()
        assertTrue("both leased: both kept", File(root, "read-earlier/0000").isFile && File(root, "reading/0000").isFile)

        earlier.close()
        store(leases).pruneNow()
        assertFalse("released and over budget: removed", File(root, "read-earlier").exists())
        assertTrue("still leased: kept", File(root, "reading/0000").isFile)
        reading.close()
    }

    @Test fun releasedFoldersAreStampedAsJustUsed() {
        val leases = ReaderPageCacheLeases()
        folder("stale-but-just-read", 10, ageMs = 30 * day)
        leases.acquire("stale-but-just-read").close()
        store(leases).pruneNow()
        assertTrue("read moments ago: not expired", File(root, "stale-but-just-read/0000").isFile)
        assertEquals(now, File(root, "stale-but-just-read").lastModified())
    }

    @Test fun expiredUnleasedFoldersGoAndLeasedOnesStay() {
        val leases = ReaderPageCacheLeases()
        folder("expired", 10, ageMs = 8 * day)
        folder("expired-but-open", 10, ageMs = 8 * day)
        folder("recent", 10, ageMs = day)
        val open = leases.acquire("expired-but-open")
        val result = store(leases).pruneNow()
        assertEquals(1, result.removed)
        assertFalse(File(root, "expired").exists())
        assertTrue(File(root, "expired-but-open/0000").isFile)
        assertTrue(File(root, "recent/0000").isFile)
        assertEquals(1, result.keptLeased)
        open.close()
    }

    @Test fun leftoverTombstonesAreRemovedAndNeverCounted() {
        File(root, "${ReaderPageCacheStore.TOMBSTONE_PREFIX}abc-1/0000").apply {
            parentFile!!.mkdirs()
            writeBytes(ByteArray(5_000))
        }
        val result = store(ReaderPageCacheLeases()).pruneNow()
        assertEquals(0, result.scanned)
        assertEquals(0, root.listFiles()!!.size)
    }

    @Test fun clearRemovesEverythingButLeasedFolders() {
        val leases = ReaderPageCacheLeases()
        folder("a", 10)
        folder("b", 10)
        folder("open", 10)
        val open = leases.acquire("open")
        val result = store(leases).clearUnleased()
        assertEquals(2, result.removed)
        assertEquals(listOf("open"), root.list()!!.toList())
        open.close()
    }

    @Test fun aFailedDeletionIsReportedAndLeavesTheFolder() {
        folder("stuck", 10, ageMs = 30 * day)
        // Renaming a child needs write access to its parent.
        assumeTrue("needs a filesystem that honours permissions", root.setWritable(false))
        assumeTrue("running as root ignores permissions", !File(root, "probe").let { runCatching { it.createNewFile() }.getOrDefault(false) })
        val result = store(ReaderPageCacheLeases()).pruneNow()
        assertEquals(1, result.failed)
        assertEquals(0, result.removed)
        assertTrue(File(root, "stuck/0000").isFile)
        assertTrue(logged.any { "stuck" in it })
        root.setWritable(true)
        assertEquals("the next prune succeeds", 1, store(ReaderPageCacheLeases()).pruneNow().removed)
    }

    @Test fun longReadingSessionStaysWithinTheBudgetWhileTheOpenChapterSurvives() {
        val leases = ReaderPageCacheLeases()
        val budget = 3_000L
        var current: ReaderPageCacheLease? = null
        for (chapter in 0 until 40) {
            now += 10 * 60_000
            val name = "ch%02d".format(chapter)
            val next = leases.acquire(name) // the session opens the chapter
            current?.close() // ...and releases the previous one
            current = next
            folder(name, 700)
            store(leases, maxBytes = budget).pruneNow()
            val total = root.walkTopDown().filter { it.isFile }.sumOf { it.length() }
            assertTrue("after chapter $chapter the cache holds $total bytes", total <= budget)
            assertTrue("open chapter $name must survive", File(root, "$name/0000").isFile)
        }
        current?.close()
    }

    /**
     * A lease taken while a prune is deciding must keep the folder; a folder
     * removed just before the lease is recreated by its writer. Either way a
     * holder never sees files vanish from under it.
     */
    @Test fun leasesRacingAPruneNeverLoseFilesWhileHeld() {
        val leases = ReaderPageCacheLeases()
        val names = (0 until 6).map { "race$it" }
        names.forEach { folder(it, 400, ageMs = 30 * day) }
        val stop = AtomicBoolean(false)
        val failure = AtomicReference<String?>(null)
        val started = CountDownLatch(names.size)
        val holders = names.map { name ->
            Thread {
                started.countDown()
                while (!stop.get() && failure.get() == null) {
                    val lease = leases.acquire(name)
                    try {
                        val dir = File(root, name).apply { mkdirs() }
                        val page = File(dir, "0000")
                        if (!page.isFile) page.writeBytes(ByteArray(400))
                        repeat(20) {
                            if (!page.isFile) failure.compareAndSet(null, "$name lost its page while leased")
                        }
                    } finally {
                        lease.close()
                    }
                }
            }
        }
        holders.forEach(Thread::start)
        assertTrue(started.await(5, TimeUnit.SECONDS))
        repeat(300) { store(leases, maxBytes = 0, maxAgeMs = 0).pruneNow() }
        stop.set(true)
        holders.forEach { it.join(5_000) }
        assertEquals(null, failure.get())
    }
}
