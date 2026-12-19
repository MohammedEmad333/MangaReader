package com.mangareader.app

import android.content.Context
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal class SavedChapterOpenException(message: String) : IOException(message)

/** A reader source with no extension, HTTP fallback, recovery, or download operations. */
internal class SavedDownloadsSource(context: Context, private val entry: DownloadedSeries) : Source {
    private val app = context.applicationContext
    private val storage = DownloadStorageKey.current(app)
    override val id = entry.sourceId
    override val name = "Downloads"
    val series = Series(entry.seriesId, entry.title, entry.cover.ifBlank { null })
    val chapters = entry.chapters.distinctBy { it.chapterId }
        .map { Chapter(it.chapterId, it.name.ifBlank { "Saved chapter" }) }
        .sortedBy { naturalSortKey(it.name) }
    private val chapterIds = chapters.mapTo(mutableSetOf()) { it.id }

    override suspend fun listSeries(): List<Series> = listOf(series)
    override suspend fun listChapters(series: Series): List<Chapter> =
        if (series.id == this.series.id) chapters else emptyList()

    override suspend fun loadPages(chapter: Chapter): List<File> = withContext(Dispatchers.IO) {
        val job = coroutineContext
        if (chapter.id !in chapterIds) throw SavedChapterOpenException(SAVED_CHAPTER_MISSING)
        readSavedChapter(app, id, series.id, chapter.id, storage) { job.ensureActive() }
    }
}

internal const val SAVED_CHAPTER_MISSING = "This saved chapter is missing. Check Downloads or reconnect its storage."
internal const val SAVED_CHAPTER_DAMAGED = "This saved chapter is incomplete or damaged. Check or repair it in Downloads."
private const val CHAPTER_CHANGED = "Downloads changed. Go back to Downloads and try again."
private const val BINDING_UNAVAILABLE = "The saved folder could not be verified. Check Downloads and try again."
private const val STORAGE_UNAVAILABLE = "Reconnect the selected download folder or restore its storage permission, then try again."

private data class SavedChapterBinding(val relativePath: String?)

private fun savedChapterBinding(context: Context, chapterId: String): SavedChapterBinding {
    // Read the last atomically published mapping as data. No path-index monitor,
    // recovery, or permission/write probe. The live chapter marker still has to agree.
    val disk = readDownloadPathIndexReadOnly(context)
    if (disk.fileExists && (!disk.readable || disk.loadedFromBackup || chapterId in disk.invalidChapterIds)) {
        throw SavedChapterOpenException(BINDING_UNAVAILABLE)
    }
    val paths = disk.chapters
    val relative = paths[chapterId]
    if (relative != null && (!isSafeStoredChapterPath(relative) || paths.any { (other, path) ->
            other != chapterId && path == relative
        })) throw SavedChapterOpenException(BINDING_UNAVAILABLE)
    return SavedChapterBinding(relative)
}

/** Normalize the trusted base (Android can alias filesDir), never an escaping child. */
private fun childIfPlain(base: File, relative: String): File? {
    val child = File(base, relative)
    if (!child.exists()) return null
    return child.takeIf { it.canonicalFile == it.absoluteFile }
        ?: throw SavedChapterOpenException(BINDING_UNAVAILABLE)
}

private fun findSavedChapterDirectory(
    internalBase: File,
    selected: File?,
    externalAllowed: Boolean,
    chapterId: String,
    binding: SavedChapterBinding,
    checkpoint: () -> Unit,
): File {
    val selectedBase = selected?.let(StorageLocation::appFolderIn)
    val downloadsBases = listOfNotNull(internalBase, selectedBase.takeIf { externalAllowed })
    val legacyBases = downloadsBases + listOfNotNull(selected.takeIf { externalAllowed })
    val hashedName = offlineKey(chapterId)
    val candidates = LinkedHashMap<File, Boolean>()
    fun candidate(base: File, relative: String, requireMarker: Boolean) {
        checkpoint()
        val directory = childIfPlain(base.canonicalFile, relative) ?: return
        if (!directory.isDirectory) throw SavedChapterOpenException(BINDING_UNAVAILABLE)
        candidates[directory] = candidates[directory] == true || requireMarker
    }
    for (base in downloadsBases) {
        binding.relativePath?.let { candidate(base, "${StorageLocation.DOWNLOADS}/$it", true) }
        candidate(base, "${StorageLocation.DOWNLOADS}/$hashedName", false)
    }
    for (base in legacyBases) candidate(base, "${StorageLocation.CHAPTERS}/$hashedName", false)
    if (candidates.isEmpty()) {
        if (selectedBase != null && (!externalAllowed || !selectedBase.isDirectory || !selectedBase.canRead())) {
            throw SavedChapterOpenException(STORAGE_UNAVAILABLE)
        }
        throw SavedChapterOpenException(SAVED_CHAPTER_MISSING)
    }
    val (directory, requireMarker) = candidates.entries.singleOrNull()
        ?: throw SavedChapterOpenException(BINDING_UNAVAILABLE)
    val (marked, markerId) = readChapterMarker(directory)
    if ((requireMarker || marked) && markerId != chapterId) {
        throw SavedChapterOpenException(BINDING_UNAVAILABLE)
    }
    return directory
}

