package com.mangareader.app

import android.content.Context
import android.content.SharedPreferences
import android.net.Uri
import android.provider.DocumentsContract
import androidx.documentfile.provider.DocumentFile
import org.json.JSONObject

internal data class NativeRestoreModesPreview(
    val replace: BackupRestorePreview,
    val add: NativeAdditiveRestorePlan?,
)

internal data class NativeRestoreApplied(
    val titles: Int,
    val categories: Int,
    val memberships: Int,
    val readMarks: Int,
    val bookmarks: Int,
) {
    fun message(): String = buildString {
        appendLine("Added missing library data.")
        appendLine("Titles: $titles · Categories: $categories · Category assignments: $memberships")
        append("Read marks: $readMarks · Bookmarks: $bookmarks")
    }
}

internal fun previewNativeAdditiveRestore(
    context: Context,
    archive: JSONObject,
): NativeAdditiveRestorePlan = makeNativeAdditiveRestorePlan(
    archive = archive,
    current = prefs(context).all,
    availability = nativeRestoreAvailability(context).probing,
)

/** Called only after the existing backup format verification and, where applicable, unlock. */
internal fun applyNativeAdditiveRestore(
    context: Context,
    archive: JSONObject,
    reviewed: NativeAdditiveRestorePlan,
    selection: NativeRestoreSelection,
): NativeRestoreApplied {
    val device = nativeRestoreAvailability(context)
    val preferences = prefs(context)
    // Query the local document provider outside preference writer locks. Only
    // URIs verified by this fresh pass are eligible when we take the locks.
    makeNativeAdditiveRestorePlan(archive, preferences.all, device.probing, selection)
    val availability = device.checkedOnly()
    val latest = withLibraryProgressLocks {
        val current = preferences.all
        val latest = makeNativeAdditiveRestorePlan(archive, current, availability, selection)
        val selected = latest.selected(selection)
        require(selected == reviewed.selected(selection)) {
            "Local library data or source access changed. Review the backup again before adding anything."
        }
        val writes = selected.flatMap { it.writes.entries }.associate { it.toPair() }
        require(writes.isNotEmpty()) { "There is no missing data selected to add." }
        commitNativeAdditiveWrites(preferences, current, writes)
        latest
    }
    // This is a derived cache, separate from the confirmed write. Never save or
    // reconcile chapter downloads while repairing counts from existing lists.
    if (selection.readMarks && latest.readMarks.writes.isNotEmpty()) {
        runCatching { refreshNativeRestoreCounts(context, latest.readMarks.writes.keys) }
    }
    return NativeRestoreApplied(
        latest.library.primary.added, latest.library.categoriesAdded, latest.library.membershipsAdded,
        latest.readMarks.primary.added, latest.bookmarks.primary.added,
    )
}

private fun commitNativeAdditiveWrites(
    preferences: SharedPreferences,
    before: Map<String, Any?>,
    writes: Map<String, Any>,
) {
    require(writes.all { (key, value) -> nativeAdditiveWriteAllowed(key, value) })
    val editor = preferences.edit()
    val rollback = preferences.edit()
    BackupCodec.writeValues(editor, writes)
    for (key in writes.keys) {
        if (key in before) BackupCodec.writeValues(rollback, mapOf(key to before[key]))
        else rollback.remove(key)
    }
    if (runCatching { editor.commit() }.getOrDefault(false)) return
    // SharedPreferences may already have published failed edits in memory.
    check(runCatching { rollback.commit() }.getOrDefault(false)) {
        "Adding data failed and Yomu could not verify the rollback. Check your library before retrying."
    }
    error("Yomu couldn't save the additions. Your prior library data was kept.")
}

private class DeviceRestoreAvailability(
    private val extensions: Set<String>,
    verify: (sourceId: String, document: String) -> Boolean,
) {
    private val checked = mutableMapOf<Pair<String, String>, Boolean>()
    val probing = NativeRestoreAvailability(extensions) { source, document ->
        checked.getOrPut(source to document) { verify(source, document) }
    }

    fun checkedOnly() = NativeRestoreAvailability(extensions) { source, document ->
        checked[source to document] == true
    }
}

private fun nativeRestoreAvailability(context: Context): DeviceRestoreAvailability {
    val sources = runCatching { SourceManager.extensionSources(context).map { it.id }.toSet() }
        .getOrDefault(emptySet())
    val localSources = SourceManager.list(context).filter { it.type == "local" && it.treeUri.isNotBlank() }
        .groupBy { it.id }
    val grants = runCatching {
        context.contentResolver.persistedUriPermissions.filter { it.isReadPermission }.mapTo(hashSetOf()) { it.uri }
    }.getOrDefault(emptySet())
    return DeviceRestoreAvailability(sources) { source, document ->
        runCatching {
            val tree = localSources[source]?.singleOrNull()?.treeUri?.let(Uri::parse) ?: return@runCatching false
            val candidate = Uri.parse(document)
            tree in grants && candidate.scheme == "content" && candidate.authority == tree.authority &&
                DocumentsContract.isTreeUri(candidate) && DocumentsContract.isDocumentUri(context, candidate) &&
                DocumentsContract.getTreeDocumentId(candidate) == DocumentsContract.getTreeDocumentId(tree) &&
                DocumentFile.fromSingleUri(context, candidate)?.canRead() == true
        }.getOrDefault(false)
    }
}

private fun refreshNativeRestoreCounts(context: Context, restoredReadKeys: Set<String>) {
    val keys = restoredReadKeys.mapTo(hashSetOf()) { it.removePrefix("read:") }
    val sourceIds = keys.mapTo(hashSetOf()) { it.substringBefore('|') }
    val old = SeriesIndex.all(context)
    val updates = buildMap {
        for (entry in Library.list(context)) {
            if (entry.sourceId !in sourceIds) continue
            val chapters = ChapterCache.load(context, entry.sourceId, entry.seriesId)
            if (chapters.none { chapterKeyOf(entry.sourceId, it) in keys }) continue
            SeriesIndex.countsFor(context, entry.sourceId, chapters, old[entry.seriesId]?.sweptAt ?: 0L)
                ?.let { put(entry.seriesId, it) }
        }
    }
    SeriesIndex.recordAll(context, updates)
}
