package com.mangareader.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadRecoveryDryRunTest {
    private val candidate = DownloadRecoveryCandidate(
        sourceId = "source-id",
        seriesId = "series-id",
        chapterId = "chapter-id",
        sourceNames = setOf("Source"),
        seriesTitles = setOf("Series"),
        chapterNames = setOf("Chapter 1"),
    )

    private fun target(
        path: String = "/downloads/Source/Series/Chapter 1",
        relative: String? = "Source/Series/Chapter 1",
        markerPresent: Boolean = false,
        markerId: String? = null,
    ) = DownloadRecoveryTarget(path, relative, 1024, 12, markerPresent, markerId)

    private fun analyze(
        targets: List<DownloadRecoveryTarget>,
        candidates: List<DownloadRecoveryCandidate> = listOf(candidate),
        paths: Map<String, String> = emptyMap(),
        markerCounts: Map<String, Int> = emptyMap(),
    ) = analyzeDownloadRecoveryTargets(
        targets, candidates, paths, markerCounts,
        indexReadable = true, pathMapAvailable = true,
    )

    @Test fun exactUniqueMarkerIsTheStrongestMatch() {
        val report = analyze(listOf(target(markerPresent = true, markerId = "chapter-id")))
        val entry = report.entries.single()
        assertEquals(DownloadRecoveryDisposition.EXACT_MARKER_MATCH, entry.disposition)
        assertEquals("chapter-id", entry.candidate?.chapterId)
        assertEquals(1, report.proposedCount)
    }

    @Test fun duplicateAndInvalidMarkersAreNeverProposed() {
        val duplicate = analyze(
            listOf(target(markerPresent = true, markerId = "chapter-id")),
            markerCounts = mapOf("chapter-id" to 2),
        ).entries.single()
        assertEquals(DownloadRecoveryDisposition.DUPLICATE_MARKER, duplicate.disposition)

        val invalid = analyze(listOf(target(markerPresent = true, markerId = null))).entries.single()
        assertEquals(DownloadRecoveryDisposition.INVALID_MARKER, invalid.disposition)
        assertEquals(0, analyze(listOf(target(markerPresent = true, markerId = null))).proposedCount)
    }

    @Test fun unknownMarkerDoesNotFallBackToAnUnrelatedNameMatch() {
        val entry = analyze(
            listOf(target(markerPresent = true, markerId = "unknown-id")),
        ).entries.single()
        assertEquals(DownloadRecoveryDisposition.UNKNOWN_MARKER, entry.disposition)
        assertNull(entry.candidate)
    }

    @Test fun uniqueSanitizedPathMatchIsProposedWithoutWritingAnything() {
        val report = analyze(listOf(target()))
        assertEquals(DownloadRecoveryDisposition.UNIQUE_PATH_MATCH, report.entries.single().disposition)
        assertEquals(1, report.proposedCount)
    }

    @Test fun samePathMatchingTwoChapterIdentitiesIsAmbiguous() {
        val other = candidate.copy(chapterId = "another-id")
        val entry = analyze(listOf(target()), listOf(candidate, other)).entries.single()
        assertEquals(DownloadRecoveryDisposition.AMBIGUOUS, entry.disposition)
        assertEquals(0, analyze(listOf(target()), listOf(candidate, other)).proposedCount)
    }

    @Test fun oneCandidateMatchingMultiplePhysicalFoldersIsAmbiguous() {
        val report = analyze(listOf(
            target(path = "/root-a/Source/Series/Chapter 1"),
            target(path = "/root-b/Source/Series/Chapter 1"),
        ))
        assertEquals(2, report.count(DownloadRecoveryDisposition.AMBIGUOUS_MULTIPLE_FOLDERS))
        assertEquals(0, report.proposedCount)
    }

    @Test fun exactMarkerWithDifferentSourceOrSeriesPathIsBlocked() {
        val entry = analyze(
            listOf(target(
                path = "/downloads/Other/Series/Chapter 1",
                relative = "Other/Series/Chapter 1",
                markerPresent = true,
                markerId = "chapter-id",
            )),
        ).entries.single()
        assertEquals(DownloadRecoveryDisposition.MARKER_OWNER_PATH_CONFLICT, entry.disposition)
        assertEquals(0, analyze(
            listOf(target(
                relative = "Other/Series/Chapter 1",
                markerPresent = true,
                markerId = "chapter-id",
            )),
        ).proposedCount)
    }

    @Test fun existingPathMappingToAnotherFolderBlocksProposal() {
        val entry = analyze(
            listOf(target()),
            paths = mapOf("chapter-id" to "Source/Series/Older folder"),
        ).entries.single()
        assertEquals(DownloadRecoveryDisposition.EXISTING_MAPPING_CONFLICT, entry.disposition)
    }

    @Test fun sourceAndSeriesOnlyMatchIsReportedSeparately() {
        val entry = analyze(
            listOf(target(relative = "Source/Series/Unexpected chapter folder")),
        ).entries.single()
        assertEquals(DownloadRecoveryDisposition.SERIES_MATCH_ONLY, entry.disposition)
    }

    @Test fun unsupportedLayoutWithoutMarkerIsNotGuessed() {
        val entry = analyze(listOf(target(relative = "9f2a1c-hash"))).entries.single()
        assertEquals(DownloadRecoveryDisposition.UNSUPPORTED_LAYOUT, entry.disposition)
    }

    @Test fun markerCanDisambiguateSameChapterIdAcrossSourcesUsingPathOwner() {
        val other = candidate.copy(
            sourceId = "other-source",
            seriesId = "other-series",
            sourceNames = setOf("Other"),
            seriesTitles = setOf("Different"),
        )
        val entry = analyze(
            listOf(target(markerPresent = true, markerId = "chapter-id")),
            listOf(candidate, other),
            markerCounts = mapOf("chapter-id" to 1),
        ).entries.single()
        assertEquals(DownloadRecoveryDisposition.EXACT_MARKER_MATCH, entry.disposition)
        assertEquals("source-id", entry.candidate?.sourceId)
    }

    @Test fun reportIncludesEveryFolderAndReadOnlyDisclaimer() {
        val targets = (0 until 306).map { index ->
            target(
                path = "/downloads/Source/Series/Chapter $index",
                relative = "Source/Series/Chapter $index",
            )
        }
        val report = analyze(targets, candidates = emptyList())
        val text = report.toPlainText()
        assertEquals(306, report.entries.size)
        assertTrue(text.contains("Complete unlinked folders analyzed: 306"))
        assertTrue(text.contains("READ ONLY"))
        assertTrue(text.contains("Chapter 0"))
        assertTrue(text.contains("Chapter 305"))
        assertTrue(text.contains("does not apply recovery"))
        assertEquals(306, report.reviewCount)
    }
}