/** Inspect a single listing and hand those same ordered files to the reader. */
private fun checkedSavedPages(directory: File, checkpoint: () -> Unit): List<File> {
    if (childIfPlain(directory, ".complete")?.isFile != true) {
        throw SavedChapterOpenException(SAVED_CHAPTER_DAMAGED)
    }
    val children = directory.listFiles() ?: throw SavedChapterOpenException(STORAGE_UNAVAILABLE)
    val report = inspectOfflineChapterEntries(directory, children, { page ->
        page.canonicalFile == page.absoluteFile && isUsableReaderPage(page)
    }, checkpoint)
    if (!report.isComplete) throw SavedChapterOpenException(SAVED_CHAPTER_DAMAGED)
    return children.filter(::isStoredChapterPage).sortedBy { it.name.substringBefore('.').toIntOrNull() ?: Int.MAX_VALUE }
        .also { if (it.size != report.expectedPages) throw SavedChapterOpenException(SAVED_CHAPTER_DAMAGED) }
}

internal fun readSavedChapter(
    context: Context,
    sourceId: String,
    seriesId: String,
    chapterId: String,
    storage: DownloadStorageKey,
    checkpoint: () -> Unit = {},
): List<File> {
    val app = context.applicationContext
    val revision = DownloadIndex.revision()
    fun ensureCurrent() {
        checkpoint()
        val currentStorage = DownloadStorageKey.current(app)
        if (currentStorage.path == storage.path && storage.allowed && !currentStorage.allowed) {
            throw SavedChapterOpenException(STORAGE_UNAVAILABLE)
        }
        if (DownloadIndex.revision() != revision || currentStorage != storage) {
            throw SavedChapterOpenException(CHAPTER_CHANGED)
        }
        if (DownloadIndex.reviewedRecoveryInProgress() || reviewedRecoveryHasPendingJournal(app)) {
            throw SavedChapterOpenException("Finish reviewed download recovery before opening this saved chapter.")
        }
    }
    try {
        ensureCurrent()
        val (readable, records) = readDownloadIndexReadOnly(app)
        if (!readable) throw SavedChapterOpenException(BINDING_UNAVAILABLE)
        val owners = records.asSequence().filter { it.chapterId == chapterId }
            .map { it.sourceId to it.seriesId }.toSet()
        if (owners.isEmpty()) throw SavedChapterOpenException(SAVED_CHAPTER_MISSING)
        if (owners != setOf(sourceId to seriesId)) throw SavedChapterOpenException(BINDING_UNAVAILABLE)
        val binding = savedChapterBinding(app, chapterId)
        val directory = findSavedChapterDirectory(app.filesDir, StorageLocation.chosen(app), storage.allowed,
            chapterId, binding, checkpoint)
        val pages = checkedSavedPages(directory, checkpoint)
        if (savedChapterBinding(app, chapterId) != binding) throw SavedChapterOpenException(CHAPTER_CHANGED)
        ensureCurrent()
        return pages
    } catch (error: SavedChapterOpenException) {
        throw error
    } catch (_: SecurityException) {
        throw SavedChapterOpenException(STORAGE_UNAVAILABLE)
    } catch (_: IOException) {
        throw SavedChapterOpenException(SAVED_CHAPTER_DAMAGED)
    }
}
