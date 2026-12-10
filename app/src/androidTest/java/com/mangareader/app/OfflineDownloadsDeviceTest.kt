package com.mangareader.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** Device-backed local index regression. No HTTP requests, source extensions, or external storage. */
@RunWith(AndroidJUnit4::class)
class OfflineDownloadsDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun recoveryPersistsRecordsForTemporarilyMissingFolders() {
        val before = DownloadIndexStorage.read(context)
        val prefix = "recovery-device-" + UUID.randomUUID().toString()
        fun record(id: String) = DownloadIndexRecord(
            chapterId = "$prefix-$id", chapterName = id,
            sourceId = "offline-test-source", seriesId = prefix, title = "Recovery test",
            cover = "saved-cover",
        )
        val unavailable = record("unavailable")
        val concurrent = record("concurrent")
        val recovered = record("recovered")
        val directory = File(File(context.filesDir, StorageLocation.CHAPTERS),
            offlineKey(unavailable.chapterId))
        try {
            DownloadIndexStorage.write(context, before + unavailable)
            assertTrue(DownloadIndexStorage.update(context) { it + concurrent })
            assertTrue(DownloadIndexStorage.update(context) {
                mergeRecoveredDownloadRecords(it, listOf(recovered))
            })
            assertEquals(before + unavailable + concurrent + recovered,
                DownloadIndexStorage.read(context))

            // The saved record is not playable while its directory is missing,
            // but becomes visible again without recreating its index metadata.
            Downloads.invalidateCompletion()
            assertFalse(DownloadIndex.listIndexed(context).any { it.seriesId == prefix })
            assertTrue(directory.mkdirs())
            File(directory, "0000").writeBytes(byteArrayOf(1, 2, 3))
            File(directory, ".complete").writeText("1")
            Downloads.invalidateCompletion()
            val visible = DownloadIndex.listIndexed(context).single { it.seriesId == prefix }
            assertEquals(listOf(unavailable.chapterId), visible.chapters.map { it.chapterId })
            assertEquals("saved-cover", visible.cover)
        } finally {
            DownloadIndexStorage.write(context, before)
            directory.deleteRecursively()
            Downloads.invalidateCompletion()
        }
    }

    @Test fun selectedAndFallbackReadableFoldersAreBothVerified() {
        val before = DownloadIndexStorage.read(context)
        val previous = StorageLocation.chosen(context)
        val prefix = "multi-root-" + UUID.randomUUID().toString()
        val selected = File(context.cacheDir, prefix)
        val selectedRoot = File(StorageLocation.appFolderIn(selected), StorageLocation.DOWNLOADS)
        val internalRoot = File(context.filesDir, StorageLocation.DOWNLOADS)
        val records = listOf("selected", "internal").map { suffix ->
            DownloadIndexRecord(
                chapterId = "$prefix-$suffix", chapterName = suffix,
                sourceId = prefix, seriesId = prefix, title = prefix, cover = "",
            )
        }
        val folders = mutableListOf<File>()
        try {
            StorageLocation.set(context, selected)
            for ((index, record) in records.withIndex()) {
                val path = DownloadPaths.register(context, DownloadItem(
                    sourceId = record.sourceId, seriesId = record.seriesId,
                    seriesTitle = record.title, chapterId = record.chapterId,
                    chapterName = record.chapterName, cover = "",
                ), prefix)
                val folder = File(if (index == 0) selectedRoot else internalRoot, path)
                folders += folder
                assertTrue(folder.mkdirs())
                File(folder, "0000").writeBytes(byteArrayOf(1, 2, 3))
                File(folder, ".complete").writeText("1")
                File(folder, ".chapterid").writeText(record.chapterId)
            }
            DownloadIndexStorage.write(context, before + records)
            Downloads.invalidateCompletion()
            val visible = DownloadIndex.listIndexed(context).single { it.seriesId == prefix }
            assertEquals(records.map { it.chapterId }.toSet(),
                visible.chapters.map { it.chapterId }.toSet())

            // The inventory must count both indexed roots and a complete
            // physical folder that lacks a verified index binding.
            val orphan = File(selectedRoot, "$prefix/unlinked/Chapter")
            assertTrue(orphan.mkdirs())
            File(orphan, "0000").writeBytes(byteArrayOf(1, 2, 3))
            File(orphan, ".complete").writeText("1")
            File(orphan, ".chapterid").writeText("$prefix-unlinked")
            val audit = scanStoredDownloadStorage(context)
            val indexedPaths = folders.map { it.canonicalPath }.toSet()
            assertEquals(2, audit.folders.count {
                it.path in indexedPaths && it.kind == DownloadAuditKind.INDEXED_COMPLETE
            })
            val unlinked = audit.folders.single { it.path == orphan.canonicalPath }
            assertEquals(DownloadAuditKind.COMPLETE_UNLINKED, unlinked.kind)
            assertTrue(File(orphan, "0000").isFile)
            assertEquals(before + records, DownloadIndexStorage.read(context))

            // Simulate losing access to one chapter, then restoring the folder.
            val external = folders.first()
            val hidden = File(external.parentFile, "temporarily-unavailable")
            assertTrue(external.renameTo(hidden))
            try {
                Downloads.invalidateCompletion()
                assertEquals(listOf(records[1].chapterId),
                    DownloadIndex.listIndexed(context).single { it.seriesId == prefix }
                        .chapters.map { it.chapterId })
                assertEquals(before + records, DownloadIndexStorage.read(context))
            } finally {
                assertTrue(hidden.renameTo(external))
            }
            Downloads.invalidateCompletion()
            assertEquals(2, DownloadIndex.listIndexed(context).single { it.seriesId == prefix }
                .chapters.size)
        } finally {
            DownloadIndexStorage.write(context, before)
            DownloadPaths.forgetMany(context, records.map { it.chapterId })
            folders.forEach { it.deleteRecursively() }
            selected.deleteRecursively()
            File(internalRoot, prefix).deleteRecursively()
            if (previous == null) StorageLocation.clear(context)
            else StorageLocation.set(context, previous)
            Downloads.invalidateCompletion()
        }
    }

    @Test fun verifiedChapterAppearsWithoutNetworkAndMissingPageIsExcluded() {
        val before = DownloadIndexStorage.read(context)
        val chapterId = "offline-device-" + UUID.randomUUID().toString()
        val seriesId = "offline-series-" + UUID.randomUUID().toString()
        val directory = File(
            File(context.filesDir, StorageLocation.CHAPTERS),
            offlineKey(chapterId),
        )
        try {
            assertTrue(directory.mkdirs())
            File(directory, "0000").writeBytes(byteArrayOf(1, 2, 3))
            File(directory, ".complete").writeText("1")
            DownloadIndexStorage.write(
                context,
                before + DownloadIndexRecord(
                    chapterId = chapterId,
                    chapterName = "Offline test chapter",
                    sourceId = "offline-test-source",
                    seriesId = seriesId,
                    title = "Offline test series",
                    cover = "",
                ),
            )
            Downloads.invalidateCompletion()
            val visible = DownloadIndex.listIndexed(context)
            val entry = visible.single { it.seriesId == seriesId }
            assertEquals(listOf(chapterId), entry.chapters.map { it.chapterId })
            assertTrue(entry.sizeBytes > 0L)

            assertTrue(File(directory, "0000").delete())
            Downloads.invalidateCompletion()
            assertFalse(DownloadIndex.listIndexed(context).any { it.seriesId == seriesId })
        } finally {
            DownloadIndexStorage.write(context, before)
            directory.deleteRecursively()
            Downloads.invalidateCompletion()
        }
    }
}
