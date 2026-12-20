package com.mangareader.app

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class DownloadDisplayUpdatesDeviceTest {
    @Test fun appChangesPatchDisplayButAFullRefreshFindsAnOutsideChange() = runBlocking {
        val app = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = kotlin.io.path.createTempDirectory(app.cacheDir.toPath(), "download-display-delta-").toFile()
        val context: Context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = dir
            override fun getCacheDir(): File = dir
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences("${dir.name}-$name", mode)
        }
        StorageLocation.invalidate()
        DownloadIndex.invalidate()
        try {
            fun item(label: String) = DownloadItem(
                "${dir.name}-source", "${dir.name}-$label", label, label, "${dir.name}-series-$label",
            )
            suspend fun current(): DownloadsLoadState = withTimeout(15_000L) {
                DownloadIndexCoordinator.request(context).first { it.complete }
                    .also { assertEquals(null, it.error) }
            }
            fun save(item: DownloadItem): File {
                DownloadPaths.register(context, item, "Fixture")
                val folder = Downloads.dirFor(context, item.chapterId).apply { assertTrue(mkdirs()) }
                val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
                try {
                    bitmap.eraseColor(Color.MAGENTA)
                    folder.resolve("0000.png").outputStream().use {
                        assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
                    }
                } finally {
                    bitmap.recycle()
                }
                Downloads.markComplete(context, item.chapterId, 1)
                DownloadIndex.record(context, item)
                return folder
            }
            fun DownloadsLoadState.ids() = items.orEmpty().flatMap { it.chapters }.map { it.chapterId }.toSet()
            val outside = item("outside")
            val outsideFolder = save(outside)
            val initial = current()
            assertEquals(setOf(outside.chapterId), initial.ids())
            val initialCapture = DownloadDisplayCache.read(context, DownloadStorageKey.current(context))?.capturedAt

            // No app event for this missing page. A broad re-check would drop the
            // unrelated row instead of preserving it until the next independent audit.
            assertTrue(outsideFolder.resolve("0000.png").delete())
            val added = item("new")
            val addedFolder = save(added)
            val afterAdd = current()
            assertEquals(setOf(outside.chapterId, added.chapterId), afterAdd.ids())
            assertEquals(initial.checkedAt, afterAdd.checkedAt)

            val last = added.copy(chapterId = "${dir.name}-last", chapterName = "last")
            val lastFolder = save(last)
            Downloads.delete(context, added.chapterId)
            assertFalse(addedFolder.exists())
            val afterDelete = current()
            assertEquals(setOf(outside.chapterId, last.chapterId), afterDelete.ids())
            val affectedSeries = afterDelete.items.orEmpty().single { it.seriesId == added.seriesId }
            DownloadIndex.deleteSeries(context, affectedSeries)
            assertFalse(lastFolder.exists())
            val afterSeriesDelete = current()
            assertEquals(setOf(outside.chapterId), afterSeriesDelete.ids())
            assertEquals(initial.checkedAt, afterSeriesDelete.checkedAt)
            val storage = DownloadStorageKey.current(context)
            val disk = DownloadDisplaySnapshotCodec.decode(
                dir.resolve("download-display-v1.json").readText(), storage, System.currentTimeMillis(),
            )
            assertEquals(afterSeriesDelete.items, disk?.items)
            assertEquals(initialCapture, disk?.capturedAt)
            val independent = auditDownloadStorage(
                listOf(DownloadAuditRoot(Downloads.downloadsRoot(context))),
                listOf(DownloadAuditBinding(outside.chapterId, outside.chapterId, outsideFolder)),
            )
            assertEquals(1, independent.count(DownloadAuditKind.INCOMPLETE))

            // Same invalidation as a pull-to-refresh. The missing data is still
            // detected, and neither audit nor delta deletes its retained identity.
            DownloadIndex.invalidate()
            assertTrue(current().ids().isEmpty())
            assertTrue(DownloadIndexStorage.readForRecovery(context).any { it.chapterId == outside.chapterId })
        } finally {
            DownloadPaths.forgetMany(context, listOf("${dir.name}-outside", "${dir.name}-new", "${dir.name}-last"))
            StorageLocation.invalidate()
            DownloadIndex.invalidate()
            dir.deleteRecursively()
        }
        Unit
    }
}
