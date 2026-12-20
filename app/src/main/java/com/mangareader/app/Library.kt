package com.mangareader.app

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

/**
 * One saved series. Holds enough to reopen it without browsing: which source
 * it came from and its id within that source. Title and cover are cached so
 * the Library grid renders instantly, offline, without hitting the network.
 */
data class LibraryEntry(
    val seriesId: String,
    val sourceId: String,
    val title: String,
    val cover: String,
    val addedAt: Long
) {
    fun toJson(): JSONObject = JSONObject().apply {
        put("seriesId", seriesId)
        put("sourceId", sourceId)
        put("title", title)
        put("cover", cover)
        put("addedAt", addedAt)
    }

    companion object {
        fun fromJson(o: JSONObject) = LibraryEntry(
            seriesId = o.getString("seriesId"),
            sourceId = o.optString("sourceId"),
            title = o.optString("title"),
            cover = o.optString("cover"),
            addedAt = o.optLong("addedAt")
        )
    }
}

object Library {
    private const val KEY = "library_json"

    private fun prefs(c: Context) =
        c.getSharedPreferences("manga_reader", Context.MODE_PRIVATE)

    // Same memo as Categories.assignments, for the same reason: contains() and
    // every screen that filters call this, and re-parsing several thousand
    // entries per call is what a large import turns into.
    @Volatile
    private var listRaw: String? = null

    @Volatile
    private var listCache: List<LibraryEntry>? = null

    fun list(context: Context): List<LibraryEntry> {
        // Two marks on purpose. "Prefs first read" is Android loading and
        // parsing the whole shared_prefs XML — a cost this call pays on behalf
        // of all twelve call sites, and one no amount of memoising here avoids.
        // The parse below is this object's own.
        val raw = StartupTimings.once("Prefs first read") {
            prefs(context).getString(KEY, null)
        } ?: return emptyList()
        val hit = listCache
        if (hit != null && listRaw == raw) return hit
        return try {
            StartupTimings.once("Library parse") {
                val arr = JSONArray(raw)
                (0 until arr.length())
                    .map { LibraryEntry.fromJson(arr.getJSONObject(it)) }
                    // Old backups and earlier imports could persist duplicate
                    // series ids. LibraryGrid uses seriesId as its Compose lazy
                    // key, so normalize on read as well as on write to make
                    // existing data safe immediately after upgrading.
                    .distinctBy { it.seriesId }
                    .also {
                        listCache = it
                        listRaw = raw
                    }
            }
        } catch (e: Exception) {
            emptyList()
        }
    }

    private fun save(context: Context, items: List<LibraryEntry>) {
        val uniqueItems = items.distinctBy { it.seriesId }
        val arr = JSONArray()
        uniqueItems.forEach { arr.put(it.toJson()) }
        val text = arr.toString()
        prefs(context).edit().putString(KEY, text).apply()
        // Seeded rather than cleared: the caller usually reads straight back,
        // and this saves re-parsing what it just serialised.
        listCache = uniqueItems
        listRaw = text
    }

    // Migration inspects every raw row, including collisions masked by the
    // grid's normalized list, and retains unrelated rows and their stored fields.
    internal fun migrationEntries(context: Context): List<LibraryEntry> {
        val rows = JSONArray(prefs(context).getString(KEY, null) ?: "[]")
        return (0 until rows.length()).map { LibraryEntry.fromJson(rows.getJSONObject(it)) }
    }

    internal fun stageMigration(
        context: Context,
        editor: SharedPreferences.Editor,
        rollback: SharedPreferences.Editor,
        origin: LibraryEntry,
        destination: LibraryEntry,
        removeOrigin: Boolean,
    ) {
        val prefs = prefs(context)
        val rows = JSONArray(prefs.getString(KEY, null) ?: "[]")
        val keep = JSONArray()
        if (!contains(context, destination.sourceId, destination.seriesId)) {
            keep.put(destination.copy(addedAt = System.currentTimeMillis()).toJson())
        } else if (!removeOrigin) {
            return
        }
        for (i in 0 until rows.length()) {
            val row = rows.getJSONObject(i)
            if (!removeOrigin || row.optString("seriesId") != origin.seriesId ||
                row.optString("sourceId") != origin.sourceId
            ) keep.put(row)
        }
        stageMigrationString(prefs, editor, rollback, KEY, keep.toString())
    }

    fun contains(context: Context, sourceId: String, seriesId: String): Boolean =
        list(context).any { it.sourceId == sourceId && it.seriesId == seriesId }

    /** Reject cross-source ID collisions until bulk/category indexes are migrated. */
    @Synchronized
    fun add(context: Context, entry: LibraryEntry) {
        val existing = list(context)
        check(!hasLibrarySourceCollision(existing, entry)) {
            "This series ID already belongs to another source; cannot replace its library entry"
        }
        val items = existing.filterNot {
            it.seriesId == entry.seriesId && it.sourceId == entry.sourceId
        }.toMutableList()
        items.add(0, entry)
        save(context, items)
    }

