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
}
