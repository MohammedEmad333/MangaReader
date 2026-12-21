package com.mangareader.app

import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.util.concurrent.CancellationException
import java.util.zip.ZipFile
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadedCbzTest {
    private val jpeg = byteArrayOf(0xff.toByte(), 0xd8.toByte(), 0xff.toByte(), 0xe0.toByte(), 1, 2, 3, 4)
    private val gif = "GIF89a".toByteArray() + byteArrayOf(1, 0, 1, 0, 0, 0, 0)

    @Test fun preferenceDoesNotConvertExistingFoldersOrOldQueueEntries() = withRoot { root ->
        val untouched = File(root, "existing").apply { mkdir() }
        val oldPage = File(untouched, "0000").apply { writeBytes(jpeg) }
        assertNull(prepareCbzStaging(untouched, "chapter", 2, preferCbz = true))
        File(untouched, DOWNLOAD_COMPLETE_MARKER).writeText("2")
        assertNull(prepareCbzStaging(untouched, "chapter", 2, preferCbz = true))
        assertEquals(listOf(1), planOfflinePageRepair(untouched).downloadIndices)
        assertArrayEquals(jpeg, oldPage.readBytes())
        assertEquals(setOf("0000", DOWNLOAD_COMPLETE_MARKER), untouched.list()?.toSet())
        val neverStarted = File(root, "new")
        assertNull(prepareCbzStaging(neverStarted, "new", 2, preferCbz = false))
        assertFalse(neverStarted.exists())
        val item = DownloadItem("source", "new", "Chapter 1", "Manga", saveAsCbz = true)
        assertEquals(item, DownloadItem.fromJson(item.toJson()))
        val legacy = JSONObject(item.toJson().toString()).apply { remove("saveAsCbz") }
        assertFalse(DownloadItem.fromJson(legacy).saveAsCbz)
    }

    @Test fun publishesInteroperableEntriesAndReadsInOrderWithoutTouchingArchive() = withRoot { root ->
        val chapter = File(root, "Chapter")
        val pages = stage(chapter)
        publishDownloadedCbz(chapter, pages)
        val archive = File(chapter, DOWNLOAD_CBZ)
        val saved = archive.readBytes()
        assertEquals(setOf(DOWNLOAD_CBZ, ".chapterid", DOWNLOAD_COMPLETE_MARKER), chapter.list()?.toSet())
        assertEquals("chapter", File(chapter, ".chapterid").readText())
        assertEquals(2, cbzPageCount(readDownloadCompletionMarker(chapter)))
        ZipFile(archive).use { zip ->
            assertEquals(listOf("0000.jpg", "0001.gif"), zip.entries().toList().map { it.name })
        }
        val result = readDownloadedCbzPages(archive, 2, File(root, "cache"))
        assertArrayEquals(jpeg, result[0].readBytes())
        assertArrayEquals(gif, result[1].readBytes())
        assertArrayEquals(saved, archive.readBytes())
        val inspection = inspectIndexedChapterDirectory(chapter)
        assertEquals(chapter.listFiles()!!.sumOf { it.length() }, inspection.bytes)
        assertTrue(inspection.complete)
    }

    @Test fun indexesWithoutWritesAndMaterializesOnlyTheRequestedPage() = withRoot { root ->
        val chapter = File(root, "Chapter")
        publishDownloadedCbz(chapter, stage(chapter))
        val archive = File(chapter, DOWNLOAD_CBZ)
        val saved = archive.readBytes()
        val cache = File(root, "cache")
        val index = DownloadedCbzIndex.open(archive, 2)
        assertEquals(2, index.pageCount)
        assertFalse(cache.exists())
        val second = index.materializePage(1, cache)
        assertArrayEquals(gif, second.readBytes())
        assertEquals(listOf(second), cache.listFiles()!!.toList())
        assertArrayEquals(saved, archive.readBytes())
        assertThrows(DownloadedCbzException::class.java) { DownloadedCbzIndex.open(archive, 1) }
    }

    @Test fun firstPageOpensButCorruptLatePageFailsEvenWithOldCache() = withRoot { root ->
        val chapter = File(root, "Chapter")
        publishDownloadedCbz(chapter, stage(chapter))
        val archive = File(chapter, DOWNLOAD_CBZ)
        val cache = File(root, "cache")
        val old = DownloadedCbzIndex.open(archive, 2)
        val stale = old.materializePage(1, cache)
        // Modify a stored GIF payload byte without updating its central-directory CRC.
        RandomAccessFile(archive, "rw").use { file ->
            val offset = archive.readBytes().toList().windowed(gif.size).indexOf(gif.toList())
            assertTrue(offset > 0)
            file.seek((offset + gif.lastIndex).toLong())
            file.write(1)
        }
        val current = DownloadedCbzIndex.open(archive, 2)
        assertArrayEquals(jpeg, current.materializePage(0, cache).readBytes())
        assertThrows(DownloadedCbzException::class.java) { current.materializePage(1, cache) }
        assertArrayEquals(gif, stale.readBytes())
        assertFalse(inspectDownloadedCbz(archive, 2, verifyContent = true))
        assertEquals(2, cache.listFiles()!!.size)
    }

    @Test fun cancelledOrReboundPageNeverPublishesAPartialFile() = withRoot { root ->
        val chapter = File(root, "Chapter")
        publishDownloadedCbz(chapter, stage(chapter))
        val archive = File(chapter, DOWNLOAD_CBZ)
        val cache = File(root, "cache")
        val index = DownloadedCbzIndex.open(archive, 2)
        assertThrows(CancellationException::class.java) {
            index.materializePage(1, cache, beforePublish = { throw CancellationException("Viewport changed") })
        }
        assertTrue(cache.listFiles()!!.isEmpty())
        assertTrue(archive.delete())
        assertThrows(DownloadedCbzException::class.java) { index.materializePage(1, cache) }
        assertTrue(cache.listFiles()!!.isEmpty())
    }

    @Test fun demandWindowKeepsVisiblePagesAheadOfPrefetchAndClampsResume() {
        assertEquals(listOf(75, 73, 76, 77, 74), cbzPageWindow(150, 75, listOf(73, 75, 150)))
        assertEquals(listOf(0, 1, 2), cbzPageWindow(40, -1, emptyList()))
        assertEquals(listOf(39, 38), cbzPageWindow(40, 200, emptyList()))
    }

    @Test fun cancelledOrFailedPublishKeepsResumablePagesAndNoCompletion() = withRoot { root ->
        val chapter = File(root, "Chapter")
        val pages = stage(chapter)
        var checkpoints = 0
        assertThrows(CancellationException::class.java) {
            publishDownloadedCbz(chapter, pages) {
                if (++checkpoints == 5) throw CancellationException("Stopped during packing")
            }
        }
        assertTrue(pages.all { it.isFile })
        assertFalse(File(chapter, DOWNLOAD_COMPLETE_MARKER).exists())
        assertFalse(File(chapter, DOWNLOAD_CBZ).exists())
        assertFalse(File(chapter, ".chapter.cbz.tmp").exists())
        assertEquals(pages.first().parentFile, prepareCbzStaging(chapter, "chapter", 2, preferCbz = false))
        assertThrows(DownloadedCbzException::class.java) {
            prepareCbzStaging(chapter, "chapter", 3, preferCbz = false)
        }
        val abandoned = File(chapter, ".chapter.cbz.tmp").apply { writeText("interrupted zip") }
        val staleArchive = File(chapter, DOWNLOAD_CBZ).apply { writeText("archive interrupted before marking") }
        assertEquals(pages.first().parentFile, prepareCbzStaging(chapter, "chapter", 2, preferCbz = false))
        publishDownloadedCbz(chapter, pages)
        assertFalse(abandoned.exists())
        assertTrue(inspectDownloadedCbz(staleArchive, 2, verifyContent = true))
    }

    @Test fun auditAndReaderDetectDamagedPayloadWithoutMistakingItForLoosePageRepair() = withRoot { root ->
        val chapter = File(root, "Source/Series/CBZ")
        publishDownloadedCbz(chapter, stage(chapter))
        val archive = File(chapter, DOWNLOAD_CBZ)
        val record = DownloadIndexRecord("chapter", "1", "source", "series", "Series", "")
        fun audit() = auditDownloadStorage(listOf(DownloadAuditRoot(root)),
            listOf(DownloadAuditBinding("chapter", "chapter", chapter)))
        assertEquals(1, audit().count(DownloadAuditKind.INDEXED_COMPLETE))
        assertEquals(1, scanIndexedOfflineRepairs(listOf(record)) { chapter }.summary.completeChapters)
        // Alter one stored payload byte without updating the ZIP checksum.
        RandomAccessFile(archive, "rw").use { file ->
            file.seek(26)
            val nameBytes = file.readUnsignedByte() or (file.readUnsignedByte() shl 8)
            val extraBytes = file.readUnsignedByte() or (file.readUnsignedByte() shl 8)
            file.seek(30L + nameBytes + extraBytes + jpeg.lastIndex)
            file.write(0)
        }
        assertTrue(inspectIndexedChapterDirectory(chapter).complete)
        assertEquals(1, audit().count(DownloadAuditKind.INCOMPLETE))
        assertFalse(planOfflinePageRepair(chapter).canRepairAutomatically)
        val scan = scanIndexedOfflineRepairs(listOf(record)) { chapter }
        assertEquals(1, scan.summary.blockedChapters)
        assertTrue(scan.repairItems.isEmpty())
        assertThrows(DownloadedCbzException::class.java) {
            readDownloadedCbzPages(archive, 2, File(root, "cache"))
        }
    }

    @Test fun missingArchiveInvalidatesKnownChapterAndNeverFallsBackToLoosePages() = withRoot { root ->
        val chapter = File(root, "Chapter")
        publishDownloadedCbz(chapter, stage(chapter))
        val scan = DownloadIndexScan(directoryFor = { chapter })
        assertTrue(scan.isComplete("chapter"))
        val archive = File(chapter, DOWNLOAD_CBZ)
        RandomAccessFile(archive, "rw").use { it.setLength(4) }
        assertFalse(scan.isComplete("chapter")) // length changes without touching the directory or markers
        assertTrue(archive.delete())
        File(chapter, "0000").writeBytes(jpeg)
        File(chapter, "0001").writeBytes(gif)
        assertFalse(inspectOfflineChapter(chapter).isComplete)
        assertFalse(planOfflinePageRepair(chapter).canRepairAutomatically)
    }

    private fun stage(chapter: File): List<File> {
        val dir = requireNotNull(prepareCbzStaging(chapter, "chapter", 2, preferCbz = true))
        return listOf(jpeg, gif).mapIndexed { index, bytes ->
            File(dir, index.toString().padStart(4, '0')).apply { writeBytes(bytes) }
        }
    }

    private fun withRoot(block: (File) -> Unit) {
        val root = Files.createTempDirectory("downloaded-cbz").toFile().canonicalFile
        try { block(root) } finally { root.deleteRecursively() }
    }
}
