package com.mangareader.app

import org.json.JSONArray
import org.json.JSONObject

internal data class NativeRestoreSelection(
    val library: Boolean = true,
    val readMarks: Boolean = true,
    val bookmarks: Boolean = false,
)

internal data class NativeRestoreTally(val added: Int = 0, val present: Int = 0, val skipped: Int = 0)

internal data class NativeRestoreLane(
    val primary: NativeRestoreTally = NativeRestoreTally(),
    val categoriesAdded: Int = 0,
    val membershipsAdded: Int = 0,
    val details: List<String> = emptyList(),
    // Raw values and keys back the local confirmation. Never render or log them.
    val before: Map<String, Any?> = emptyMap(),
    val writes: Map<String, Any> = emptyMap(),
    val blockedReason: String? = null,
)

internal data class NativeAdditiveRestorePlan(
    val library: NativeRestoreLane,
    val readMarks: NativeRestoreLane,
    val bookmarks: NativeRestoreLane,
) {
    fun selected(selection: NativeRestoreSelection) = buildList {
        if (selection.library) add(library)
        if (selection.readMarks) add(readMarks)
        if (selection.bookmarks) add(bookmarks)
    }
}

internal data class NativeRestoreAvailability(
    val installedExtensions: Set<String>,
    val canReadLocalDocument: (sourceId: String, document: String) -> Boolean,
)

private const val LIBRARY = "library_json"
private const val CATEGORIES = "categories_json"
private const val ASSIGNMENTS = "category_assign_json"
private val profileKeys = setOf(LIBRARY, CATEGORIES, ASSIGNMENTS)
private val extensionId = Regex("(?:tachi|aniyomi):-?[0-9]+")

internal fun makeNativeAdditiveRestorePlan(
    archive: JSONObject,
    current: Map<String, Any?>,
    availability: NativeRestoreAvailability,
    selection: NativeRestoreSelection = NativeRestoreSelection(bookmarks = true),
): NativeAdditiveRestorePlan = NativeAdditiveRestorePlan(
    library = if (selection.library) planLibrary(archive, current, availability) else NativeRestoreLane(),
    readMarks = if (selection.readMarks) planMarks(archive, current, "read:", availability) else NativeRestoreLane(),
    bookmarks = if (selection.bookmarks) planMarks(archive, current, "bm:", availability) else NativeRestoreLane(),
)

private fun usableIdentity(
    source: String,
    record: String,
    chapter: Boolean,
    availability: NativeRestoreAvailability,
): Boolean {
    if (source.isBlank() || source.length > 256 || record.isBlank() || record.length > 8192 ||
        source.any { it.isISOControl() || it == '|' } || record.any { it.isISOControl() }
    ) return false
    if (!source.isExtensionSourceId()) return availability.canReadLocalDocument(source, record)
    if (!extensionId.matches(source)) return false
    val id = source.substringAfter(':')
    val prefix = when {
        source.startsWith("tachi:") -> "$id:"
        chapter -> "episode:$id:"
        else -> "anime:$id:"
    }
    return record.startsWith(prefix) && record.length > prefix.length
}

private fun planMarks(
    archive: JSONObject,
    current: Map<String, Any?>,
    prefix: String,
    availability: NativeRestoreAvailability,
): NativeRestoreLane {
    var present = 0
    var protected = 0
    var inProgress = 0
    var invalid = 0
    val writes = linkedMapOf<String, Any>()
    val before = linkedMapOf<String, Any?>()
    for (key in archive.keys()) {
        if (!key.startsWith(prefix)) continue
        val saved = archive.optJSONObject(key) ?: continue
        if (saved.optString("t") != "b" || saved.opt("v") != true) continue
        val chapterKey = key.removePrefix(prefix)
        val split = chapterKey.indexOf('|')
        if (split <= 0 || !usableIdentity(chapterKey.substring(0, split), chapterKey.substring(split + 1),
                chapter = true, availability = availability)
        ) {
            invalid++
            continue
        }
        val local = current[key]
        before[key] = local
        val pageKey = "pos:$chapterKey"
        val localPage = if (prefix == "read:" && key !in current) (current[pageKey] as? Int ?: 0) else 0
        if (prefix == "read:" && key !in current) before[pageKey] = localPage
        when {
            local == true -> present++
            key in current -> protected++
            localPage > 0 -> inProgress++
            else -> writes[key] = true
        }
    }
    return NativeRestoreLane(
        primary = NativeRestoreTally(writes.size, present, protected + inProgress + invalid),
        details = buildList {
            if (protected > 0) add(if (prefix == "read:") "$protected existing local values kept, including explicit unread."
                else "$protected existing local bookmark values kept.")
            if (inProgress > 0) add("$inProgress kept unmarked because a local reading position shows the chapter is in progress.")
            if (invalid > 0) add("$invalid could not be tied to a source or accessible local file.")
        },
        before = before,
        writes = writes,
    )
}

