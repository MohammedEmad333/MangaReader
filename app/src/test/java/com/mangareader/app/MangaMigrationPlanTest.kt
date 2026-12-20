package com.mangareader.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class MangaMigrationPlanTest {
    private fun chapter(id: String, reported: Float, display: Float = reported) =
        Chapter(id = id, name = "Chapter $display", number = display, reportedNumber = reported)

    @Test fun exactUniqueNumbersOnlyIncludingZeroAndFractions() {
        val zero = chapter("zero", 0f)
        val fraction = chapter("fraction", 1.25f)
        val targetZero = chapter("target-zero", -0f)
        val targetFraction = chapter("target-fraction", 1.25f)
        val otherFraction = chapter("other-fraction", 1.250001f)
        val plan = marks(listOf(zero, fraction), listOf(targetZero, targetFraction, otherFraction))
        assertEquals(targetZero, plan.getValue("zero").destination)
        assertEquals(targetFraction, plan.getValue("fraction").destination)
    }

    @Test fun neverUsesRecognizedNumbersInPlaceOfReportedNumbers() {
        val original = chapter("old", Chapter.NO_NUMBER, 8f)
        val reported = chapter("new", 8f)
        val inferred = chapter("inferred", Chapter.NO_NUMBER, 8f)
        assertEquals(MigrationMatchProblem.MissingNumber, marks(listOf(original), listOf(reported)).values.single().problem)
        assertEquals(MigrationMatchProblem.MissingDestination, marks(listOf(reported), listOf(inferred)).values.single().problem)
        assertEquals(MigrationMatchProblem.MissingNumber, marks(listOf(chapter("nan", Float.NaN)), listOf(reported)).values.single().problem)
    }

    @Test fun duplicatesAreAmbiguousEvenIfOnlyOneOriginalIsMarked() {
        val first = chapter("a", 4f)
        val duplicate = chapter("b", 4f)
        val target = chapter("new", 4f)
        val duplicates = marks(listOf(first, duplicate), listOf(target), read = setOf(first.id))
        assertEquals(MigrationMatchProblem.AmbiguousOrigin, duplicates.values.single().problem)
        assertEquals(MigrationMatchProblem.AmbiguousDestination, marks(listOf(first), listOf(first, target)).values.single().problem)
        assertEquals(MigrationMatchProblem.AmbiguousDestination, marks(listOf(first), listOf(target, target.copy(reportedNumber = 5f))).values.single().problem)
    }

    @Test fun keepsAReadOrBookmarkMissingFromCurrentOriginalListInThePreview() {
        val old = chapter("old", 12f)
        val live = chapter("live", 13f)
        val target = chapter("target", 12f)
        val plan = marks(listOf(live), listOf(target), cachedOnly = listOf(old), read = emptySet(), bookmarks = setOf(old.id))
        assertEquals(MigrationMatchProblem.MissingFromLiveOrigin, plan.values.single().problem)
        assertEquals(MigrationMarkState.Unmatched, plan.values.single().bookmark)
        assertNull(plan.values.single().destination)
    }

    @Test fun readAndBookmarkOutcomesAreIndependentAndDoNotFillEarlierChapters() {
        val early = chapter("early", 1f)
        val late = chapter("late", 10f)
        val earlyTarget = chapter("target-early", 1f)
        val lateTarget = chapter("target-late", 10f)
        val plan = marks(
            listOf(early, late), listOf(earlyTarget, lateTarget),
            read = setOf(late.id), bookmarks = setOf(late.id), targetRead = setOf(lateTarget.id),
        ).values.toList()
        assertEquals(late.id, plan.single().origin.id)
        assertEquals(MigrationMarkCounts(0, 1, 0), plan.counts { it.read })
        assertEquals(MigrationMarkCounts(1, 0, 0), plan.counts { it.bookmark })
    }

    private fun marks(
        origin: List<Chapter>,
        target: List<Chapter>,
        cachedOnly: List<Chapter> = emptyList(),
        read: Set<String> = origin.map { it.id }.toSet(),
        bookmarks: Set<String> = emptySet(),
        targetRead: Set<String> = emptySet(),
    ) = planMigrationChapterMarks(
        origin, target, cachedOnly,
        { it.id in read }, { it.id in bookmarks }, { it.id in targetRead }, { false },
    ).associateBy { it.origin.id }
}
