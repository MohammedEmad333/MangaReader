package com.mangareader.app

import java.io.File
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*
import org.junit.Assert.*
import org.junit.Test

class DownloadBadgeCacheTest {
    private val storage = DownloadStorageKey("root", true)
    private val key = BadgeKey(1, storage)
    private val cache = DownloadBadgeCache()

    @Test fun cancellationStopsPageChecksAndQueuedScanReusesResult() = runBlocking {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val first = launch(Dispatchers.IO) {
            cache.verified(key, { key }) { checkpoint ->
                started.countDown()
                check(release.await(5, TimeUnit.SECONDS))
                checkpoint()
                error("continued after cancellation")
            }
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        var scans = 0
        val waiting = List(2) {
            async(start = CoroutineStart.UNDISPATCHED) {
                cache.verified(key, { key }) { scans++; setOf("ok") }
            }
        }
        assertEquals(0, scans)
        first.cancel()
        release.countDown()
        first.join()
        assertTrue(first.isCancelled)
        waiting.awaitAll().forEach { assertEquals(setOf("ok"), it) }
        assertEquals(1, scans)
    }

    @Test fun chapterInspectionChecksCancellationBetweenPages() {
        val dir = java.nio.file.Files.createTempDirectory("badge-pages").toFile()
        try {
            File(dir, ".complete").writeText("2")
            val pages = Array(2) { File(dir, "000$it").apply { writeBytes(byteArrayOf(1)) } }
            var reads = 0
            assertThrows(CancellationException::class.java) {
                inspectOfflineChapterEntries(dir, pages, { reads++; true }) {
                    if (reads > 0) throw CancellationException("stop")
                }
            }
            assertEquals(1, reads)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun revisionFolderAndPermissionChangesRejectOldResults() = runBlocking {
        for (changed in listOf(key.copy(revision = 2), key.copy(storage = storage.copy(path = "other")),
            key.copy(storage = storage.copy(allowed = false)))) {
            var live = key
            try {
                cache.verified(key, { live }) { live = changed; setOf("stale") }
                fail("published stale IDs")
            } catch (_: DownloadIndexChangedException) {
                // The next request must scan again.
            }
        }
        assertEquals(setOf("fresh"), cache.verified(key, { key }) { setOf("fresh") })
    }

    @Test fun reconciliationWinsRaceWithBadgeScan() = runBlocking {
        val ids = cache.verified(key, { key }) {
            cache.publishFull(key, setOf("recovered")) {}
            emptySet()
        }
        assertEquals(setOf("recovered"), ids)
    }

    @Test fun disabledSkipsWorkAndFailedRefreshKeepsOnlySameStorage() = runBlocking {
        val old = LibraryBadges(storage, setOf("old"))
        var visible: LibraryBadges? = old
        refreshLibraryBadges(false, { error("lookup") }, { error("scan") }, old) { visible = it }
        assertNull(visible)
        for (root in listOf(storage, storage.copy(allowed = false), storage.copy(path = "new"))) {
            visible = old
            var attempts = 0
            refreshLibraryBadges(true, { key.copy(storage = root) }, {
                attempts++
                throw IOException()
            }, old) { visible = it }
            assertEquals(3, attempts)
            assertEquals(if (root == storage) old else null, visible)
        }
    }
}
