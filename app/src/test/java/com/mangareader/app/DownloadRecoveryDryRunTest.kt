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
        unresolved: Set<String> = emptySet(),
    ) = analyzeDownloadRecoveryTargets(
        targets, candidates, paths, markerCounts,
        indexReadable = true, pathMapAvailable = true,
        pathIndexUnresolvedIds = unresolved,
    )

    @Test fun exactUniqueMarkerIsTheStrongestMatch() {
        val report = analyze(listOf(target(markerPresent = true, markerId = "chapter-id")))
        val entry = report.entries.single()
        assertEquals(DownloadRecoveryDisposition.EXACT_MARKER_MATCH, entry.disposition)
        assertEquals("chapter-id", entry.candidate?.chapterId)
        assertEquals(1, report.proposedCount)
    }

    @Test fun pathIndexRecoversMarkerIdentityWithoutDownloadIndexOrChapterCache() {
        val snapshot = DownloadPathIndexSnapshot(
            fileExists = true,
            readable = true,
            sources = mapOf("source-id" to "Source"),
            series = mapOf("source-id|series-id" to "Series"),
            chapters = mapOf("chapter-id" to "Source/Series/Chapter 1"),
        )
        val resolved = resolveDownloadPathIndexCandidates(snapshot)
        assertEquals(1, resolved.candidates.size)
        val candidate = resolved.candidates.single()
        assertEquals("source-id", candidate.sourceId)
        assertEquals("series-id", candidate.seriesId)
        assertEquals("chapter-id", candidate.chapterId)
        val report = analyze(
            listOf(target(markerPresent = true, markerId = "chapter-id")),
            candidates = resolved.candidates,
            paths = snapshot.chapters,
        )
        assertEquals(DownloadRecoveryDisposition.EXACT_MARKER_MATCH, report.entries.single().disposition)
        assertTrue(report.entries.single().evidence.contains("download_paths.json"))
    }

    @Test fun duplicateSourceOrSeriesFolderOwnersRemainUnresolved() {
        val duplicateSource = resolveDownloadPathIndexCandidates(
            DownloadPathIndexSnapshot(
                true, true,
                mapOf("source-a" to "Source", "source-b" to "Source"),
                mapOf("source-a|series-id" to "Series"),
                mapOf("chapter-id" to "Source/Series/Chapter 1"),
            ),
        )
        assertTrue(duplicateSource.candidates.isEmpty())
        assertEquals(setOf("chapter-id"), duplicateSource.unresolvedChapterIds)

        val duplicateSeries = resolveDownloadPathIndexCandidates(
            DownloadPathIndexSnapshot(
                true, true,
                mapOf("source-id" to "Source"),
                mapOf("source-id|series-a" to "Series", "source-id|series-b" to "Series"),
                mapOf("chapter-id" to "Source/Series/Chapter 1"),
            ),
        )
        assertTrue(duplicateSeries.candidates.isEmpty())
        assertEquals(setOf("chapter-id"), duplicateSeries.unresolvedChapterIds)
    }

    @Test fun missingSourceOwnerIsReportedSeparately() {
        val resolved = resolveDownloadPathIndexCandidates(
            DownloadPathIndexSnapshot(
                true, true,
                emptyMap(),
                mapOf("source-id|series-id" to "Series"),
                mapOf("chapter-id" to "Source/Series/Chapter 1"),
            ),
        )
        val diagnostic = resolved.diagnosticsByChapterId.getValue("chapter-id")
        assertEquals(DownloadPathIndexResolutionIssue.SOURCE_OWNER_MISSING, diagnostic.issue)
        assertTrue(diagnostic.describe().contains("Source"))
    }

    @Test fun duplicateSourceOwnersAreReportedWithEveryOwner() {
        val resolved = resolveDownloadPathIndexCandidates(
            DownloadPathIndexSnapshot(
                true, true,
                mapOf("source-a" to "Source", "source-b" to "Source"),
                mapOf("source-a|series-id" to "Series"),
                mapOf("chapter-id" to "Source/Series/Chapter 1"),
            ),
        )
        val diagnostic = resolved.diagnosticsByChapterId.getValue("chapter-id")
        assertEquals(DownloadPathIndexResolutionIssue.SOURCE_OWNER_AMBIGUOUS, diagnostic.issue)
        assertEquals(listOf("source-a", "source-b"), diagnostic.matchingSourceIds)
    }

    @Test fun missingSeriesOwnerIsReportedAfterUniqueSourceResolution() {
        val resolved = resolveDownloadPathIndexCandidates(
            DownloadPathIndexSnapshot(
                true, true,
                mapOf("source-id" to "Source"),
                emptyMap(),
                mapOf("chapter-id" to "Source/Series/Chapter 1"),
            ),
        )
        val diagnostic = resolved.diagnosticsByChapterId.getValue("chapter-id")
        assertEquals(DownloadPathIndexResolutionIssue.SERIES_OWNER_MISSING, diagnostic.issue)
        assertEquals("source-id", diagnostic.sourceId)
    }

    @Test fun duplicateSeriesOwnersAreReportedWithEverySeriesId() {
        val resolved = resolveDownloadPathIndexCandidates(
            DownloadPathIndexSnapshot(
                true, true,
                mapOf("source-id" to "Source"),
                mapOf("source-id|series-a" to "Series", "source-id|series-b" to "Series"),
                mapOf("chapter-id" to "Source/Series/Chapter 1"),
            ),
        )
        val diagnostic = resolved.diagnosticsByChapterId.getValue("chapter-id")
        assertEquals(DownloadPathIndexResolutionIssue.SERIES_OWNER_AMBIGUOUS, diagnostic.issue)
        assertEquals(listOf("series-a", "series-b"), diagnostic.matchingSeriesIds)
    }

    @Test fun malformedPathIndexChapterPathHasAnExplicitDiagnostic() {
        val resolved = resolveDownloadPathIndexCandidates(
            DownloadPathIndexSnapshot(
                true, true,
                mapOf("source-id" to "Source"),
                mapOf("source-id|series-id" to "Series"),
                mapOf("chapter-id" to "Source/../Chapter 1"),
            ),
        )
        assertEquals(
            DownloadPathIndexResolutionIssue.INVALID_CHAPTER_PATH,
            resolved.diagnosticsByChapterId.getValue("chapter-id").issue,
        )
    }

    @Test fun missingSourceOwnerUsesOneUniquePersistedSourceNameAndLibrarySeries() {
        val chapterId = "chapter-id-without-source-prefix"
        val snapshot = DownloadPathIndexSnapshot(
            true, true,
            emptyMap(),
            emptyMap(),
            mapOf(chapterId to "Source/Series/Chapter 1"),
        )
        val resolution = resolveDownloadPathIndexCandidates(snapshot)
        val supplemental = resolveSupplementalDownloadPathIndexCandidates(
            snapshot,
            resolution,
            mapOf("source-id" to "Source"),
            listOf(LibraryEntry("series-id", "source-id", "Series", "", 0L)),
        )
        assertEquals(1, supplemental.size)
        val candidate = supplemental.getValue(chapterId)
        assertEquals("source-id", candidate.sourceId)
        assertEquals("series-id", candidate.seriesId)
        assertTrue(candidate.evidenceSources.contains("supplemental owner evidence"))
        val report = analyze(
            listOf(target(markerPresent = true, markerId = chapterId)),
            candidates = listOf(candidate),
            paths = snapshot.chapters,
            unresolved = resolution.unresolvedChapterIds - supplemental.keys,
        )
        assertEquals(DownloadRecoveryDisposition.EXACT_MARKER_MATCH, report.entries.single().disposition)
    }

    @Test fun missingSourceOwnerRemainsUnresolvedWhenPersistedSourceNamesCollide() {
        val chapterId = "chapter-id"
        val snapshot = DownloadPathIndexSnapshot(
            true, true,
            emptyMap(), emptyMap(),
            mapOf(chapterId to "Source/Series/Chapter 1"),
        )
        val resolution = resolveDownloadPathIndexCandidates(snapshot)
        val supplemental = resolveSupplementalDownloadPathIndexCandidates(
            snapshot,
            resolution,
            mapOf("source-a" to "Source", "source-b" to "Source"),
            listOf(LibraryEntry("series-id", "source-a", "Series", "", 0L)),
        )
        assertTrue(supplemental.isEmpty())
    }

    @Test fun missingSeriesOwnerRequiresOneSourceQualifiedLibraryTitleMatch() {
        val chapterId = "chapter-id"
        val snapshot = DownloadPathIndexSnapshot(
            true, true,
            mapOf("source-id" to "Source"),
            emptyMap(),
            mapOf(chapterId to "Source/Series/Chapter 1"),
        )
        val resolution = resolveDownloadPathIndexCandidates(snapshot)
        val library = listOf(LibraryEntry("series-id", "source-id", "Series", "", 0L))
        val supplemental = resolveSupplementalDownloadPathIndexCandidates(
            snapshot, resolution, emptyMap(), library,
        )
        assertEquals("series-id", supplemental.getValue(chapterId).seriesId)

        val ambiguous = resolveSupplementalDownloadPathIndexCandidates(
            snapshot,
            resolution,
            emptyMap(),
            library + LibraryEntry("other-series", "source-id", "Series", "", 0L),
        )
        assertTrue(ambiguous.isEmpty())
    }

    @Test fun supplementalOwnerEvidenceNeverOverridesAmbiguousOrInvalidPathOwners() {
        val chapterId = "chapter-id"
        val ambiguousSnapshot = DownloadPathIndexSnapshot(
            true, true,
            mapOf("source-a" to "Source", "source-b" to "Source"),
            emptyMap(),
            mapOf(chapterId to "Source/Series/Chapter 1"),
        )
        val ambiguousResolution = resolveDownloadPathIndexCandidates(ambiguousSnapshot)
        assertTrue(resolveSupplementalDownloadPathIndexCandidates(
            ambiguousSnapshot,
            ambiguousResolution,
            mapOf("source-a" to "Source"),
            listOf(LibraryEntry("series-id", "source-a", "Series", "", 0L)),
        ).isEmpty())

        val invalidSnapshot = ambiguousSnapshot.copy(
            sources = emptyMap(),
            chapters = mapOf(chapterId to "Source/../Chapter 1"),
        )
        val invalidResolution = resolveDownloadPathIndexCandidates(invalidSnapshot)
        assertTrue(resolveSupplementalDownloadPathIndexCandidates(
            invalidSnapshot,
            invalidResolution,
            mapOf("source-a" to "Source"),
            listOf(LibraryEntry("series-id", "source-a", "Series", "", 0L)),
        ).isEmpty())
    }

    @Test fun unresolvedOwnerDiagnosticsDistinguishMissingAndUnmatchedSourceNames() {
        val chapterId = "chapter-id"
        val snapshot = DownloadPathIndexSnapshot(
            true, true, emptyMap(), emptyMap(),
            mapOf(chapterId to "Source/Series/Chapter 1"),
        )
        val resolution = resolveDownloadPathIndexCandidates(snapshot)

        val missing = diagnoseUnresolvedDownloadPathIndexOwners(
            snapshot, resolution, emptyMap(), emptyList(),
        ).getValue(chapterId)
        assertEquals(DownloadRecoveryUnresolvedReason.SOURCE_NAME_NOT_RECORDED, missing.reason)

        val unmatched = diagnoseUnresolvedDownloadPathIndexOwners(
            snapshot, resolution, mapOf("source-id" to "Different Source"), emptyList(),
        ).getValue(chapterId)
        assertEquals(DownloadRecoveryUnresolvedReason.SOURCE_NAME_DOES_NOT_MATCH_FOLDER, unmatched.reason)
    }

    @Test fun unresolvedOwnerDiagnosticsReportAmbiguousSourceNames() {
        val chapterId = "chapter-id"
        val snapshot = DownloadPathIndexSnapshot(
            true, true, emptyMap(), emptyMap(),
            mapOf(chapterId to "Source/Series/Chapter 1"),
        )
        val resolution = resolveDownloadPathIndexCandidates(snapshot)
        val diagnostic = diagnoseUnresolvedDownloadPathIndexOwners(
            snapshot,
            resolution,
            mapOf("source-a" to "Source", "source-b" to "Source"),
            emptyList(),
        ).getValue(chapterId)
        assertEquals(DownloadRecoveryUnresolvedReason.SOURCE_NAME_AMBIGUOUS, diagnostic.reason)
        assertEquals(listOf("source-a", "source-b"), diagnostic.matchingSourceIds)
    }

    @Test fun unresolvedOwnerDiagnosticsDistinguishMissingAndUnmatchedLibrarySeries() {
        val chapterId = "chapter-id"
        val snapshot = DownloadPathIndexSnapshot(
            true, true, mapOf("source-id" to "Source"), emptyMap(),
            mapOf(chapterId to "Source/Series/Chapter 1"),
        )
        val resolution = resolveDownloadPathIndexCandidates(snapshot)

        val missing = diagnoseUnresolvedDownloadPathIndexOwners(
            snapshot, resolution, emptyMap(), emptyList(),
        ).getValue(chapterId)
        assertEquals(DownloadRecoveryUnresolvedReason.LIBRARY_HAS_NO_SERIES_FOR_SOURCE, missing.reason)

        val unmatched = diagnoseUnresolvedDownloadPathIndexOwners(
            snapshot,
            resolution,
            emptyMap(),
            listOf(LibraryEntry("other-series", "source-id", "Different Series", "", 0L)),
        ).getValue(chapterId)
        assertEquals(DownloadRecoveryUnresolvedReason.LIBRARY_SERIES_TITLE_NOT_MATCHED, unmatched.reason)
    }

    @Test fun unresolvedOwnerDiagnosticsReportSourceAlreadyMappedElsewhere() {
        val chapterId = "chapter-id"
        val snapshot = DownloadPathIndexSnapshot(
            true, true,
            mapOf("source-id" to "Different Source"),
            emptyMap(),
            mapOf(chapterId to "Source/Series/Chapter 1"),
        )
        val resolution = resolveDownloadPathIndexCandidates(snapshot)
        val diagnostic = diagnoseUnresolvedDownloadPathIndexOwners(
            snapshot, resolution,
            mapOf("source-id" to "Source"),
            emptyList(),
        ).getValue(chapterId)
        assertEquals(
            DownloadRecoveryUnresolvedReason.SOURCE_ID_ALREADY_MAPPED_ELSEWHERE,
            diagnostic.reason,
        )
    }

    @Test fun unresolvedOwnerDiagnosticsReportCandidateThatSupplementalResolverCannotEmit() {
        val chapterId = "chapter-id"
        val snapshot = DownloadPathIndexSnapshot(
            true, true, emptyMap(), emptyMap(),
            mapOf(chapterId to "Source/Series/Chapter 1"),
        )
        val resolution = resolveDownloadPathIndexCandidates(snapshot)
        val diagnostic = diagnoseUnresolvedDownloadPathIndexOwners(
            snapshot, resolution,
            mapOf("source-id" to "Source"),
            listOf(LibraryEntry("series-id", "source-id", "Series", "", 0L)),
        ).getValue(chapterId)
        assertEquals(
            DownloadRecoveryUnresolvedReason.SUPPLEMENTAL_MATCH_NOT_PRODUCED,
            diagnostic.reason,
        )
    }

    @Test fun unresolvedOwnerDiagnosticsReportAmbiguousAndStaleSeriesMappings() {
        val chapterId = "chapter-id"
        val snapshot = DownloadPathIndexSnapshot(
            true, true, mapOf("source-id" to "Source"), emptyMap(),
            mapOf(chapterId to "Source/Series/Chapter 1"),
        )
        val resolution = resolveDownloadPathIndexCandidates(snapshot)
        val library = listOf(
            LibraryEntry("series-a", "source-id", "Series", "", 0L),
            LibraryEntry("series-b", "source-id", "Series", "", 0L),
        )
        val ambiguous = diagnoseUnresolvedDownloadPathIndexOwners(
            snapshot, resolution, emptyMap(), library,
        ).getValue(chapterId)
        assertEquals(DownloadRecoveryUnresolvedReason.LIBRARY_SERIES_TITLE_AMBIGUOUS, ambiguous.reason)
        assertEquals(listOf("series-a", "series-b"), ambiguous.matchingSeriesIds)

        val staleSnapshot = snapshot.copy(
            series = mapOf("source-id|series-a" to "Older folder"),
        )
        val stale = diagnoseUnresolvedDownloadPathIndexOwners(
            staleSnapshot,
            resolveDownloadPathIndexCandidates(staleSnapshot),
            emptyMap(),
            listOf(library.first()),
        ).getValue(chapterId)
        assertEquals(DownloadRecoveryUnresolvedReason.SERIES_ID_ALREADY_MAPPED, stale.reason)
    }

    @Test fun unresolvedPathIndexOwnerBlocksAWeakerCacheOnlyGuess() {
        val report = analyze(
            listOf(target(markerPresent = true, markerId = "chapter-id")),
            candidates = listOf(candidate),
            unresolved = setOf("chapter-id"),
        )
        assertEquals(DownloadRecoveryDisposition.PATH_INDEX_OWNER_UNRESOLVED, report.entries.single().disposition)
        assertEquals(0, report.proposedCount)
    }

    @Test fun pathIndexMappingToAnotherPathBlocksAnExactMarkerMatch() {
        val report = analyze(
            listOf(target(markerPresent = true, markerId = "chapter-id")),
            paths = mapOf("chapter-id" to "Source/Series/Older chapter folder"),
        )
        assertEquals(DownloadRecoveryDisposition.EXISTING_MAPPING_CONFLICT, report.entries.single().disposition)
    }

    @Test fun markerConflictingWithAnotherIdentityMappedToTheSameFolderIsBlocked() {
        val report = analyze(
            listOf(target(markerPresent = true, markerId = "chapter-id")),
            paths = mapOf(
                "chapter-id" to "Source/Series/Chapter 1",
                "different-id" to "Source/Series/Chapter 1",
            ),
        )
        assertEquals(DownloadRecoveryDisposition.MARKER_PATH_INDEX_CONFLICT, report.entries.single().disposition)
    }

    @Test fun exactPathIndexMatchCanRecoverAFolderWithoutMarker() {
        val snapshot = DownloadPathIndexSnapshot(
            true, true,
            mapOf("source-id" to "Source"),
            mapOf("source-id|series-id" to "Series"),
            mapOf("chapter-id" to "Source/Series/Chapter 1"),
        )
        val resolved = resolveDownloadPathIndexCandidates(snapshot)
        val report = analyze(
            listOf(target()),
            candidates = resolved.candidates,
            paths = snapshot.chapters,
        )
        assertEquals(DownloadRecoveryDisposition.EXACT_PATH_INDEX_MATCH, report.entries.single().disposition)
        assertEquals(1, report.proposedCount)
    }

    @Test fun pathIndexResolvesHundredsOfIdentitiesWithoutCachedCandidates() {
        val targets = (0 until 306).map { index ->
            target(
                path = "/downloads/Source/Series/Chapter $index",
                relative = "Source/Series/Chapter $index",
                markerPresent = true,
                markerId = "chapter-$index",
            )
        }
        val snapshot = DownloadPathIndexSnapshot(
            true, true,
            mapOf("source-id" to "Source"),
            mapOf("source-id|series-id" to "Series"),
            targets.associate { it.markerId!! to it.relativePath!! },
        )
        val resolved = resolveDownloadPathIndexCandidates(snapshot)
        val report = analyze(targets, resolved.candidates, snapshot.chapters)
        assertEquals(306, resolved.candidates.size)
        assertEquals(306, report.count(DownloadRecoveryDisposition.EXACT_MARKER_MATCH))
        assertEquals(306, report.proposedCount)
        assertEquals(0, report.reviewCount)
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
        assertTrue(text.contains("download_paths.json readable"))
        assertTrue(text.contains("Path index unresolved-owner reason counts:"))
        assertTrue(text.contains("Detailed unresolved path-index chapter ownership"))
        assertTrue(text.contains("Chapter 0"))
        assertTrue(text.contains("Chapter 305"))
        assertTrue(text.contains("does not apply recovery"))
        assertEquals(306, report.reviewCount)
    }
}
