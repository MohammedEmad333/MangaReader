package com.mangareader.app

import java.io.File
import java.nio.file.Files
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadReorganizerSafetyTest {
    private fun completeChapter(dir: File, id: String, bytes: ByteArray): File =
        dir.apply {
            mkdirs()
            File(this, "0000").writeBytes(bytes)
            File(this, ".complete").writeText("1")
            File(this, ".chapterid").writeText(id)
        }

    @Test fun existingDestinationIsNeverReplaced() {
        val base = Files.createTempDirectory("reorganise-collision").toFile()
        try {
            val original = completeChapter(File(base, "old"), "original", byteArrayOf(1, 2, 3))
            val destination = completeChapter(File(base, "new"), "different", byteArrayOf(4, 5, 6))
            assertFalse(moveLegacyChapterWithoutReplacing(original, destination, base))
            assertTrue(inspectOfflineChapter(original).isComplete)
            assertTrue(inspectOfflineChapter(destination).isComplete)
            assertEquals("original", File(original, ".chapterid").readText())
            assertEquals("different", File(destination, ".chapterid").readText())
            assertEquals(listOf<Byte>(4, 5, 6), File(destination, "0000").readBytes().toList())
        } finally {
            base.deleteRecursively()
        }
    }

    @Test fun completeLegacyChapterMovesToVacantDestination() {
        val base = Files.createTempDirectory("reorganise-valid").toFile()
        try {
            val original = completeChapter(File(base, "old"), "chapter", byteArrayOf(1, 2, 3))
            val destination = File(base, "new/series/chapter")
            assertTrue(moveLegacyChapterWithoutReplacing(original, destination, base))
            assertFalse(original.exists())
            assertTrue(inspectOfflineChapter(destination).isComplete)
            assertEquals("chapter", File(destination, ".chapterid").readText())
        } finally {
            base.deleteRecursively()
        }
    }

    @Test fun incompleteOriginalIsNotMovedOrDeleted() {
        val base = Files.createTempDirectory("reorganise-incomplete").toFile()
        try {
            val original = File(base, "old").apply { mkdirs() }
            File(original, ".complete").writeText("2")
            File(original, "0000").writeBytes(byteArrayOf(1, 2, 3))
            val destination = File(base, "new")
            assertFalse(moveLegacyChapterWithoutReplacing(original, destination, base))
            assertTrue(File(original, "0000").isFile)
            assertFalse(destination.exists())
        } finally {
            base.deleteRecursively()
        }
    }
}
