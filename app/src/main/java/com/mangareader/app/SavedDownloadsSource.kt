package com.mangareader.app

import android.content.Context
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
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
    private val chapterMetadata = entry.chapters.associateBy { it.chapterId }
    private val chapterIds = chapters.mapTo(mutableSetOf()) { it.id }

    fun progressLabel(chapter: Chapter, pageCount: Int?): String {
        val key = chapterKeyOf(id, chapter)
        return savedChapterProgressLabel(ReadState.isRead(app, key), savedPage(app, key), pageCount)
    }

    fun displayMetadata(snapshot: DownloadDisplaySnapshot?): Map<String, DownloadedChapter> {
        val seriesSnapshot = snapshot?.takeIf { DownloadDisplaySnapshotCodec.usable(it, storage, System.currentTimeMillis()) }
            ?.items?.firstOrNull { it.sourceId == id && it.seriesId == series.id }
        return seriesSnapshot?.let { item -> chapterMetadata + item.chapters.associateBy { it.chapterId } }
            ?: chapterMetadata
    }

    suspend fun deleteChapters(chapterIds: Set<String>): SavedChapterDeleteResult = withContext(Dispatchers.IO) {
        if (chapterIds.isEmpty() || !this@SavedDownloadsSource.chapterIds.containsAll(chapterIds)) {
            return@withContext SavedChapterDeleteResult(error = SAVED_DELETE_CHANGED)
        }
        val job = coroutineContext
        deleteVerifiedSavedChapters(app, id, series.id, chapterIds, storage) { job.ensureActive() }
    }

    override suspend fun listSeries(): List<Series> = listOf(series)
    override suspend fun listChapters(series: Series): List<Chapter> =
        if (series.id == this.series.id) chapters else emptyList()

    override suspend fun loadPages(chapter: Chapter): List<File> = withContext(Dispatchers.IO) {
        val job = coroutineContext
        if (chapter.id !in chapterIds) throw SavedChapterOpenException(SAVED_CHAPTER_MISSING)
        readSavedChapter(app, id, series.id, chapter.id, storage) { job.ensureActive() }
    }

    suspend fun openReaderChapter(chapter: Chapter): SavedReaderChapter = withContext(Dispatchers.IO) {
        val job = coroutineContext
        if (chapter.id !in chapterIds) throw SavedChapterOpenException(SAVED_CHAPTER_MISSING)
        prepareSavedReaderChapter(app, id, series.id, chapter.id, storage) { job.ensureActive() }
    }
}

internal const val SAVED_CHAPTER_MISSING = "This saved chapter is missing. Check Downloads or reconnect its storage."
internal const val SAVED_CHAPTER_DAMAGED = "This saved chapter is incomplete or damaged. Check or repair it in Downloads."
internal const val CHAPTER_CHANGED = "Downloads changed. Go back to Downloads and try again."
private const val BINDING_UNAVAILABLE = "The saved folder could not be verified. Check Downloads and try again."
internal const val STORAGE_UNAVAILABLE = "Reconnect the selected download folder or restore its storage permission, then try again."

internal data class SavedChapterBinding(val relativePath: String?)

private fun savedChapterBinding(context: Context, chapterId: String): SavedChapterBinding =
    readSavedChapterBindings(context, setOf(chapterId)).getValue(chapterId)

internal fun readSavedChapterBindings(context: Context, ids: Set<String>): Map<String, SavedChapterBinding> {
    // Read the last atomically published mapping as data. No path-index monitor,
    // recovery, or permission/write probe. The live chapter marker still has to agree.
    val disk = readDownloadPathIndexReadOnly(context)
    if (disk.fileExists && (!disk.readable || disk.loadedFromBackup || ids.any { it in disk.invalidChapterIds })) {
        throw SavedChapterOpenException(BINDING_UNAVAILABLE)
    }
    val paths = disk.chapters
    val selected = ids.associateWith { paths[it] }
    val selectedPaths = selected.values.filterNotNull().toSet()
    val counts = paths.values.asSequence().filter { it in selectedPaths }.groupingBy { it }.eachCount()
    return selected.mapValues { (_, relative) ->
        if (relative != null && (!isSafeStoredChapterPath(relative) || counts[relative] != 1)) {
            throw SavedChapterOpenException(BINDING_UNAVAILABLE)
        }
        SavedChapterBinding(relative)
    }
}

/** Normalize the trusted base (Android can alias filesDir), never an escaping child. */
private fun childIfPlain(base: File, relative: String): File? {
    val child = File(base, relative)
    if (!child.exists()) return null
    return child.takeIf { it.canonicalFile == it.absoluteFile }
        ?: throw SavedChapterOpenException(BINDING_UNAVAILABLE)
}

