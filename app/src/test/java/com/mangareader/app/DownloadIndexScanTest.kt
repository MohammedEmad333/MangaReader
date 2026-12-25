package com.mangareader.app

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadIndexScanTest {
    @Test fun reusesVerificationWithinRefreshButNotAcrossRefreshes() {
        val base = Files.createTempDirectory("index-scan").toFile()
        try {
            val first = File(base, "first").apply { mkdirs() }
            val second = File(base, "second").apply { mkdirs() }
            var directory = first
            var calls = 0
            var measurements = 0
            fun scan() = DownloadIndexScan(
                directoryFor = { directory },
                inspectDirectory = {
                    calls++
                    measurements++
                    IndexedChapterInspection(it == first, if (it == first) 10L else 0L)
                },
            )
            val one = scan()
            assertTrue(one.isComplete("id"))
            assertTrue(one.isComplete("id"))
            assertEquals(1, calls)
            assertEquals(10L, one.sizeOf("id"))
            one.pathsChanged()
            assertTrue(one.isComplete("id"))
            assertEquals(1, calls)
            assertEquals(10L, one.sizeOf("id"))
            assertEquals(1, measurements)
            directory = second
            one.pathsChanged()
            assertFalse(one.isComplete("id"))
            assertEquals(2, calls)
            assertFalse(scan().isComplete("id"))
            assertEquals(3, calls)
        } finally {
            base.deleteRecursively()
        }
    }

    @Test fun exactCacheRecoveryRejectsConflictingSourceAndSeriesOwners() {
        val record = DownloadIndexRecord("id", "Chapter", "source", "series", "Title", "")
        val other = record.copy(sourceId = "other")
        val distinct = record.copy(chapterId = "unique")
        assertEquals(listOf(distinct), uniqueCachedDownloadOwners(listOf(record, other, distinct)))
        assertEquals(listOf(record), uniqueCachedDownloadOwners(listOf(record, record)))
    }

    @Test fun progressCountsDistinctChapterChecksNotSizeLookups() {
        val base = Files.createTempDirectory("index-progress").toFile()
        try {
            val events = mutableListOf<DownloadScanProgress>()
            val scan = DownloadIndexScan(
                directoryFor = { File(base, it) },
                inspectDirectory = { IndexedChapterInspection(true, 10) },
                reportProgress = { events += it },
            )
            scan.phase("Checking", 2)
            scan.isComplete("one")
            scan.isComplete("one")
            scan.sizeOf("one")
            scan.isComplete("two")
            assertEquals(listOf(0, 1, 2), events.map { it.checked })
            assertEquals("Checking: 2 / 2", events.last().label)
            scan.phase("Recovering")
            assertEquals(null, events.last().total)
        } finally {
            base.deleteRecursively()
        }
    }

    @Test fun expectedChaptersAreInspectedOnceTogetherWithUnchangedResults() {
        val base = Files.createTempDirectory("index-ahead").toFile()
        try {
            val ids = (0 until 50).map { "c$it" }
            ids.forEach { File(base, it).mkdirs() }
            val calls = java.util.concurrent.ConcurrentHashMap<String, Int>()
            val active = java.util.concurrent.atomic.AtomicInteger()
            val peak = java.util.concurrent.atomic.AtomicInteger()
            val events = mutableListOf<DownloadScanProgress>()
            val scan = DownloadIndexScan(
                directoryFor = { File(base, it) },
                inspectDirectory = { dir ->
                    peak.accumulateAndGet(active.incrementAndGet(), ::maxOf)
                    calls.merge(dir.name, 1, Int::plus)
                    Thread.sleep(5)
                    active.decrementAndGet()
                    IndexedChapterInspection(dir.name != "c7", 3)
                },
                reportProgress = { events += it },
            )
            scan.phase("Checking", ids.size)
            scan.expect(ids)
            assertEquals(ids - "c7", ids.filter(scan::isComplete))
            scan.phase("Again", ids.size)
            scan.expect(ids)
            assertEquals(ids - "c7", ids.filter(scan::isComplete))
            assertEquals(ids.toSet(), calls.keys.toSet())
            assertTrue(calls.values.all { it == 1 })
            assertTrue(peak.get() in 2..4)
            assertEquals(50, events.last().checked)
        } finally {
            base.deleteRecursively()
        }
    }

    @Test fun cancelledScanStopsBeforeReadingEveryExpectedChapter() {
        val base = Files.createTempDirectory("index-cancel").toFile()
        try {
            val ids = (0 until 200).map { "c$it" }
            val inspected = java.util.concurrent.atomic.AtomicInteger()
            val scan = DownloadIndexScan(
                directoryFor = { File(base, it) },
                inspectDirectory = { inspected.incrementAndGet(); IndexedChapterInspection(true, 1) },
                checkpoint = { if (inspected.get() >= 20) throw java.util.concurrent.CancellationException() },
            )
            scan.expect(ids)
            assertTrue(runCatching { ids.forEach { scan.isComplete(it) } }.exceptionOrNull()
                is java.util.concurrent.CancellationException)
            assertTrue(inspected.get() < 40)
        } finally {
            base.deleteRecursively()
        }
    }
}
