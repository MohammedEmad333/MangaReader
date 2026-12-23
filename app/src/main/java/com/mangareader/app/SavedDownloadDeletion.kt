package com.mangareader.app

import android.content.Context
import java.io.File
import java.io.IOException

internal const val SAVED_DELETE_CHANGED = "Saved chapters changed. Reopen the series from Downloads and try again."
private const val SAVED_DELETE_UNSAFE = "Could not verify every selected download. No chapters were deleted."

internal data class SavedChapterDeleteResult(
    val removedIds: Set<String> = emptySet(),
    val error: String? = null,
)

/** Index ownership must be exact; an alias or a shared ID is not deletion authority. */
internal fun ownsSavedDeletion(
    records: List<DownloadIndexRecord>, sourceId: String, seriesId: String, ids: Set<String>,
): Boolean {
    if (ids.isEmpty() || sourceId.isBlank() || seriesId.isBlank() || ids.any { it.isBlank() }) return false
    val owners = records.asSequence().filter { it.chapterId in ids }.groupBy { it.chapterId }
    return ids.all { id ->
        owners[id]?.singleOrNull()?.let { it.sourceId == sourceId && it.seriesId == seriesId } == true
    }
}

/** List only a plain chapter folder and its owned files. Never follow a link or remove unknown contents. */
internal fun savedDeletionFiles(directory: File): List<File>? {
    if (!directory.isDirectory || directory.canonicalFile != directory.absoluteFile) return null
    val children = directory.listFiles() ?: return null
    val marker = File(directory, DOWNLOAD_COMPLETE_MARKER)
    if (children.none { it == marker && it.isFile }) return null
    val ordered = mutableListOf<File>()
    for (child in children.sortedBy { it.name }) {
        if (child.canonicalFile != child.absoluteFile) return null
        when {
            child.isFile && (
                child.name in setOf(DOWNLOAD_COMPLETE_MARKER, DownloadPaths.ID_MARKER, DOWNLOAD_CBZ, ".chapter.cbz.tmp", ".complete.tmp") ||
                    isStoredChapterPage(child) || isIndexedUnreadableChapterPage(child) || savedPagePartial(child.name)
                ) -> Unit
            child.isDirectory && child.name == DOWNLOAD_CBZ_STAGING -> {
                val staged = child.listFiles() ?: return null
                if (staged.any { !it.isFile || it.canonicalFile != it.absoluteFile ||
                        (it.name !in setOf(".page-count", ".page-count.tmp") &&
                            !isStoredChapterPage(it) && !isIndexedUnreadableChapterPage(it) && !savedPagePartial(it.name))
                    }) return null
                ordered += staged.sortedBy { it.name }
            }
            else -> return null
        }
        // Put completion/identity markers last so a failed delete leaves the
        // remaining payload and its ownership discoverable by the storage audit.
        if (child.name !in setOf(DOWNLOAD_COMPLETE_MARKER, DownloadPaths.ID_MARKER)) ordered += child
    }
    ordered += marker
    children.firstOrNull { it.name == DownloadPaths.ID_MARKER }?.let { ordered += it }
    return ordered
}

private val partialSavedPageName = Regex("[0-9]{4}\\.[0-9]+\\.part")
private fun savedPagePartial(name: String) = partialSavedPageName.matches(name)

private data class DeletionTarget(val directory: File, val files: List<File>)

/**
 * Reuse the strict saved-reader path resolver, but never extract or touch a cache.
 * A complete preflight is required before the first deletion. A real filesystem
 * failure after that can still leave a partial batch, which is reported exactly.
 */
