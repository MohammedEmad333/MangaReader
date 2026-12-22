package com.mangareader.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test
import kotlin.random.Random

class LibraryCategoryGroupingTest {
    private val default = Category(Categories.DEFAULT_ID, "Default")
    private val reading = Category("reading", "Reading")
    private val later = Category("later", "Later")
    private val empty = Category("empty", "Empty")
    private val tabs = listOf(default, reading, later, empty)

    @Test
    fun preservesDefaultAndExplicitMembershipInInputOrder() {
        val multi = entry("multi")
        val repeated = entry("repeated")
        val missing = entry("missing")
        val blanks = entry("blanks")
        val emptyArray = entry("emptyArray")
        val malformed = entry("malformed")
        val hidden = entry("hidden")
        val assignments = JSONObject()
            .put(multi.seriesId, JSONArray(listOf(later.id, default.id, reading.id)))
            .put(repeated.seriesId, JSONArray(listOf(reading.id, later.id, reading.id)))
            .put(blanks.seriesId, JSONArray(listOf("", "  ")))
            .put(emptyArray.seriesId, JSONArray())
            .put(malformed.seriesId, "not an array")
            .put(hidden.seriesId, JSONArray(listOf("not-shown")))
            .put("not-in-the-library", JSONArray(listOf(reading.id)))
        val grouped = groupLibraryCategoryEntries(
            listOf(multi, repeated, missing, repeated, hidden, blanks, malformed, emptyArray),
            tabs,
            assignments,
        )

        assertEquals(tabs.map { it.id }, grouped.keys.toList())
        assertEquals(listOf(multi, missing, blanks, malformed, emptyArray), grouped[default.id])
        assertEquals(listOf(multi, repeated, repeated), grouped[reading.id])
        assertEquals(listOf(multi, repeated, repeated), grouped[later.id])
        assertEquals(emptyList<LibraryEntry>(), grouped[empty.id])
    }

    @Test
    fun doesNotCreateAnUnrequestedDefaultTab() {
        val unassigned = entry("unassigned")
        val selected = entry("selected")
        val assignments = JSONObject().put(selected.seriesId, JSONArray(listOf(reading.id)))
        val entries = listOf(unassigned, selected)

        assertEquals(
            mapOf(reading.id to listOf(selected)),
            groupLibraryCategoryEntries(entries, listOf(reading), assignments),
        )
        assertEquals(
            emptyMap<String, List<LibraryEntry>>(),
            groupLibraryCategoryEntries(entries, emptyList(), assignments),
        )
    }

    @Test
    fun emptyAssignmentsPutAllRowsInDefaultWithoutChangingTheirOrder() {
        val entries = listOf(entry("second"), entry("first"))
        val grouped = groupLibraryCategoryEntries(entries, tabs, JSONObject())

        assertEquals(
            mapOf(default.id to entries, reading.id to emptyList(), later.id to emptyList(), empty.id to emptyList()),
            grouped,
        )
    }

    @Test
    fun matchesPreviousMembershipAcrossSeededAssignmentsAndLibrarySubsets() {
        val random = Random(41)
        val ids = tabs.map { it.id } + listOf("", " ", "stale")
        val entries = List(50) { entry("series-$it") }
        repeat(40) {
            val activeTabs = tabs.shuffled(random).take(random.nextInt(tabs.size + 1))
            val visible = entries.shuffled(random).take(random.nextInt(entries.size + 1))
            val assignments = JSONObject()
            val byCategory = mutableMapOf<String, MutableSet<String>>()
            for (entry in entries) {
                if (random.nextBoolean()) continue
                val categoryIds = List(random.nextInt(6)) { ids.random(random) }
                assignments.put(entry.seriesId, JSONArray(categoryIds))
                for (id in categoryIds.filter { it.isNotBlank() }) {
                    byCategory.getOrPut(id) { mutableSetOf() }.add(entry.seriesId)
                }
            }
            val assigned = byCategory.values.flatten().toSet()
            val expected = activeTabs.associate { category ->
                val members = byCategory[category.id].orEmpty()
                category.id to visible.filter {
                    it.seriesId in members || (category.id == default.id && it.seriesId !in assigned)
                }
            }
            assertEquals(expected, groupLibraryCategoryEntries(visible, activeTabs, assignments))
        }
    }

    private fun entry(id: String) = LibraryEntry(id, "source", id, "", 0L)
}
