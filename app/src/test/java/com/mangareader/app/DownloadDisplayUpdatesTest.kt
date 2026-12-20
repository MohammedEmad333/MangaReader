package com.mangareader.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Test

class DownloadDisplayUpdatesTest {
    @Test fun completionAndRepairOnlyInspectTheirOwnChapter() {
        val first = record("one")
        val adjacent = record("two")
        val other = record("elsewhere", source = "other")
        val added = record("new")
        val bytes = mapOf("one" to 10L, "two" to 20L, "elsewhere" to 25L)
        val initial = groupDownloadedRecords(listOf(first, adjacent, other)) { bytes.getValue(it) }
        val snapshot = checkNotNull(DownloadDisplayRows.fromAudit(initial, listOf(first, adjacent, other, added), bytes::get))
        assertEquals(1, snapshot.unverifiedCount)
        val inspected = mutableListOf<String>()
        val updated = snapshot.update(setOf("new"), listOf(first, adjacent, other, added)) { id ->
            inspected += id
            IndexedChapterInspection(true, 30L)
        }
        assertEquals(listOf("new"), inspected)
        assertEquals(listOf("one", "two", "new"), updated.items.first().chapters.map { it.chapterId })
        assertEquals(60L, updated.items.first().sizeBytes)
        assertEquals(0, updated.unverifiedCount)
        assertSame(initial.last(), updated.items.last())

        val repaired = updated.update(setOf("one"), listOf(first.copy(chapterName = "Updated"), adjacent, other, added)) { id ->
            assertEquals("one", id)
            IndexedChapterInspection(true, 15L)
        }
        assertEquals(65L, repaired.items.first().sizeBytes)
        assertEquals("Updated", repaired.items.first().chapters.first().name)
        assertSame(initial.last(), repaired.items.last())
    }

    @Test fun selectedChapterOfMixedStorageReceivesItsExactPageCountAndSize() {
        val loose = record("folder")
        val archive = record("cbz")
        val bytes = mapOf("folder" to 10L, "cbz" to 80L)
        val start = groupDownloadedRecordsWithEvidence(listOf(loose)) { IndexedChapterInspection(true, 10L, 4) }
        val rows = checkNotNull(DownloadDisplayRows.fromAudit(start, listOf(loose, archive), bytes::get))
        val changed = rows.update(setOf("cbz"), listOf(loose, archive)) { id ->
            assertEquals("cbz", id)
            IndexedChapterInspection(true, 80L, 18)
        }
        assertEquals(listOf(4, 18), changed.items.single().chapters.map { it.pageCount })
        assertEquals(listOf(10L, 80L), changed.items.single().chapters.map { it.sizeBytes })
        assertEquals(90L, changed.items.single().sizeBytes)
    }

    @Test fun deletionSubtractsExactBytesAndDropsEmptySeriesWithoutInspectingOtherFolders() {
        val first = record("one", cover = "discarded-cover")
        val last = record("two", cover = "surviving-cover")
        val unrelated = record("elsewhere", source = "other")
        val missing = record("unknown")
        val bytes = mapOf("one" to 11L, "two" to 35L, "elsewhere" to 25L)
        val initial = groupDownloadedRecords(listOf(first, last, unrelated)) { bytes.getValue(it) }
        val snapshot = checkNotNull(DownloadDisplayRows.fromAudit(initial, listOf(first, last, unrelated, missing), bytes::get))
        val afterOne = snapshot.update(setOf("one"), listOf(last, unrelated, missing)) { error("No folder read expected") }
        assertEquals(35L, afterOne.items.first().sizeBytes)
        assertEquals("surviving-cover", afterOne.items.first().cover)
        assertEquals(1, afterOne.unverifiedCount)
        val afterLast = afterOne.update(setOf("two", "unknown"), listOf(unrelated)) { error("No folder read expected") }
        assertSame(initial.last(), afterLast.items.single())
        assertEquals(0, afterLast.unverifiedCount)
    }

    @Test fun aRetainedRecordStaysVisibleIfItsFolderIsStillComplete() {
        val first = record("one")
        val items = groupDownloadedRecords(listOf(first)) { 12L }
        val snapshot = checkNotNull(DownloadDisplayRows.fromAudit(items, listOf(first)) { 12L })
        val stillPresent = snapshot.update(setOf("one"), listOf(first)) { IndexedChapterInspection(true, 12L) }
        assertEquals(items, stillPresent.items)
        val missing = snapshot.update(setOf("one"), listOf(first)) { IndexedChapterInspection(false, 0L) }
        assertEquals(emptyList<DownloadedSeries>(), missing.items)
        assertEquals(1, missing.unverifiedCount)
    }

    @Test fun coalescesKnownChangesAndRejectsStaleRevisionsUnknownChangesAndGaps() {
        val changes = DownloadIndexChanges(maxEvents = 2)
        changes.advance(setOf("old", "one"))
        changes.advance(setOf("one", "two"))
        assertEquals(setOf("old", "one", "two"), changes.targets(0, 2))
        assertNull(changes.targets(0, 1))
        changes.advance(setOf("three"))
        assertNull(changes.targets(0, 3))
        assertEquals(setOf("one", "two", "three"), changes.targets(1, 3))
        changes.advance(null)
        changes.advance(setOf("new"))
        assertNull(changes.targets(3, 5))
        assertEquals(setOf("new"), changes.targets(4, 5))
        assertEquals(emptySet<String>(), changes.targets(5, 5))
    }

    private fun record(id: String, source: String = "source", cover: String = "") =
        DownloadIndexRecord(id, id, source, "series", "Series", cover)
}
