package com.mangareader.app

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedDownloadDeletionTest {
    private val pngHeader = byteArrayOf(1, 2, 3)

    @Test fun onlyAUniqueMatchingOwnerCanAuthorizeDeletion() {
        val record = DownloadIndexRecord("chapter", "1", "source", "series", "Title", "")
        assertTrue(ownsSavedDeletion(listOf(record), "source", "series", setOf("chapter")))
        assertFalse(ownsSavedDeletion(listOf(record), "other", "series", setOf("chapter")))
        assertFalse(ownsSavedDeletion(listOf(record), "source", "other", setOf("chapter")))
        assertFalse(ownsSavedDeletion(listOf(record, record.copy(seriesId = "other")), "source", "series", setOf("chapter")))
        assertFalse(ownsSavedDeletion(listOf(record), "source", "series", setOf("chapter", "missing")))
    }

    @Test fun preflightAcceptsOwnedFolderLayoutsButRejectsUnknownContentsAndLinks() {
        val root = Files.createTempDirectory("saved-delete").toFile().canonicalFile
        try {
            val directory = File(root, "chapter").apply { mkdir() }
            val outside = File(root, "outside").apply { writeText("Keep me") }
            val complete = File(directory, DOWNLOAD_COMPLETE_MARKER).apply { writeText("1") }
            val identity = File(directory, ".chapterid").apply { writeText("chapter") }
            val page = File(directory, "0000.png").apply { writeBytes(pngHeader) }
            assertEquals(listOf(page, complete, identity), savedDeletionFiles(directory))
            val unknown = File(directory, "notes.txt").apply { writeText("Keep me too") }
            assertNull(savedDeletionFiles(directory))
            assertTrue(unknown.delete())
            val link = File(directory, "0001.png")
            Files.createSymbolicLink(link.toPath(), outside.toPath())
            assertNull(savedDeletionFiles(directory))
            assertTrue(link.delete())
            assertEquals("Keep me", outside.readText())
            assertTrue(page.delete())
            complete.writeText("cbz:1")
            File(directory, DOWNLOAD_CBZ).writeBytes(pngHeader)
            val staging = File(directory, DOWNLOAD_CBZ_STAGING).apply { mkdir() }
            File(staging, ".page-count").writeText("1")
            File(staging, "0000").writeBytes(pngHeader)
            assertNotNull(savedDeletionFiles(directory))
            complete.delete()
            assertNull(savedDeletionFiles(directory))
        } finally { root.deleteRecursively() }
    }

    @Test fun onlyAnEmptySeriesFolderIsRemovedWithItsLastChapter() {
        val base = Files.createTempDirectory("saved-delete-series").toFile().canonicalFile
        try {
            val downloads = File(base, StorageLocation.DOWNLOADS)
            val series = File(downloads, "Source/Series").apply { mkdirs() }
            val other = File(series, "Chapter 2").apply { mkdir() }
            assertFalse(removeEmptySeriesFolder(File(series, "Chapter 1")))
            assertTrue(series.isDirectory)
            assertTrue(other.delete())
            val note = File(series, "notes.txt").apply { writeText("Keep me") }
            assertFalse(removeEmptySeriesFolder(File(series, "Chapter 1")))
            assertEquals("Keep me", note.readText())
            assertTrue(note.delete())
            assertTrue(removeEmptySeriesFolder(File(series, "Chapter 1")))
            assertFalse(series.exists())
            assertTrue(File(downloads, "Source").isDirectory)

            // The older flat layout keeps chapters directly in the shared folder.
            assertTrue(File(downloads, "Source").delete())
            assertFalse(removeEmptySeriesFolder(File(downloads, "hashed-chapter")))
            assertTrue(downloads.isDirectory)

            val target = File(base, "elsewhere").apply { mkdir() }
            File(downloads, "Source").mkdir()
            Files.createSymbolicLink(series.toPath(), target.toPath())
            assertFalse(removeEmptySeriesFolder(File(series, "Chapter 1")))
            assertTrue(target.isDirectory)
        } finally { base.deleteRecursively() }
    }

    @Test fun progressAndInfoLabelsDistinguishUnreadMissingAndKnownValues() {
        assertEquals("Unread", savedChapterProgressLabel(read = false, savedPage = 0, pageCount = 12))
        assertEquals("Read", savedChapterProgressLabel(read = true, savedPage = 3, pageCount = 12))
        assertEquals("In progress · page 4 of 12", savedChapterProgressLabel(read = false, savedPage = 3, pageCount = 12))
        assertEquals("In progress · page 12 of 12", savedChapterProgressLabel(read = false, savedPage = 15, pageCount = 12))
        assertEquals("In progress · page 4", savedChapterProgressLabel(read = false, savedPage = 3, pageCount = null))
        assertNull(savedChapterInfoLabel(DownloadedChapter("chapter", "One")))
        assertEquals("1 page", savedChapterInfoLabel(DownloadedChapter("chapter", "One", pageCount = 1)))
        assertEquals("2 pages · ${formatBytes(4096L)}", savedChapterInfoLabel(DownloadedChapter("chapter", "One", 2, 4096L)))
    }
}
