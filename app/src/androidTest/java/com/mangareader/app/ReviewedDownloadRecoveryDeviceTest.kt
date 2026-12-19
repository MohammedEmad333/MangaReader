package com.mangareader.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test
import org.junit.runner.RunWith

/** AtomicFile and Android's org.json implementation, against synthetic temporary files only. */
@RunWith(AndroidJUnit4::class)
class ReviewedDownloadRecoveryDeviceTest {
    @Test fun atomicPilotReadBackAndRollbackKeepPathAndMarkersUntouched() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = kotlin.io.path.createTempDirectory(context.cacheDir.canonicalFile.toPath()).toFile()
        try {
            val index = File(root, "downloads_index.json")
            val paths = File(root, "download_paths.json").apply { writeText("{}") }
            val folder = File(root, "fixture").apply { mkdir() }
            val marker = File(folder, ".chapterid").apply { writeText("pilot") }
            val completion = File(folder, ".complete").apply { writeText("1") }
            val page = File(folder, "0000").apply { writeBytes(byteArrayOf(1, 2, 3)) }
            val baseline = """[{"chapterId":"keep","future":9}]""".encodeToByteArray()
            DownloadIndexStorage.writeAtomic(index, baseline)
            val patch = planDownloadRecoveryPatch(settledRecoveryFile(index), listOf(
                DownloadIndexRecord("pilot", "Chapter 1", "source", "series", "Title", ""),
            ))
            val journal = RecoveryJournal("report", baseline, patch.bytes, paths.readBytes().recoverySha256(),
                mapOf(folder.path to "digest"), patch.edits, listOf(129))
            val log = File(root, "pilot-journal.json")
            DownloadIndexStorage.writeAtomic(log, journal.encode())
            val reopened = RecoveryJournal.decode(settledRecoveryFile(log))
            DownloadIndexStorage.writeAtomic(index, reopened.after)
            assertArrayEquals(patch.bytes, settledRecoveryFile(index))
            assertEquals(2, recoveryIndexRows(settledRecoveryFile(index)).size)
            DownloadIndexStorage.writeAtomic(index, reopened.before)
            assertArrayEquals(baseline, settledRecoveryFile(index))
            assertEquals("{}", paths.readText())
            assertEquals("pilot", marker.readText())
            assertEquals("1", completion.readText())
            assertArrayEquals(byteArrayOf(1, 2, 3), page.readBytes())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test fun inspectionLeavesInterruptedAtomicSidecarInPlace() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val root = kotlin.io.path.createTempDirectory(context.cacheDir.canonicalFile.toPath()).toFile()
        try {
            val index = File(root, "downloads_index.json").apply { writeText("[]") }
            val scratch = File(root, "downloads_index.json.new").apply { writeText("partial") }
            assertThrows(RecoveryStop::class.java) { settledRecoveryFile(index) }
            assertEquals("[]", index.readText())
            assertEquals("partial", scratch.readText())
        } finally {
            root.deleteRecursively()
        }
    }
}
