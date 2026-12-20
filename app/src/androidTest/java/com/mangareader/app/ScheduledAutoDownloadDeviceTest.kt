package com.mangareader.app

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** No app Activity is launched; use a synthetic source with a real on-disk page and queue. */
@RunWith(AndroidJUnit4::class)
class ScheduledAutoDownloadDeviceTest {
    @Test fun stageAndSaveNewMangaWithoutOpeningYomu() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val series = Series("scheduled-device-test", "Scheduled test manga", null)
        val sourceId = "scheduled-device-source"
        val entry = LibraryEntry(series.id, sourceId, series.title, "", 1L)
        val old = Chapter("$sourceId/old", "Chapter 1")
        val cancelled = Chapter("$sourceId/cancelled", "Chapter 2")
        val new = Chapter("$sourceId/new", "Chapter 3")
        val source = object : Source {
            override val id = sourceId
            override val name = "Test manga source"
            override val supportsDownload = true
            override suspend fun listSeries() = listOf(series)
            override suspend fun listChapters(series: Series) = listOf(old, cancelled, new)
            override suspend fun loadPages(chapter: Chapter): List<File> {
                val dir = Downloads.dirFor(app, chapter.id)
                check(dir.isDirectory || dir.mkdirs()) { "Cannot create the synthetic chapter directory" }
                val page = File(dir, "0000.png")
                val bitmap = Bitmap.createBitmap(120, 170, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.BLUE)
                    page.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                } finally {
                    bitmap.recycle()
                }
                check(isUsableReaderPage(page)) { "The synthetic page is not a usable image" }
                Downloads.markComplete(app, chapter.id, 1)
                check(inspectOfflineChapter(dir).isComplete) { "The synthetic chapter failed its on-disk integrity check" }
                return listOf(page)
            }
        }
        val formerSchedule = ChapterUpdateSchedulePrefs.frequency(app)
        val formerEnabled = AutoDownloadPrefs.scheduledEnabled(app)
        val formerPause = DownloadQueue.paused
        val formerCbz = DownloadFormatPrefs.saveAsCbz(app)
        val invalidDir = File.createTempFile("queue-write-failure", ".tmp", app.cacheDir)
        val writeFailure = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = invalidDir
        }
        try {
            Library.add(app, entry)
            ChapterUpdateSchedulePrefs.setFrequency(app, ChapterUpdateFrequency.DAILY)
            AutoDownloadPrefs.setScheduledEnabled(app, true)
            assertNull(AutoDownloadPrefs.scheduledToken(app, sourceId, series.id))
            AutoDownloadPrefs.setEnabled(app, sourceId, series.id, true)
            DownloadFormatPrefs.setSaveAsCbz(app, false)
            val token = requireNotNull(AutoDownloadPrefs.scheduledToken(app, sourceId, series.id))
            fun observe(vararg chapters: Chapter) = DownloadQueue.recordAutoDiscovery(app, entry, source, series, chapters.toList(), token)
            assertTrue(observe(old))
            assertFalse(DownloadQueue.isQueued(old.id))
            // This wrapper intentionally makes its files directory unusable. StorageLocation
            // memoizes the resolved directory for the whole process, not per Context.
            // Verify the failed queue commit, then discard any cached wrapper directory
            // so the real transfer uses the app's ordinary storage again.
            val appBase = StorageLocation.base(app)
            try {
                assertFalse(DownloadQueue.recordAutoDiscovery(writeFailure, entry, source, series, listOf(old, cancelled), token))
            } finally {
                StorageLocation.invalidate()
            }
            assertEquals(appBase.canonicalFile, StorageLocation.base(app).canonicalFile)
            assertFalse(DownloadQueue.isQueued(cancelled.id))
            assertTrue(observe(old, cancelled))
            assertTrue(DownloadQueue.isQueued(cancelled.id))
            DownloadQueue.remove(app, cancelled.id)
            assertTrue(observe(old)) // A partial listing must not erase known IDs.
            assertTrue(observe(old, cancelled, new))
            val restored = requireNotNull(DownloadQueueStore.restore(app))
            assertEquals(listOf(new.id), restored.items.filter { it.sourceId == sourceId }.map { it.chapterId })
            assertNotNull(restored.autoCheckpoints[AutoDownloadPrefs.key(sourceId, series.id)])

            val runner = DownloadItemRunner(app, resolveSource = { id -> source.takeIf { it.id == id } }) {}
            suspend fun transfer(network: Boolean = true, storage: Boolean = true) =
                runScheduledAutoTransfer(app, runner::download, { network }, { storage })
            DownloadQueue.setPaused(app, true)
            assertEquals(AutoTransferResult.IDLE, transfer())
            assertFalse(Downloads.isComplete(app, new.id))
            DownloadQueue.setPaused(app, false)
            assertEquals(AutoTransferResult.WAITING, transfer(network = false))
            assertEquals(AutoTransferResult.WAITING, transfer(storage = false))

            val started = CompletableDeferred<Unit>()
            val interrupted = async {
                runScheduledAutoTransfer(app, {
                    started.complete(Unit)
                    awaitCancellation()
                }, { true }, { true })
            }
            withTimeout(5_000) { started.await() }
            DownloadQueue.setItemPaused(app, new.id, true)
            withTimeout(5_000) { interrupted.await() }
            assertTrue(DownloadQueue.isQueued(new.id))
            assertTrue(DownloadQueue.isItemPaused(new.id))
            DownloadQueue.setItemPaused(app, new.id, false)
            assertEquals(AutoTransferResult.DONE, transfer())
            val failure = DownloadQueue.failed.firstOrNull { it.item.chapterId == new.id }
            assertNull("Synthetic transfer failed: ${failure?.reason}", failure)
            assertTrue("Published chapter must be readable from the queue's storage", Downloads.isComplete(app, new.id))
            assertFalse(DownloadQueue.isQueued(new.id))
            assertFalse(Downloads.isComplete(app, cancelled.id))
            assertFalse(Downloads.isComplete(app, old.id))
        } finally {
            DownloadQueue.removeSeries(app, sourceId, series.id)
            DownloadQueue.setPaused(app, formerPause)
            Library.remove(app, sourceId, series.id)
            AutoDownloadPrefs.setEnabled(app, sourceId, series.id, false)
            AutoDownloadPrefs.setScheduledEnabled(app, formerEnabled)
            ChapterUpdateSchedulePrefs.setFrequency(app, formerSchedule)
            DownloadFormatPrefs.setSaveAsCbz(app, formerCbz)
            DownloadQueue.pruneAutoDownloads(app)
            StorageLocation.invalidate()
            Downloads.delete(app, new.id)
            invalidDir.delete()
        }
        Unit
    }
}
