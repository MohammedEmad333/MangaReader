package com.mangareader.app

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NativeAdditiveRestorePlanTest {
    private val library = "library_json"
    private val categories = "categories_json"
    private val memberships = "category_assign_json"
    private val onDevice = LibraryEntry("11:/known", "tachi:11", "Local title", "local-cover", 29)
    private val added = LibraryEntry("11:/new", "tachi:11", "Recovered", "old-cover", 17)
    private val readNew = "read:tachi:11|11:/1"
    private val readUnread = "read:tachi:11|11:/2"
    private val readAlready = "read:tachi:11|11:/3"
    private val readInProgress = "read:tachi:11|11:/4"
    private val position = "pos:tachi:11|11:/4"
    private val bookmark = "bm:tachi:11|11:/1"
    private val noAccess = NativeRestoreAvailability(setOf("tachi:11")) { _, _ -> false }

    @Test fun addsOnlyMissingTitlesAndUnionsAssignmentsWithoutRenamingLocalCategories() {
        val archive = archive(
            library to rows(onDevice.copy(title = "Old title"), added),
            categories to categoryRows("local" to "Earlier name", "new" to "Backlog"),
            memberships to assignments(onDevice.seriesId to listOf("new"), added.seriesId to listOf("local")),
        )
        val current = mapOf<String, Any?>(
            library to rows(onDevice),
            categories to categoryRows("local" to "Renamed", "other" to "Finished"),
            memberships to assignments(onDevice.seriesId to listOf("other")),
        )
        val plan = plan(archive, current).library
        assertEquals(NativeRestoreTally(1, 1, 0), plan.primary)
        assertEquals(1, plan.categoriesAdded)
        assertEquals(2, plan.membershipsAdded)
        val rows = JSONArray(plan.writes.getValue(library) as String)
        assertEquals(onDevice, LibraryEntry.fromJson(rows.getJSONObject(0)))
        assertEquals(added.copy(cover = ""), LibraryEntry.fromJson(rows.getJSONObject(1)))
        val cats = JSONArray(plan.writes.getValue(categories) as String)
        assertEquals("Renamed", cats.getJSONObject(0).getString("name"))
        val assignment = JSONObject(plan.writes.getValue(memberships) as String)
        assertEquals(listOf("other", "new"), assignment.getJSONArray(onDevice.seriesId).strings())
        assertEquals(listOf("local"), assignment.getJSONArray(added.seriesId).strings())
        assertTrue(plan(archive, current + plan.writes).library.writes.isEmpty())
    }

    @Test fun keepsExplicitUnreadAndInProgressAndDoesNotRestorePositionOrSettings() {
        val archive = archive(
            readNew to true, readUnread to true, readAlready to true, readInProgress to true,
            position to 66, "backup_frequency_hours" to 12, "storage_dir" to "/not-this-device",
            "history_json" to "other-history", "read:tachi:22|11:/5" to true, bookmark to true,
        )
        val current = mapOf(readUnread to false, readAlready to true, position to 3)
        val projected = plan(archive, current)
        assertEquals(NativeRestoreTally(1, 1, 3), projected.readMarks.primary)
        assertEquals(mapOf(readNew to true), projected.readMarks.writes)
        assertEquals(mapOf(bookmark to true), projected.bookmarks.writes)
        assertFalse(NativeRestoreSelection().bookmarks)
        assertEquals(setOf(readNew), projected.selected(NativeRestoreSelection()).flatMap { it.writes.keys }.toSet())
        assertTrue(plan(archive, current + projected.readMarks.writes + projected.bookmarks.writes)
            .selected(NativeRestoreSelection(bookmarks = true)).all { it.writes.isEmpty() })
    }

    @Test fun rejectsCollidingIdsAndAmbiguousCategoryNamesWithoutOverwritingAnything() {
        val otherOwner = onDevice.copy(sourceId = "tachi:22")
        val archive = archive(
            library to rows(onDevice, added),
            categories to categoryRows("old" to "Reading"),
            memberships to assignments(added.seriesId to listOf("old"), onDevice.seriesId to listOf("old")),
        )
        val current = mapOf(library to rows(otherOwner), categories to categoryRows("a" to "Reading", "b" to "Reading"))
        val result = plan(archive, current).library
        assertEquals(NativeRestoreTally(1, 0, 1), result.primary)
        assertTrue(result.details.any { "ambiguous source" in it })
        assertTrue(result.details.any { "category assignments skipped" in it })
        assertFalse(memberships in result.writes)
        assertFalse(categories in result.writes)
        assertEquals(otherOwner, LibraryEntry.fromJson(JSONArray(result.writes.getValue(library) as String).getJSONObject(0)))
    }

    @Test fun localItemsNeedExactReadableDocumentsAndMissingExtensionsAreReported() {
        val local = LibraryEntry("content://fixture/document/1", "local-a", "On disk", "", 10)
        val sourceAbsent = LibraryEntry("anime:77:/anime", "aniyomi:77", "Episode", "", 13)
        val localKey = "read:local-a|content://fixture/document/2"
        val animeKey = "read:aniyomi:77|episode:77:/episode"
        val archive = archive(library to rows(local, sourceAbsent), localKey to true, animeKey to true)
        val blocked = plan(archive).library
        assertEquals(NativeRestoreTally(1, 0, 1), blocked.primary)
        assertTrue(blocked.details.any { "extension" in it })
        val allow = NativeRestoreAvailability(emptySet()) { source, uri -> source == "local-a" && uri == local.seriesId }
        val allowed = plan(archive, availability = allow)
        assertEquals(NativeRestoreTally(2, 0, 0), allowed.library.primary)
        assertEquals(mapOf(animeKey to true), allowed.readMarks.writes)
    }

    @Test fun malformedLibraryCannotReplaceLocalButIndependentValidMarksCanBeSelected() {
        val plan = plan(archive(library to "not json", readNew to true), mapOf(library to rows(onDevice)))
        assertNotNull(plan.library.blockedReason)
        assertTrue(plan.library.writes.isEmpty())
        assertEquals(mapOf(readNew to true), plan.readMarks.writes)
        assertFalse(nativeAdditiveWriteAllowed("storage_dir", "/elsewhere"))
        assertFalse(nativeAdditiveWriteAllowed(position, 4))
        assertFalse(nativeAdditiveWriteAllowed(readNew, false))
    }

    @Test fun recoversUnassignedCategoriesWithoutCreatingAmbiguousDuplicates() {
        val archive = archive(categories to categoryRows("empty" to "On hold", "same-a" to "Maybe", "same-b" to "Maybe"))
        val result = plan(archive).library
        assertEquals(1, result.categoriesAdded)
        assertEquals(0, result.membershipsAdded)
        assertTrue(result.details.any { "2 ambiguous" in it })
        assertEquals("On hold", JSONArray(result.writes.getValue(categories) as String).getJSONObject(0).getString("name"))
        assertTrue(plan(archive, result.writes).library.writes.isEmpty())
    }

    @Test fun incomingDuplicatesStayUnmergedAndDefaultDoesNotMatchCustomName() {
        val archive = archive(
            library to rows(onDevice, onDevice, added),
            categories to categoryRows("default" to "Default"),
            memberships to assignments(added.seriesId to listOf("default")),
        )
        val result = plan(archive, mapOf(categories to categoryRows("custom-default" to "Default"))).library
        assertEquals(NativeRestoreTally(1, 0, 2), result.primary)
        assertEquals(1, result.categoriesAdded)
        assertEquals(listOf("default"), JSONObject(result.writes.getValue(memberships) as String)
            .getJSONArray(added.seriesId).strings())
    }

    private fun archive(vararg pairs: Pair<String, Any>): JSONObject = BackupCodec.encode(mapOf(*pairs), emptySet())
    private fun rows(vararg rows: LibraryEntry) = JSONArray(rows.map { it.toJson() }).toString()
    private fun categoryRows(vararg cats: Pair<String, String>) = JSONArray(cats.map { (id, name) ->
        JSONObject().put("id", id).put("name", name)
    }).toString()
    private fun assignments(vararg rows: Pair<String, List<String>>) = JSONObject().apply {
        rows.forEach { (id, categories) -> put(id, JSONArray(categories)) }
    }.toString()
    private fun JSONArray.strings() = (0 until length()).map(::getString)
    private fun plan(archive: JSONObject, current: Map<String, Any?> = emptyMap(), availability: NativeRestoreAvailability = noAccess) =
        makeNativeAdditiveRestorePlan(archive, current, availability)
}