    /**
     * Upserts a batch in one write.
     *
     * [add] rewrites the entire library JSON per call, which is fine for one tap
     * and quadratic for an import: 4645 entries would be 4645 growing
     * serialisations. New entries keep their own order and land in front of
     * whatever was already there.
     */
    @Synchronized
    fun mergeAll(context: Context, entries: List<LibraryEntry>) {
        if (entries.isEmpty()) return
        save(context, mergeLibraryWithoutSourceCollisions(list(context), entries))
    }

    /**
     * Fills in a library entry's cover once, if it hasn't got one.
     *
     * Deliberately does nothing when a usable cover is already stored. Every
     * write here rewrites the whole library JSON, and after a large import that
     * is several thousand entries — running it on each series open would be a
     * real cost for no gain. So this is a one-time heal per series, not an
     * update, and it fires in exactly two cases: no cover at all, or one
     * pointing at a loopback address, which an import from another device's
     * self-hosted source leaves behind and which can never load here.
     */
    @Synchronized
    fun healCover(context: Context, sourceId: String, seriesId: String, cover: Any?) {
        // Series.cover is Any? — a URL string from an extension, a File from the
        // local folder — while an entry stores a String. This is the same
        // narrowing LibraryScreens does where it builds one.
        val text = (cover as? String)
            ?: (cover as? java.io.File)?.absolutePath
            ?: return
        if (text.isBlank() || isLoopback(text)) return
        val items = list(context)
        val index = items.indexOfFirst {
            it.seriesId == seriesId && it.sourceId == sourceId
        }
        if (index < 0) return
        val current = items[index].cover
        if (current.isNotBlank() && !isLoopback(current)) return
        save(context, items.toMutableList().also { it[index] = it[index].copy(cover = text) })
    }

    /**
     * Rewrites many entries' covers in one write.
     *
     * The bulk counterpart to [healCover], and unlike it this one *may* replace
     * a cover that is present and looks fine — that is the whole point, since a
     * stale cover is well-formed and simply 404s. [mergeAll] can't be reused:
     * it replaces whole entries, and the caller here has a fresh cover and
     * nothing else, so merging through it would blank `addedAt` and whatever
     * title the user's library actually holds.
     *
     * One write for the batch, never one per series — `Library` is a single JSON
     * string, so a per-series repair over a sweep is the quadratic write that
     * `SeriesIndex.recordAll` exists to avoid, arriving from the other side.
     *
     * A batch that changes nothing is refused, for the same reason
     * `SeriesIndex.record` refuses one: this runs from a sweep, and rewriting
     * several thousand entries to store what they already say is pure cost.
     */
    @Synchronized
    fun setCovers(context: Context, covers: Map<String, String>) {
        if (covers.isEmpty()) return
        var changed = false
        val next = list(context).map { entry ->
            val fresh = covers[entry.seriesId]
            if (fresh == null || fresh.isBlank() || fresh == entry.cover) {
                entry
            } else {
                changed = true
                entry.copy(cover = fresh)
            }
        }
        if (changed) save(context, next)
    }

    /**
     * Removes many series in one write.
     *
     * The per-series [remove] rewrites the whole library JSON each call, so
     * doing this a thousand times over is quadratic — the same reason
     * [mergeAll] exists.
     */
    @Synchronized
    fun removeAll(context: Context, seriesIds: Set<String>) {
        if (seriesIds.isEmpty()) return
        val present = list(context)
        val kept = present.filterNot { it.seriesId in seriesIds }
        if (kept.size != present.size) save(context, kept)
        // Category assignments are another whole-store JSON blob. Remove the
        // selected ids in one pass/write instead of serializing it once per series.
        Categories.removeAssignmentsFor(context, seriesIds)
        // Chapter counts are only ever recorded for series in the library, so
        // leaving these behind is weight in a store that gets rewritten whole.
        SeriesIndex.forget(context, seriesIds)
    }

    /**
     * Backup-only removal: a missing favourite in one source must not delete
     * an unrelated saved series whose extension reuses the same series ID.
     */
    @Synchronized
    fun removeAllScoped(
        context: Context,
        identities: Set<Pair<String, String>>,
    ) {
        if (identities.isEmpty()) return
        val present = list(context)
        val kept = withoutLibraryIdentities(present, identities)
        if (kept.size == present.size) return
        val retainedIds = kept.mapTo(mutableSetOf()) { it.seriesId }
        val goneIds = present.asSequence()
            .filter { (it.sourceId to it.seriesId) in identities }
            .map { it.seriesId }
            .filterNot { it in retainedIds }
            .toSet()
        save(context, kept)
        if (goneIds.isNotEmpty()) {
            Categories.removeAssignmentsFor(context, goneIds)
            SeriesIndex.forget(context, goneIds)
        }
    }

    /** Removes the series and clears its category assignments. */
    @Synchronized
    fun remove(context: Context, sourceId: String, seriesId: String) {
        val present = list(context)
        val kept = present.filterNot {
            it.seriesId == seriesId && it.sourceId == sourceId
        }
        if (kept.size == present.size) return
        save(context, kept)
        // Shared category/count stores remain seriesId-only. Do not purge their
        // metadata while an older hidden entry from another source still exists.
        if (kept.none { it.seriesId == seriesId }) {
            Categories.setCategoriesFor(context, seriesId, emptySet())
            SeriesIndex.forget(context, setOf(seriesId))
        }
    }
}
