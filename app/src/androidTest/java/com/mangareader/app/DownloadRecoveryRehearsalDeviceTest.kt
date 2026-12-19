package com.mangareader.app

import android.Manifest
import android.content.pm.PackageManager.PERMISSION_DENIED
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DownloadRecoveryRehearsalDeviceTest {
    @Test fun syntheticAuditExportPilotOfflineUndoAndEndMaintenance() {
        assumeTrue(BuildConfig.REHEARSAL)
        val app = InstrumentationRegistry.getInstrumentation().targetContext.applicationContext
        val files = app.filesDir.canonicalFile
        assertEquals("com.mangareader.app.rehearsal", app.packageName)
        assertEquals("Yomu Rehearsal", app.applicationInfo.loadLabel(app.packageManager).toString())
        assertEquals(PERMISSION_DENIED, app.checkSelfPermission(Manifest.permission.INTERNET))
        assertEquals(PERMISSION_DENIED, app.checkSelfPermission(Manifest.permission.WRITE_EXTERNAL_STORAGE))
        assertEquals(files, StorageLocation.base(app))
        assertTrue(DownloadQueue.paused)
        DownloadQueue.setPaused(app, false)
        assertTrue(DownloadQueue.paused)
        assertTrue(DownloadIndex.list(app).isEmpty())

        val audit = scanStoredDownloadStorage(app)
        assertTrue(audit.bindingsAvailable)
        assertEquals(1, audit.count(DownloadAuditKind.COMPLETE_UNLINKED))
        assertEquals(0, audit.count(DownloadAuditKind.INDEXED_COMPLETE))
        val dryRun = buildDownloadRecoveryDryRun(app, audit)
        assertEquals(1, dryRun.entries.size)
        assertEquals(1, dryRun.count(DownloadRecoveryDisposition.EXACT_MARKER_MATCH))
        val reportFile = writeDownloadRecoveryDryRunFile(app, dryRun)
        val reportBytes = reportFile.readBytes()
        assertThrows(IllegalArgumentException::class.java) { parseReviewedDownloadReport(reportBytes, "0".repeat(64)) }
        val report = parseReviewedDownloadReport(reportBytes, reportBytes.recoverySha256())
        val row = report.approved.single()
        assertEquals(1, row.number)
        assertEquals(REHEARSAL_CHAPTER_ID, row.chapterId)
        assertEquals(rehearsalChapterFolder(app).path, row.path)
        assertTrue(report.excludedPaths.isEmpty())
        assertThrows(RecoveryStop::class.java) {
            ReviewedDownloadRecovery(app, report.copy(approved = listOf(row.copy(path = "/sdcard/Yomu/real"))))
        }
        val writer = ReviewedDownloadRecovery(app, report)
        DownloadIndex.beginReviewedRecovery()
        try {
            val before = writer.preflight {}
            assertArrayEquals("[]".encodeToByteArray(), before.index)
            assertEquals(emptySet<Int>(), before.indexed)
            val pass = "test-only-123".toCharArray()
            val encrypted = writer.exportPayload(before, pass.copyOf())
            val restored = JSONObject(BackupEnvelope.open(encrypted, pass) { null }.decodeToString())
            assertEquals("[]", restored.getString("downloads_index.json"))
            assertEquals(before.paths.decodeToString(), restored.getString("download_paths.json"))
            val preview = previewReviewedDownloadWrite(before, listOf(1))
            assertEquals(listOf(REHEARSAL_CHAPTER_ID), preview.patch.edits.map { it.id })
            val after = writer.apply(preview, 1, encrypted.recoverySha256()) {}
            assertEquals(setOf(1), after.indexed)
            before.verifyUnchanged(after, preview.patch.bytes)
            val page = verifyRecoveryPage(row)
            try {
                assertEquals(256, page.width)
                assertEquals(320, page.height)
                assertEquals(android.graphics.Color.rgb(29, 210, 189), page.getPixel(128, 119))
            } finally { page.recycle() }
            val journal = writer.latestJournal(after)
            assertNotNull(journal)
            assertTrue(writer.undo(requireNotNull(journal)) {})
            val undone = writer.preflight {}
            before.verifyUnchanged(undone)
            assertEquals(emptySet<Int>(), undone.indexed)
            writer.markVerified(undone) {}
            assertFalse(reviewedRecoveryHasPendingJournal(app))
        } finally {
            DownloadIndex.endReviewedRecovery()
        }
        assertTrue(DownloadIndex.list(app).isEmpty())
        initializeDownloadRecoveryRehearsal(app)
        assertTrue(File(files, "reviewed-download-recovery").listFiles().orEmpty().isNotEmpty())
        assertEquals(1, scanStoredDownloadStorage(app).count(DownloadAuditKind.COMPLETE_UNLINKED))
    }
}
