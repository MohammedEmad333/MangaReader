package com.mangareader.app

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.json.JSONArray
import org.junit.Test

class DownloadRecoveryAllowlistTest {
    private fun report(marker: String = "chapter-1", relative: String = "Source/Series/Chapter 1") = """
        Yomu download recovery dry-run
        Complete unlinked folders analyzed: 2
        Potentially recoverable by exact evidence: 1
        Needs review / ambiguous: 1

        Detailed folder analysis
        1. Path index chapter has no unique source/series owner
           Path: /local/downloads/Source/Unresolved/Chapter
           Relative path: Source/Unresolved/Chapter
           Marker ID: unresolved
        2. Exact chapter marker match
           Path: /local/downloads/Source/Series/Chapter 1
           Relative path: $relative
           Marker ID: $marker
           Candidate source ID: fixture-source
           Candidate series ID: series-1
           Candidate chapter ID: chapter-1
        A proposed match is diagnostic evidence only. This report does not apply recovery.
    """.trimIndent().encodeToByteArray()

    @Test fun requiresOriginalChecksumAndKeepsOriginalRowNumber() {
        val data = report()
        val parsed = parseReviewedDownloadReport(data, data.recoverySha256().uppercase())
        assertEquals(listOf(2), parsed.approved.map { it.number })
        assertEquals(setOf("/local/downloads/Source/Unresolved/Chapter"), parsed.excludedPaths)
        assertThrows(IllegalArgumentException::class.java) { parseReviewedDownloadReport(data, "0".repeat(64)) }
    }

    @Test fun rejectsMarkerMismatchAndUnsafeFolder() {
        for (data in listOf(report(marker = "different"), report(relative = "Source/../Chapter 1"))) {
            assertThrows(IllegalArgumentException::class.java) { parseReviewedDownloadReport(data, data.recoverySha256()) }
        }
    }

    private fun record(id: String = "chapter-1") = DownloadIndexRecord(id, "Chapter 1", "fixture-source", "series-1", "Series", "")

    @Test fun patchFillsCompatibleBlankOwnerAndKeepsOffListJsonAndUnknownFields() {
        val before = """[{"chapterId":"other","x":[1,2]},{"chapterId":"chapter-1","sourceId":"fixture-source","cover":"existing","x":true}]""".encodeToByteArray()
        val patch = planDownloadRecoveryPatch(before, listOf(record()))
        val rows = recoveryIndexRows(patch.bytes)
        assertEquals(recoveryIndexRows(before).first().toString(), rows.first().toString())
        assertEquals("existing", rows[1].getString("cover"))
        assertEquals("series-1", rows[1].getString("seriesId"))
        assertEquals(true, rows[1].getBoolean("x"))
        assertArrayEquals(patch.bytes, planDownloadRecoveryPatch(patch.bytes, listOf(record())).bytes)
        assertTrue(recoveryJsonEquivalent(JSONArray(before.decodeToString()),
            JSONArray(undoDownloadRecoveryPatch(patch.bytes, patch.edits).decodeToString())))
    }

    @Test fun patchRejectsConflictingOwnersAndDuplicateRows() {
        assertThrows(IllegalStateException::class.java) {
            planDownloadRecoveryPatch("""[{"chapterId":"chapter-1","sourceId":"other"}]""".encodeToByteArray(), listOf(record()))
        }
        assertThrows(IllegalStateException::class.java) {
            planDownloadRecoveryPatch("""[{"chapterId":"other"},{"chapterId":"other"}]""".encodeToByteArray(), listOf(record()))
        }
    }

    @Test fun laterUndoKeepsOtherChangesAndRejectsChangedRecoveredRow() {
        val before = "[]".encodeToByteArray()
        val patch = planDownloadRecoveryPatch(before, listOf(record()))
        val later = planDownloadRecoveryPatch(patch.bytes, listOf(record("new-unrelated"))).bytes
        val undone = undoDownloadRecoveryPatch(later, patch.edits)
        assertEquals(listOf("new-unrelated"), recoveryIndexRows(undone).map { it.getString("chapterId") })
        val conflict = later.decodeToString().replace("fixture-source", "edited-source").encodeToByteArray()
        assertThrows(IllegalStateException::class.java) { undoDownloadRecoveryPatch(conflict, patch.edits) }
    }
}