internal fun findSavedChapterDirectory(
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
private fun <T> checkedSavedPages(
    directory: File,
    checkpoint: () -> Unit,
    onFiles: (List<File>) -> T,
    openCbz: (String?) -> T,
): T {
    if (childIfPlain(directory, DOWNLOAD_COMPLETE_MARKER)?.isFile != true) {
        throw SavedChapterOpenException(SAVED_CHAPTER_DAMAGED)
    }
    val marker = readDownloadCompletionMarker(directory)
    if (isCbzCompletionMarker(marker)) {
        return openCbz(marker)
    }
    val children = directory.listFiles() ?: throw SavedChapterOpenException(STORAGE_UNAVAILABLE)
    val report = inspectOfflineChapterEntries(directory, children, { page ->
        page.canonicalFile == page.absoluteFile && isUsableReaderPage(page)
    }, checkpoint)
    if (!report.isComplete) throw SavedChapterOpenException(SAVED_CHAPTER_DAMAGED)
    val pages = children.filter(::isStoredChapterPage).sortedBy { it.name.substringBefore('.').toIntOrNull() ?: Int.MAX_VALUE }
    if (pages.size != report.expectedPages) throw SavedChapterOpenException(SAVED_CHAPTER_DAMAGED)
    return onFiles(pages)
}

/** The reader session leases this top-level cache key while the pages remain visible. */
internal fun openCachedCbzPages(
    context: Context,
    chapterId: String,
    directory: File,
    marker: String?,
    firstPageOnly: Boolean = false,
    checkpoint: () -> Unit = {},
): List<File> {
    val count = cbzPageCount(marker) ?: throw SavedChapterOpenException(SAVED_CHAPTER_DAMAGED)
    val cache = Downloads.cacheDirFor(context, chapterId)
    val lease = ReaderPageCache.acquire(cache.name)
    try {
        return readDownloadedCbzPages(File(directory, DOWNLOAD_CBZ), count,
            File(cache, "cbz"), firstPageOnly, checkpoint).also { ReaderPageCache.touch(cache) }
    } catch (_: IOException) {
        throw SavedChapterOpenException("This saved CBZ is damaged or could not be opened. Check download storage or download it again.")
    } finally {
        lease.close()
        ReaderPageCache.requestPrune()
    }
}

internal fun readSavedChapter(
    context: Context,
    sourceId: String,
    seriesId: String,
    chapterId: String,
    storage: DownloadStorageKey,
    checkpoint: () -> Unit = {},
): List<File> = resolveSavedReaderChapter(context, sourceId, seriesId, chapterId, storage, checkpoint, { it }) { dir, marker, _ ->
    openCachedCbzPages(context, chapterId, dir, marker, checkpoint = checkpoint)
}

private fun prepareSavedReaderChapter(
    context: Context,
    sourceId: String,
    seriesId: String,
    chapterId: String,
    storage: DownloadStorageKey,
    checkpoint: () -> Unit,
): SavedReaderChapter = resolveSavedReaderChapter<SavedReaderChapter>(
    context, sourceId, seriesId, chapterId, storage, checkpoint, onFiles = { SavedReaderChapter.Files(it) },
) { dir, marker, verifyBinding ->
    SavedReaderChapter.Cbz(SavedCbzReader.open(context, chapterId, dir, marker, verifyBinding))
}

private fun <T> resolveSavedReaderChapter(
    context: Context,
    sourceId: String,
    seriesId: String,
    chapterId: String,
    storage: DownloadStorageKey,
    checkpoint: () -> Unit,
    onFiles: (List<File>) -> T,
    openCbz: (File, String?, () -> Unit) -> T,
): T {
    val app = context.applicationContext
    val revision = DownloadIndex.revision()
    fun ensureStorageCurrent() {
        val currentStorage = DownloadStorageKey.current(app)
        if (currentStorage.path == storage.path && storage.allowed && !currentStorage.allowed) {
            throw SavedChapterOpenException(STORAGE_UNAVAILABLE)
        }
        if (currentStorage != storage) {
            throw SavedChapterOpenException(CHAPTER_CHANGED)
        }
        if (DownloadIndex.reviewedRecoveryInProgress() || reviewedRecoveryHasPendingJournal(app)) {
            throw SavedChapterOpenException("Finish reviewed download recovery before opening this saved chapter.")
        }
    }
    fun ensureCurrent() {
        ensureStorageCurrent()
        if (DownloadIndex.revision() != revision) throw SavedChapterOpenException(CHAPTER_CHANGED)
    }
    try {
        checkpoint()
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
        val initiallyMarked = File(directory, DownloadPaths.ID_MARKER).exists()
        val verifiedRevision = AtomicLong(revision)
        fun verifyBinding() {
            ensureStorageCurrent()
            val currentRevision = DownloadIndex.revision()
            if (currentRevision != verifiedRevision.get()) {
                // A different chapter can finish downloading while this reader is open.
                val (indexReadable, currentRecords) = readDownloadIndexReadOnly(app)
                val currentOwners = currentRecords.asSequence().filter { it.chapterId == chapterId }
                    .map { it.sourceId to it.seriesId }.toSet()
                if (!indexReadable || currentOwners != owners || savedChapterBinding(app, chapterId) != binding ||
                    findSavedChapterDirectory(app.filesDir, StorageLocation.chosen(app), storage.allowed,
                        chapterId, binding, {}) != directory
                ) throw SavedChapterOpenException(CHAPTER_CHANGED)
                if (DownloadIndex.revision() != currentRevision) throw SavedChapterOpenException(CHAPTER_CHANGED)
                verifiedRevision.set(currentRevision)
            }
            val (marked, markerId) = readChapterMarker(directory)
            if ((initiallyMarked || marked) && markerId != chapterId) {
                throw SavedChapterOpenException(BINDING_UNAVAILABLE)
            }
        }
        val chapter = checkedSavedPages(directory, checkpoint, onFiles) { marker ->
            openCbz(directory, marker, ::verifyBinding)
        }
        checkpoint()
        if (savedChapterBinding(app, chapterId) != binding) throw SavedChapterOpenException(CHAPTER_CHANGED)
        ensureCurrent()
        return chapter
    } catch (error: SavedChapterOpenException) {
        throw error
    } catch (_: SecurityException) {
        throw SavedChapterOpenException(STORAGE_UNAVAILABLE)
    } catch (_: IOException) {
        throw SavedChapterOpenException(SAVED_CHAPTER_DAMAGED)
    }
}