private fun planLibrary(
    archive: JSONObject,
    current: Map<String, Any?>,
    availability: NativeRestoreAvailability,
): NativeRestoreLane = try {
    planLibraryChecked(archive, current, availability)
} catch (_: Exception) {
    NativeRestoreLane(blockedReason = "The library or category data could not be read safely. It will not be added.")
}

private fun planLibraryChecked(
    archive: JSONObject,
    current: Map<String, Any?>,
    availability: NativeRestoreAvailability,
): NativeRestoreLane {
    val localLibrary = JSONArray(readLocal(current, LIBRARY, "[]"))
    val localCategories = JSONArray(readLocal(current, CATEGORIES, "[]"))
    val localAssignments = JSONObject(readLocal(current, ASSIGNMENTS, "{}"))
    val archivedRows = JSONArray(readArchive(archive, LIBRARY, "[]")).objects()
    val archiveCats = JSONArray(readArchive(archive, CATEGORIES, "[]")).objects()
    val archivedCategories = archiveCats.groupBy { it.optString("id") }
    val duplicateNames = archiveCats.groupingBy { it.optString("name") }.eachCount()
    val archivedAssignments = JSONObject(readArchive(archive, ASSIGNMENTS, "{}"))
    val localRows = localLibrary.objects().groupBy { it.getString("seriesId") }
    val localCats = localCategories.objects().toMutableList()
    val duplicateIncoming = archivedRows.groupingBy { it.optString("seriesId") }.eachCount()
    val newRows = mutableListOf<JSONObject>()
    val details = mutableListOf<String>()
    var present = 0
    var skipped = 0
    var created = 0
    var memberships = 0
    var unavailable = 0
    var skippedCategories = 0
    var skippedMemberships = 0
    val mappedCategories = mutableMapOf<String, String?>()
    fun destinationCategory(incomingId: String): String? = mappedCategories.getOrPut(incomingId) {
        val mapping = categoryMapping(incomingId, archivedCategories, duplicateNames, localCats)
        mapping?.create?.let {
            localCats += it
            localCategories.put(it)
            created++
        }
        mapping?.id
    }
    // Empty categories are library data too. Recover them even when the backup
    // has no favorite assigned to them, but never merge ambiguous identities.
    for (incomingId in archivedCategories.keys) {
        if (destinationCategory(incomingId) == null) skippedCategories++
    }
    fun addDetail(message: String) {
        if (details.size < 24) details += message
    }
    for (row in archivedRows) {
        val id = row.opt("seriesId") as? String ?: ""
        val source = row.opt("sourceId") as? String ?: ""
        val title = (row.opt("title") as? String)?.takeIf { it.isNotBlank() && it.length <= 2048 && it.none(Char::isISOControl) }
        val name = title?.take(160) ?: "Unidentified title"
        val onDevice = localRows[id].orEmpty()
        val problem = when {
            title == null || !usableIdentity(source, id, chapter = false, availability = availability) ->
                "source identity or local folder access could not be verified"
            duplicateIncoming[id] != 1 || onDevice.any { it.optString("sourceId") != source } ->
                "ambiguous source and series ID"
            else -> null
        }
        if (problem != null) {
            skipped++
            addDetail("$name: skipped, $problem.")
            continue
        }
        if (onDevice.isEmpty()) {
            // Do not bring over stored cover URLs or device paths. The source
            // can fill a new entry's cover normally when that title is opened.
            newRows += LibraryEntry(id, source, requireNotNull(title), "", row.optLong("addedAt", 0)).toJson()
            if (source.isExtensionSourceId() && source !in availability.installedExtensions) {
                unavailable++
                addDetail("$name: its source extension is not available on this device.")
            }
        } else present++

        val archiveMemberships = archivedAssignments.optJSONArray(id) ?: continue
        val existing = localAssignments.opt(id)
        val currentMemberships = when (existing) {
            null -> JSONArray()
            is JSONArray -> existing
            else -> error("Invalid local category assignments")
        }
        val currentIds = currentMemberships.strings().toMutableSet()
        for (incomingId in archiveMemberships.strings().distinct()) {
            val mapped = destinationCategory(incomingId)
            if (mapped == null) {
                skippedMemberships++
                continue
            }
            if (currentIds.add(mapped)) {
                currentMemberships.put(mapped)
                memberships++
                localAssignments.put(id, currentMemberships)
            }
        }
    }
    newRows.forEach { localLibrary.put(it) }
    return NativeRestoreLane(
        primary = NativeRestoreTally(newRows.size, present, skipped),
        categoriesAdded = created,
        membershipsAdded = memberships,
        details = buildList {
            if (unavailable > 0) add("$unavailable added titles will need their source extension installed to open online.")
            if (skippedCategories > 0) add("$skippedCategories ambiguous or invalid categories skipped.")
            if (skippedMemberships > 0) add("$skippedMemberships ambiguous or missing category assignments skipped.")
            addAll(details)
            if (skipped + unavailable > details.size) add("More conflicts are included in the totals.")
        },
        before = current.filterKeys { it in profileKeys },
        writes = buildMap {
            if (newRows.isNotEmpty()) put(LIBRARY, localLibrary.toString())
            if (created > 0) put(CATEGORIES, localCategories.toString())
            if (memberships > 0) put(ASSIGNMENTS, localAssignments.toString())
        },
    )
}

