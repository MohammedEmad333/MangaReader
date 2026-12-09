package com.mangareader.app

import java.io.File
import java.nio.file.Files
import java.util.concurrent.Executors
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadRecoveryRetentionTest {
    private fun record(id: String, cover: String = "") = DownloadIndexRecord(
        chapterId = id, chapterName = id, sourceId = "source", seriesId = "series",
        title = "Title", cover = cover,
    )

    @Test fun recoveryNeverDropsUnavailableRecordsOrReplacesTheirMetadata() {
        val unavailable = record("external", "saved-cover")
        val fallback = record("internal")
        val concurrent = record("new-download")
        val restored = record("legacy")
        val stored = listOf(unavailable, fallback, concurrent)
        val merged = mergeRecoveredDownloadRecords(
            stored, listOf(restored, record("external"), restored),
        )
        assertEquals(stored + restored, merged)
        val verified = groupDownloadedRecords(listOf(fallback, restored)) { 10 }
        assertEquals(2, unverifiedDownloadRecordCount(merged, verified))
        assertEquals(4, merged.size)
    }

    @Test fun findsOwnedChapterInAlternateRootWithoutGuessingFromFolderName() {
        val temp = Files.createTempDirectory("download-roots").toFile()
        try {
            val active = File(temp, "active").apply { mkdirs() }
            val alternate = File(temp, "alternate").apply { mkdirs() }
            val path = "Source/Series/Chapter"
            val stored = File(alternate, path).apply { mkdirs() }
            val marker = File(stored, ".chapterid")
            assertNull(findMappedDownloadDirectory(active, listOf(alternate), path, setOf("chapter")))
            marker.writeText("different")
            assertNull(findMappedDownloadDirectory(active, listOf(alternate), path, setOf("chapter")))
            marker.writeText("chapter")
            assertEquals(stored, findMappedDownloadDirectory(active, listOf(alternate), path, setOf("chapter")))
            assertNull(findMappedDownloadDirectory(active, listOf(alternate), "../Series/Chapter", setOf("chapter")))

            val primary = File(active, path).apply { mkdirs() }
            File(primary, ".chapterid").writeText("different")
            assertEquals(stored, findMappedDownloadDirectory(active, listOf(alternate), path, setOf("chapter")))

            // The user can have a partial fallback copy and a complete saved
            // copy at the same time. Never merge their individual pages.
            File(primary, ".chapterid").writeText("chapter")
            File(stored, "0000").writeBytes(byteArrayOf(1, 2, 3))
            File(stored, ".complete").writeText("1")
            assertEquals(stored, findMappedDownloadDirectory(active, listOf(alternate), path, setOf("chapter")))
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test fun aRecoveryCanRepairBlankIdentityButCannotReplaceValidMetadata() {
        val invalid = record("repair").copy(sourceId = "")
        val valid = record("existing", "keep-cover")
        val repaired = record("repair", "restored-cover")
        val merged = mergeRecoveredDownloadRecords(
            listOf(invalid, valid), listOf(repaired, record("existing")),
        )
        assertEquals(listOf(repaired, valid), merged)
    }

    @Test fun markerScanIncludesFallbackAndSelectedRootsAndRejectsConflicts() {
        val temp = Files.createTempDirectory("download-markers").toFile()
        try {
            val selected = File(temp, "selected")
            val fallback = File(temp, "fallback")
            fun marker(root: File, path: String, id: String) {
                val dir = File(root, path).apply { mkdirs() }
                File(dir, ".chapterid").writeText(id)
            }
            marker(selected, "Source/Series/Chapter 1", "external")
            marker(fallback, "Source/Series/Chapter 2", "internal")
            marker(selected, "Source/Series/Chapter 3", "conflict")
            marker(fallback, "Source/Series/Chapter 4", "conflict")
            val roots = listOf(selected, fallback, File(temp, "not-mounted"), selected)
            assertEquals(
                mapOf("external" to "Source/Series/Chapter 1",
                    "internal" to "Source/Series/Chapter 2"),
                uniqueScannedChapterPaths(collectScannedChapterMarkers(roots)),
            )
        } finally {
            temp.deleteRecursively()
        }
    }

    @Test fun concurrentWriteProbesDoNotInterfereOrLeaveFiles() {
        val temp = Files.createTempDirectory("download-probes").toFile()
        val pool = Executors.newFixedThreadPool(8)
        try {
            val results = (1..64).map { pool.submit<Boolean> { StorageLocation.ensureWritable(temp) } }
            assertTrue(results.all { it.get() })
            assertTrue(temp.listFiles().orEmpty().isEmpty())
        } finally {
            pool.shutdownNow()
            temp.deleteRecursively()
        }
    }
}