internal fun deleteVerifiedSavedChapters(
    context: Context,
    sourceId: String,
    seriesId: String,
    ids: Set<String>,
    storage: DownloadStorageKey,
    checkpoint: () -> Unit = {},
): SavedChapterDeleteResult {
    if (!storage.allowed) return SavedChapterDeleteResult(error = SAVED_DELETE_CHANGED)
    val app = context.applicationContext
    val revision = DownloadIndex.revision()
    var result = SavedChapterDeleteResult(error = "Finish download recovery before deleting saved chapters.")
    val removed = linkedSetOf<String>()
    val attempted = linkedSetOf<String>()
    fun ensureCurrent() {
        checkpoint()
        DownloadIndex.checkCurrent(app, revision, storage)
        if (ids.any { DownloadQueue.isQueued(it) || DownloadQueue.activeId == it }) {
            throw IOException("A selected chapter has a running or queued download")
        }
    }
    DownloadIndex.withOrdinaryDownloadRefresh(app) {
        try {
            ensureCurrent()
            val selected = StorageLocation.chosen(app)
            if (selected != null && StorageLocation.appFolderIn(selected).let { !it.isDirectory || !it.canRead() }) {
                throw IOException("The selected storage is unavailable")
            }
            val index = File(app.filesDir.canonicalFile, "downloads_index.json")
            if (!index.isFile || index.canonicalFile != index || File(index.path + ".bak").exists()) {
                throw IOException("The current download index could not be verified")
            }
            val (readable, records) = readDownloadIndexReadOnly(app)
            if (!readable || !ownsSavedDeletion(records, sourceId, seriesId, ids)) throw IOException("Chapter ownership is uncertain")
            val bindings = readSavedChapterBindings(app, ids)
            fun target(id: String): DeletionTarget {
                val directory = findSavedChapterDirectory(app.filesDir, selected, storage.allowed,
                    id, bindings.getValue(id), checkpoint)
                return DeletionTarget(directory, savedDeletionFiles(directory)
                    ?: throw IOException("The chapter folder has unknown contents"))
            }
            val targets = ids.associateWith(::target)
            if (targets.values.map { it.directory }.toSet().size != targets.size) {
                throw IOException("Selected chapters refer to the same folder")
            }
            ensureCurrent()
            val (stillReadable, stillOwned) = readDownloadIndexReadOnly(app)
            if (!stillReadable || !ownsSavedDeletion(stillOwned, sourceId, seriesId, ids) ||
                readSavedChapterBindings(app, ids) != bindings || ids.any { target(it) != targets[it] }
            ) throw IOException("The selected chapters changed")
            for ((id, expected) in targets) {
                ensureCurrent()
                val checked = target(id)
                if (checked != expected) throw IOException("The selected chapter changed")
                attempted += id
                // Never use deleteRecursively(), which could follow a directory
                // symlink introduced between checks.
                for (file in checked.files) {
                    if (file.canonicalFile != file.absoluteFile || !file.delete()) {
                        throw IOException("A saved chapter file could not be removed")
                    }
                }
                if (!expected.directory.delete()) throw IOException("A saved chapter folder could not be removed")
                removed += id
                removeEmptySeriesFolder(expected.directory)
            }
            result = SavedChapterDeleteResult(removed.toSet())
        } catch (_: IOException) {
            result = SavedChapterDeleteResult(removed.toSet(), if (attempted.isNotEmpty()) deletionStopped(removed.size) else SAVED_DELETE_UNSAFE)
        } catch (_: SecurityException) {
            result = SavedChapterDeleteResult(removed.toSet(), if (attempted.isNotEmpty()) deletionStopped(removed.size) else SAVED_DELETE_UNSAFE)
        } finally {
            if (removed.isNotEmpty()) {
                val saved = DownloadIndexStorage.update(app) { current ->
                    current.filterNot { it.chapterId in removed && it.sourceId == sourceId && it.seriesId == seriesId }
                }
                if (!saved && result.error == null) {
                    result = result.copy(error = "Downloads were deleted, but the list could not be saved. Refresh Downloads.")
                }
            }
            // Leave path reservations in place, so a redownload reuses the same
            // source-qualified folder. Refresh only the affected display rows.
            if (attempted.isNotEmpty()) Downloads.invalidateChapter(attempted)
        }
    }
    return result
}

/**
 * Remove the series folder once its last chapter is gone. Only the readable
 * `downloads/<source>/<series>/<chapter>` layout has one, so the depth is checked
 * and shared folders are never candidates. [File.delete] refuses a folder that
 * still holds anything, and a leftover empty folder is not a failed deletion.
 */
internal fun removeEmptySeriesFolder(chapterDirectory: File): Boolean {
    val series = chapterDirectory.parentFile ?: return false
    if (series.parentFile?.parentFile?.name != StorageLocation.DOWNLOADS) return false
    return try {
        series.canonicalFile == series.absoluteFile && series.isDirectory && series.delete()
    } catch (_: IOException) {
        false
    } catch (_: SecurityException) {
        false
    }
}

private fun deletionStopped(removed: Int): String = when (removed) {
    0 -> "Could not finish deleting the selected downloads. Check storage before trying again."
    1 -> "Deleted 1 download before stopping. Check storage before trying the rest."
    else -> "Deleted $removed downloads before stopping. Check storage before trying the rest."
}
