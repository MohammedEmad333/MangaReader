package com.mangareader.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ReaderStripPageBoundsTest {
    @get:Rule val temp = TemporaryFolder()

    @Test fun aspectRatioUsesAvailableStripWidth() {
        val page = ReaderStripPageBounds(300, 1_200)
        assertEquals(1_440, page.heightAtWidth(360))
        assertEquals(1_120, page.heightAtWidth(280))
        assertEquals(Int.MAX_VALUE, ReaderStripPageBounds(1, Int.MAX_VALUE).heightAtWidth(1_080))
    }

    @Test fun sameRevisionNeverRereadsHeadersButSamePathReplacementDoes() {
        val file = temp.newFile().apply { writeBytes(byteArrayOf(1)) }
        val first = readerStripPageSlots(listOf(file), emptyMap(), emptyList()) {
            ReaderStripPageBounds(200, 900)
        }
        val second = readerStripPageSlots(listOf(file), emptyMap(), first) { error("reread unchanged header") }
        assertSame(first.single(), second.single())
        file.appendBytes(byteArrayOf(2))
        val third = readerStripPageSlots(listOf(file), emptyMap(), second) {
            ReaderStripPageBounds(200, 600)
        }
        assertEquals(ReaderStripPageBounds(200, 600), third.single()?.bounds)
        val retried = readerStripPageSlots(listOf(file), mapOf(0 to 1), third) { null }
        assertNull(retried.single()?.bounds)
        assertEquals(1, retried.single()?.revision?.retryGeneration)
        val unsupported = readerStripPageSlots(listOf(file), mapOf(0 to 1), retried) { error("reread unknown header") }
        assertSame(retried.single(), unsupported.single())
    }

    @Test fun openingWindowReadsBeforeOffscreenPagesAndIsReusedByFullScan() {
        val files = List(5) { index -> temp.newFile("page-$index").apply { writeBytes(byteArrayOf(1)) } }
        val readOrder = mutableListOf<String>()
        val bounds = ReaderStripPageBounds(100, 300)
        val read: (java.io.File) -> ReaderStripPageBounds = { readOrder += it.name; bounds }
        val opening = readerStripPageSlots(files, emptyMap(), emptyList(), priorityWindow = 1..3, readBounds = read)
        assertEquals(listOf("page-1", "page-2", "page-3"), readOrder)
        assertEquals(listOf(null, bounds, bounds, bounds, null), opening.map { it?.bounds })
        val all = readerStripPageSlots(files, emptyMap(), opening, readBounds = read)
        assertEquals(listOf("page-1", "page-2", "page-3", "page-0", "page-4"), readOrder)
        assertEquals(List(5) { bounds }, all.map { it?.bounds })
    }

    @Test fun readThatRacesReplacementIsNotUsed() {
        val file = temp.newFile().apply { writeBytes(byteArrayOf(1)) }
        val raced = readerStripPageSlots(listOf(file), emptyMap(), emptyList()) {
            it.appendBytes(byteArrayOf(2))
            ReaderStripPageBounds(200, 900)
        }
        assertNull(raced.single()?.bounds)
        val current = readerStripPageSlots(listOf(file), emptyMap(), raced) { ReaderStripPageBounds(100, 300) }
        assertEquals(ReaderStripPageBounds(100, 300), current.single()?.bounds)
    }

    @Test fun lateHeightChangeKeepsRelativeAnchorAndDoesNotCrossIntoNextPage() {
        assertEquals(0, readerStripResizedOffset(0, 240, 1_200))
        assertEquals(1_150, readerStripResizedOffset(230, 240, 1_200))
        assertEquals(199, readerStripResizedOffset(1_200, 1_200, 200))
    }
}
