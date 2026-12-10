package com.mangareader.app

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Scale regression: operation counts, not machine-dependent timing thresholds. */
class LargeDownloadIndexScanTest {
    @Test fun twentyThousandPagesAreInspectedOncePerRefreshAndRecheckedAfterChanges() {
        val base = Files.createTempDirectory("download-index-scale").toFile()
        val chapters = 400
        val pages = 50
        try {
            val directories = (0 until chapters).associate { number ->
                val dir = File(base, "Source/Series/chapter-$number").apply { mkdirs() }
                File(dir, ".complete").writeText(pages.toString())
                File(dir, ".chapterid").writeText("chapter-$number")
                repeat(pages) { page ->
                    File(dir, page.toString().padStart(4, '0')).writeBytes(byteArrayOf(1, 2, 3))
                }
                "chapter-$number" to dir
            }
            val records = directories.keys.map { id ->
                DownloadIndexRecord(id, id, "source", "series", "Synthetic", "")
            }
            val expectedBytes = directories.values.sumOf { directory ->
                directory.listFiles().orEmpty().sumOf { it.length() }
            }
            var reads = 0
            var inspections = 0
            fun newScan() = DownloadIndexScan(
                directoryFor = { directories.getValue(it) },
                inspectDirectory = { dir ->
                    inspections++
                    inspectIndexedChapterDirectory(dir) { page ->
                        reads++
                        isUsableReaderPage(page)
                    }
                },
            )
            val start = System.nanoTime()
            val first = newScan()
            val quick = verifiedIndexedDownloadRecords(records, first::isComplete)
            assertEquals(chapters, quick.size)
            assertEquals(expectedBytes, groupDownloadedRecords(quick, first::sizeOf).single().sizeBytes)
            first.pathsChanged()
            val recovered = verifiedIndexedDownloadRecords(records, first::isComplete)
            assertEquals(expectedBytes, groupDownloadedRecords(recovered, first::sizeOf).single().sizeBytes)
            assertEquals(chapters, inspections)
            assertEquals(chapters * pages, reads)
            println("Synthetic 20k-page refresh: ${(System.nanoTime() - start) / 1_000_000} ms; $reads page checks")

            val missing = directories.getValue("chapter-0")
            assertTrue(File(missing, "0000").delete())
            val changed = directories.getValue("chapter-1")
            File(changed, "0001").writeText("<html>blocked</html>")
            // Even a previously checked folder must fail an independent check.
            assertFalse(inspectOfflineChapter(missing).isComplete)
            assertFalse(inspectOfflineChapter(changed).isComplete)

            val next = newScan()
            val visible = verifiedIndexedDownloadRecords(records, next::isComplete)
            assertEquals(chapters - 2, visible.size)
            assertFalse(visible.any { it.chapterId == "chapter-0" || it.chapterId == "chapter-1" })
            assertEquals(chapters * 2, inspections)
            assertEquals(chapters * pages * 2 - 1, reads)

            // Physical files outside the verified list remain on disk and
            // must be visible to a diagnostic inventory rather than deleted.
            val audit = auditDownloadStorage(
                listOf(DownloadAuditRoot(base)),
                directories.map { (id, dir) -> DownloadAuditBinding(id, id, dir) },
            )
            assertEquals(chapters - 2, audit.count(DownloadAuditKind.INDEXED_COMPLETE))
            assertEquals(2, audit.count(DownloadAuditKind.INCOMPLETE))
            assertEquals(2, audit.unmatchedRecords)
            assertEquals(chapters * (pages + 2) - 1, audit.totalFiles)
            assertEquals(base.walkTopDown().filter { it.isFile }.sumOf { it.length() }, audit.totalBytes)
            assertTrue(File(changed, "0001").isFile)
        } finally {
            base.deleteRecursively()
        }
    }
}