private data class CategoryMapping(val id: String, val create: JSONObject? = null)

private fun categoryMapping(
    incomingId: String,
    archive: Map<String, List<JSONObject>>,
    duplicateNames: Map<String, Int>,
    local: List<JSONObject>,
): CategoryMapping? {
    if (incomingId.isBlank() || incomingId.length > 200 || incomingId.any(Char::isISOControl)) return null
    val archived = archive[incomingId].orEmpty()
    if (archived.size > 1) return null
    val name = archived.singleOrNull()?.opt("name") as? String
        ?: if (incomingId == Categories.DEFAULT_ID) "Default" else return null
    if (name.isBlank() || name.length > 200 || name.any(Char::isISOControl)) return null
    val sameId = local.filter { it.getString("id") == incomingId }
    if (sameId.isNotEmpty()) return sameId.singleOrNull()?.let { CategoryMapping(incomingId) }
    if (incomingId != Categories.DEFAULT_ID && (duplicateNames[name] ?: 0) > 1) return null
    // Use Default's stable ID, never a custom category named Default.
    val byName = if (incomingId == Categories.DEFAULT_ID) emptyList() else local.filter { it.getString("id") != Categories.DEFAULT_ID && it.getString("name") == name }
    return when {
        byName.size > 1 -> null
        byName.size == 1 -> CategoryMapping(byName.single().getString("id"))
        else -> CategoryMapping(incomingId, JSONObject().put("id", incomingId).put("name", name))
    }
}

private fun readLocal(current: Map<String, Any?>, key: String, default: String): String =
    if (key in current) current[key] as? String ?: error("Invalid local value") else default

private fun readArchive(archive: JSONObject, key: String, default: String): String {
    if (!archive.has(key)) return default
    val entry = archive.getJSONObject(key)
    require(entry.optString("t") == "s")
    return entry.opt("v") as? String ?: error("Invalid saved value")
}

private fun JSONArray.objects() = (0 until length()).map { getJSONObject(it) }
private fun JSONArray.strings() = (0 until length()).map { getString(it) }

internal fun nativeAdditiveWriteAllowed(key: String, value: Any): Boolean =
    (key in profileKeys && value is String) ||
        ((key.startsWith("read:") || key.startsWith("bm:")) && value == true)
