package com.mangareader.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class DownloadRecoveryMarkerIdentityTest {
    @Test fun parsesTheExactTachiyomiChapterIdFormat() {
        val parsed = parseTachiyomiChapterMarkerIdentity(
            "6741034623728813910:https://example.test/manga/series/chapter-1?view=full",
        )
        assertEquals("6741034623728813910", parsed?.numericSourceId)
        assertEquals("tachi:6741034623728813910", parsed?.sourceId)
        assertEquals("https://example.test/manga/series/chapter-1?view=full", parsed?.chapterUrl)
    }

    @Test fun rejectsMalformedNumericPrefixesAndUrls() {
        val malformed = listOf(
            "00123:/chapter/1",
            "+123:/chapter/1",
            "123:",
            "123:javascript:alert(1)",
            "123://example.test/chapter/1",
            "123:https://user:pass@example.test/chapter/1",
            "123:https://example.test/a/../chapter/1",
            "123:https://example.test/chapter/1#fragment",
            "123:https://example.test/with space",
            "123:https://example.test/chapter/1\u0000",
        )
        malformed.forEach { id ->
            assertNull(id, parseTachiyomiChapterMarkerIdentity(id))
        }
        assertTrue(hasNumericTachiyomiMarkerPrefix("123:not-a-url"))
        assertFalse(hasNumericTachiyomiMarkerPrefix("source-id:/chapter/1"))
    }

    @Test fun exactSeriesUrlIsAcceptedOnlyForTheSameNumericSource() {
        val chapter = parseTachiyomiChapterMarkerIdentity("123:https://example.test/manga/series")!!
        assertEquals(
            TachiyomiSeriesUrlRelation.EXACT_URL,
            tachiyomiSeriesUrlRelation(chapter, "123:https://example.test/manga/series"),
        )
        assertNull(tachiyomiSeriesUrlRelation(chapter, "124:https://example.test/manga/series"))
    }

    @Test fun strictPathAncestorMatchesAndPrefixCollisionsDoNot() {
        val chapter = parseTachiyomiChapterMarkerIdentity(
            "123:https://example.test/manga/series/chapter-1?ref=chapter",
        )!!
        assertEquals(
            TachiyomiSeriesUrlRelation.SERIES_PATH_ANCESTOR,
            tachiyomiSeriesUrlRelation(chapter, "123:https://example.test/manga/series"),
        )
        assertNull(tachiyomiSeriesUrlRelation(chapter, "123:https://example.test/manga/seri"))
        assertNull(tachiyomiSeriesUrlRelation(chapter, "123:https://example.test/manga/series-other"))
    }

    @Test fun sameResourcePathCanIgnoreChapterQueryOnlyWhenSeriesUrlHasNoQuery() {
        val chapter = parseTachiyomiChapterMarkerIdentity(
            "123:https://example.test/gallery/848631/?page=2",
        )!!
        assertEquals(
            TachiyomiSeriesUrlRelation.SAME_RESOURCE_PATH,
            tachiyomiSeriesUrlRelation(chapter, "123:https://example.test/gallery/848631/"),
        )
        assertNull(
            tachiyomiSeriesUrlRelation(chapter, "123:https://example.test/gallery/848631/?page=1"),
        )
    }

    @Test fun differentOriginsAndQueryBearingAncestorsDoNotMatch() {
        val chapter = parseTachiyomiChapterMarkerIdentity(
            "123:https://example.test/manga/series/chapter-1",
        )!!
        assertNull(tachiyomiSeriesUrlRelation(chapter, "123:https://other.test/manga/series"))
        assertNull(tachiyomiSeriesUrlRelation(chapter, "123:https://example.test/manga/series?view=all"))
    }

    @Test fun supplementalResolverUsesMarkerSourceAndSeriesUrlWithoutGuessingTitle() {
        val chapterId = "123:/manga/series/volume/chapter-1"
        val snapshot = DownloadPathIndexSnapshot(
            true, true,
            mapOf("tachi:123" to "Source"),
            emptyMap(),
            mapOf(chapterId to "Source/Old saved title/Chapter 1"),
        )
        val resolution = resolveDownloadPathIndexCandidates(snapshot)
        assertEquals(
            DownloadPathIndexResolutionIssue.SERIES_OWNER_MISSING,
            resolution.diagnosticsByChapterId.getValue(chapterId).issue,
        )
        val result = resolveSupplementalDownloadPathIndexCandidates(
            snapshot,
            resolution,
            mapOf("tachi:123" to "Source"),
            listOf(
                LibraryEntry(
                    seriesId = "123:/manga/series",
                    sourceId = "tachi:123",
                    title = "Current Library title",
                    cover = "",
                    addedAt = 0L,
                ),
            ),
        )
        assertEquals("123:/manga/series", result.getValue(chapterId).seriesId)
        assertTrue(result.getValue(chapterId).evidenceSources.contains("Tachiyomi chapter marker source and URL identity"))
    }

    @Test fun urlAmbiguityIsNotBrokenByAUniqueFolderTitle() {
        val chapterId = "123:/manga/series/volume/chapter-1"
        val snapshot = DownloadPathIndexSnapshot(
            true, true,
            mapOf("tachi:123" to "Source"),
            emptyMap(),
            mapOf(chapterId to "Source/One title/Chapter 1"),
        )
        val resolution = resolveDownloadPathIndexCandidates(snapshot)
        val result = resolveSupplementalDownloadPathIndexCandidates(
            snapshot,
            resolution,
            mapOf("tachi:123" to "Source"),
            listOf(
                LibraryEntry("123:/manga/series", "tachi:123", "One title", "", 0L),
                LibraryEntry("123:/manga/series/volume", "tachi:123", "Other title", "", 0L),
            ),
        )
        assertTrue(result.isEmpty())
    }

    @Test fun unresolvedDiagnosticsReportAmbiguousMarkerUrlSeriesOwners() {
        val chapterId = "123:/manga/series/volume/chapter-1"
        val snapshot = DownloadPathIndexSnapshot(
            true, true,
            mapOf("tachi:123" to "Source"),
            emptyMap(),
            mapOf(chapterId to "Source/One title/Chapter 1"),
        )
        val resolution = resolveDownloadPathIndexCandidates(snapshot)
        val diagnostic = diagnoseUnresolvedDownloadPathIndexOwners(
            snapshot,
            resolution,
            mapOf("tachi:123" to "Source"),
            listOf(
                LibraryEntry("123:/manga/series", "tachi:123", "One title", "", 0L),
                LibraryEntry("123:/manga/series/volume", "tachi:123", "Other title", "", 0L),
            ),
        ).getValue(chapterId)
        assertEquals(DownloadRecoveryUnresolvedReason.LIBRARY_SERIES_URL_AMBIGUOUS, diagnostic.reason)
    }

    @Test fun acceptsNegativeLongSourceIdsEmittedByCatalogueSource() {
        val parsed = parseTachiyomiChapterMarkerIdentity(
            "-123:/manga/series/chapter-1",
        )
        assertEquals("-123", parsed?.numericSourceId)
        assertEquals("tachi:-123", parsed?.sourceId)
        assertEquals(
            TachiyomiSeriesUrlRelation.SERIES_PATH_ANCESTOR,
            tachiyomiSeriesUrlRelation(parsed!!, "-123:/manga/series"),
        )
    }

    @Test fun rejectsNumericSourceIdOverflow() {
        assertNull(
            parseTachiyomiChapterMarkerIdentity(
                "9223372036854775808:/manga/series/chapter-1",
            ),
        )
        assertTrue(
            hasNumericTachiyomiMarkerPrefix(
                "9223372036854775808:/manga/series/chapter-1",
            ),
        )
    }

    @Test fun diagnosticsRejectMarkerSourceConflictWithResolvedPathSource() {
        val chapterId = "124:/manga/series/chapter-1"
        val snapshot = DownloadPathIndexSnapshot(
            true, true,
            mapOf("tachi:123" to "Source"),
            emptyMap(),
            mapOf(chapterId to "Source/Series/Chapter 1"),
        )
        val resolution = resolveDownloadPathIndexCandidates(snapshot)
        val diagnostic = diagnoseUnresolvedDownloadPathIndexOwners(
            snapshot,
            resolution,
            mapOf("tachi:123" to "Source", "tachi:124" to "Other"),
            listOf(
                LibraryEntry("123:/manga/series", "tachi:123", "Series", "", 0L),
            ),
        ).getValue(chapterId)
        assertEquals(
            DownloadRecoveryUnresolvedReason.INSUFFICIENT_PATH_EVIDENCE,
            diagnostic.reason,
        )
    }

    @Test fun missingSourceOwnerUsesMarkerOnlyWhenSourceNameCorroborates() {
        val chapterId = "123:/manga/series/volume/chapter-1"
        val snapshot = DownloadPathIndexSnapshot(
            true, true, emptyMap(), emptyMap(),
            mapOf(chapterId to "Source/Series/Chapter 1"),
        )
        val resolution = resolveDownloadPathIndexCandidates(snapshot)
        val library = listOf(
            LibraryEntry("123:/manga/series", "tachi:123", "Series", "", 0L),
        )
        val accepted = resolveSupplementalDownloadPathIndexCandidates(
            snapshot, resolution, mapOf("tachi:123" to "Source"), library,
        )
        assertEquals("tachi:123", accepted.getValue(chapterId).sourceId)

        val rejected = resolveSupplementalDownloadPathIndexCandidates(
            snapshot, resolution, mapOf("tachi:123" to "Different source"), library,
        )
        assertTrue(rejected.isEmpty())
    }
}
