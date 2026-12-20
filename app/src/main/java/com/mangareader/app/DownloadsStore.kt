package com.mangareader.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.io.IOException

/**
 * Persistent aliases from the chapter id a source returns now to the id that
 * was used when the chapter was downloaded.
 *
 * Extension updates sometimes change a chapter URL/id while leaving the chapter
 * itself unchanged. The download index can still list the old id, but the series
 * screen asks Downloads about the new id. Keeping that relationship here lets
 * every existing Downloads API keep using the current id while resolving the
 * already-downloaded directory underneath it.
 */
object Downloads {

    private const val MARKER = DOWNLOAD_COMPLETE_MARKER

    fun downloadsRoot(context: Context): File =
        File(StorageLocation.base(context), StorageLocation.DOWNLOADS)

    /**
     * Where a chapter's pages are.
     *
     * The public/current chapter id is first resolved through DownloadAliases.
     * This is deliberately below every caller: badges, filters, the reader,
     * deletion, and size calculations must all agree on the same folder.
     */
    fun dirFor(context: Context, chapterId: String): File = dirFor(context, chapterId, null)

    internal fun dirFor(context: Context, chapterId: String, checkpoint: (() -> Unit)?): File {
        val storedId = DownloadAliases.resolve(context, chapterId)
        checkpoint?.invoke()
        val assigned = DownloadPaths.pathFor(context, storedId)
        return resolveDownloadDirectory(
            downloadsRoot(context), StorageLocation.downloadReadRoots(context),
            StorageLocation.legacyReadRoots(context), storedId, chapterId, assigned, checkpoint,
        )
    }

    fun cacheDirFor(context: Context, chapterId: String): File =
        File(context.applicationContext.cacheDir, "pages/${hashOf(chapterId)}")

    private val completion = java.util.concurrent.ConcurrentHashMap<String, Boolean>()
    private val sizes = java.util.concurrent.ConcurrentHashMap<String, Long>()

    private fun forget(chapterId: String) {
        completion.remove(chapterId)
        sizes.remove(chapterId)
    }

    fun invalidateCompletion(invalidateIndex: Boolean = true) {
        completion.clear()
        sizes.clear()
        if (invalidateIndex) DownloadIndex.invalidate()
    }

    fun isComplete(context: Context, chapterId: String): Boolean {
        // A positive cached result can become stale when Android storage cleanup,
        // SD-card removal or another process removes a page. Revalidate positive
        // results before treating the downloaded chapter as safe to open offline.
        return inspectOfflineChapter(dirFor(context, chapterId)).isComplete.also {
            completion[chapterId] = it
        }
    }

    fun markComplete(context: Context, chapterId: String, pageCount: Int) {
        val dir = dirFor(context, chapterId)
        if (!dir.exists()) return
        val changed = setOf(chapterId, DownloadAliases.resolve(context, chapterId))
        runCatching { File(dir, MARKER).writeText(pageCount.toString()) }
        runCatching { File(dir, DownloadPaths.ID_MARKER).writeText(chapterId) }
        invalidateChapter(changed)
    }

    internal fun markCbzComplete(context: Context, chapterId: String, directory: File, pages: List<File>, checkpoint: () -> Unit) {
        val changed = setOf(chapterId, DownloadAliases.resolve(context, chapterId))
        try {
            publishDownloadedCbz(directory, pages, checkpoint)
        } catch (error: IOException) {
            if (error is DownloadedCbzException) throw error
            throw DownloadedCbzException("Could not save the CBZ: ${error.message ?: "storage error"}", error)
        }
        invalidateChapter(changed)
    }

    internal fun invalidateChapter(changed: Set<String>) {
        changed.forEach(::forget)
        DownloadIndex.invalidateChapters(changed)
    }

    private fun archivePages(
        context: Context, chapterId: String, directory: File, marker: String?, checkpoint: () -> Unit,
    ): List<File> {
        val identity = File(directory, DownloadPaths.ID_MARKER)
        if (!identity.isFile || identity.readText().trim() !in setOf(chapterId, DownloadAliases.resolve(context, chapterId))) {
            throw SavedChapterOpenException(SAVED_CHAPTER_DAMAGED)
        }
        return openCachedCbzPages(context, chapterId, directory, marker, checkpoint = checkpoint)
    }

    /** Check saved storage before a reader asks the extension for a page list. */
    internal fun readerChapterOrNull(
        context: Context,
        chapterId: String,
        deferCbz: Boolean,
        checkpoint: () -> Unit,
    ): SavedReaderChapter? {
        val storage = DownloadStorageKey.current(context)
        val directory = dirFor(context, chapterId)
        val files = directory.listFiles() ?: return null
        val marker = runCatching { readDownloadCompletionMarker(directory) }.getOrNull()
        if (isCbzCompletionMarker(marker)) {
            if (!deferCbz) return SavedReaderChapter.Files(archivePages(context, chapterId, directory, marker, checkpoint))
            val canonicalDirectory = directory.canonicalFile
            fun verifyChapter() {
                val current = DownloadStorageKey.current(context)
                if (current.path == storage.path && storage.allowed && !current.allowed) {
                    throw SavedChapterOpenException(STORAGE_UNAVAILABLE)
                }
                if (current != storage || dirFor(context, chapterId).canonicalFile != canonicalDirectory) {
                    throw SavedChapterOpenException(CHAPTER_CHANGED)
                }
                val identity = File(canonicalDirectory, DownloadPaths.ID_MARKER)
                if (!identity.isFile || identity.canonicalFile != identity.absoluteFile ||
                    identity.readText().trim() !in setOf(chapterId, DownloadAliases.resolve(context, chapterId))
                ) throw SavedChapterOpenException(SAVED_CHAPTER_DAMAGED)
            }
            return SavedReaderChapter.Cbz(SavedCbzReader.open(context, chapterId, canonicalDirectory, marker, ::verifyChapter))
        }
        val inspection = inspectOfflineChapterEntries(directory, files, ::isUsableReaderPage, checkpoint)
        return if (inspection.isComplete && !inspection.isCbz) SavedReaderChapter.Files(loosePages(files)) else null
    }

    /** Check saved storage before a reader asks the extension for a page list. */
    internal fun readerPagesOrNull(context: Context, chapterId: String, checkpoint: () -> Unit): List<File>? {
        val directory = dirFor(context, chapterId)
        val files = directory.listFiles() ?: return null
        val marker = runCatching { readDownloadCompletionMarker(directory) }.getOrNull()
        if (isCbzCompletionMarker(marker)) return archivePages(context, chapterId, directory, marker, checkpoint)
        val inspection = inspectOfflineChapterEntries(directory, files, ::isUsableReaderPage, checkpoint)
        return if (inspection.isComplete && !inspection.isCbz) loosePages(files) else null
    }

    fun pages(context: Context, chapterId: String): List<File> {
        val directory = dirFor(context, chapterId)
        val marker = runCatching { readDownloadCompletionMarker(directory) }.getOrNull()
        if (isCbzCompletionMarker(marker)) return archivePages(context, chapterId, directory, marker) {}
        return loosePages(directory.listFiles().orEmpty())
    }

    private fun loosePages(files: Array<out File>): List<File> = files
            .filter(::isStoredChapterPage)
            .sortedWith(compareBy<File> { it.name.substringBefore('.').toIntOrNull() ?: Int.MAX_VALUE }
                .thenBy { it.name })

    fun delete(context: Context, chapterId: String) = deleteMany(context, listOf(chapterId))

    fun deleteMany(context: Context, chapterIds: Collection<String>) {
        val ids = chapterIds.filter { it.isNotBlank() }.toSet()
        val changed = ids + ids.map { DownloadAliases.resolve(context, it) }
        try {
            deleteChapterDirectories(context, ids)
        } finally {
            DownloadIndex.invalidateChapters(changed)
        }
    }

    /** Resolve locations first and publish once the batch's files and metadata have been handled. */
    internal fun deleteChapterDirectories(context: Context, ids: Set<String>): Set<String> {
        data class Target(val publicId: String, val storedId: String, val dir: File)

        val targets = ids.map { id ->
            Target(id, DownloadAliases.resolve(context, id), dirFor(context, id))
        }
        val deletedPaths = targets.map { it.dir }.distinctBy { it.absolutePath }.filter { dir ->
            // Do not drop an identity/path when storage is inaccessible or a delete failed.
            runCatching { dir.isDirectory && dir.deleteRecursively() && !dir.exists() }.getOrDefault(false)
        }.mapTo(mutableSetOf()) { it.absolutePath }
        val deleted = targets.filter { it.dir.absolutePath in deletedPaths }
        deleted.distinctBy { it.dir.parentFile?.absolutePath ?: it.dir.absolutePath }
            .forEach { pruneEmptyParents(context, it.dir) }
        DownloadPaths.forgetMany(context, deleted.map { it.storedId })
        DownloadAliases.forgetMany(context, deleted.map { it.publicId })
        targets.forEach { forget(it.publicId); forget(it.storedId) }
        return deleted.mapTo(mutableSetOf()) { it.publicId }
    }

    private fun pruneEmptyParents(context: Context, from: File) {
        runCatching {
            val stops = (StorageLocation.downloadReadRoots(context) +
                StorageLocation.legacyReadRoots(context)).mapTo(mutableSetOf()) { it.absolutePath }
            var parent = from.parentFile
            var levels = 0
            while (parent != null && levels < 2 && parent.absolutePath !in stops) {
                if (parent.listFiles()?.isEmpty() != true) return
                parent.delete()
                parent = parent.parentFile
                levels++
            }
        }
    }

    fun deleteAll(context: Context) {
        invalidateCompletion()
        roots(context).forEach { runCatching { it.deleteRecursively() } }
        DownloadPaths.clear(context)
        DownloadAliases.clear(context)
        invalidateCompletion()
    }

    private fun roots(context: Context): List<File> =
        (listOf(downloadsRoot(context)) + StorageLocation.legacyRoots(context))
            .distinctBy { it.absolutePath }

    private fun completeDirs(context: Context): Sequence<File> =
        roots(context).asSequence().flatMap { root ->
            if (!root.isDirectory) emptySequence()
            else root.walkTopDown()
                .maxDepth(3)
                .filter { it.isDirectory && File(it, MARKER).exists() }
        }

    fun count(context: Context): Int =
        runCatching { completeDirs(context).count() }.getOrDefault(0)

    fun sizeOf(context: Context, chapterId: String): Long =
        sizes.getOrPut(chapterId) {
            runCatching {
                dirFor(context, chapterId).walkBottomUp().filter { it.isFile }.sumOf { it.length() }
            }.getOrDefault(0L)
        }

    fun sizeBytes(context: Context): Long =
        roots(context).sumOf { root ->
            runCatching { root.walkBottomUp().filter { it.isFile }.sumOf { it.length() } }
                .getOrDefault(0L)
        }

    private fun hashOf(chapterId: String): String = offlineKey(chapterId)
}


/**
 * Downloaded page directories may contain completion markers, temporary files,
 * and index metadata. Only indexed image files should reach the reader.
 * The downloader writes extensionless zero-padded numeric names; named image
 * extensions are accepted for older imports.
 */
internal fun isStoredChapterPage(file: File): Boolean {
    if (!file.isFile || file.length() <= 0L) return false
    val name = file.name
    if (name.startsWith(".") || name.endsWith(".part", ignoreCase = true)) return false
    val stem = name.substringBeforeLast('.')
    val extension = name.substringAfterLast('.', "")
    val numeric = (if (extension.isEmpty()) name else stem)
    if (numeric.length !in 1..8 || numeric.any { !it.isDigit() }) return false
    return extension.isEmpty() || extension.lowercase() in
        setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "heif", "heic", "bmp")
}

/** Resolve from supplied path/root evidence without loading or repairing metadata. */
internal fun resolveDownloadDirectory(
    activeRoot: File,
    modernRoots: List<File>,
    legacyRoots: List<File>,
    storedId: String,
    chapterId: String,
    assigned: String?,
    checkpoint: (() -> Unit)? = null,
): File {
    val name = offlineKey(storedId)
    fun legacyDir(): File? = legacyRoots.asSequence().map { File(it, name) }.firstOrNull { checkpoint?.invoke(); it.exists() }
    if (assigned != null) {
        val mapped = File(activeRoot, assigned)
        findMappedDownloadDirectory(
            activeRoot, modernRoots, assigned, setOf(storedId, chapterId), checkpoint,
        )?.let { return it }
        legacyDir()?.let { return it }
        val hashed = File(activeRoot, name)
        if (hashed.isDirectory || mapped.exists()) return hashed
        return mapped
    }
    return legacyDir() ?: File(activeRoot, name)
}

/**
 * A relative path alone is insufficient evidence in a second storage root.
 * Accept alternate folders only when their chapter marker matches the stored
 * identity. Unmarked active folders retain legacy compatibility. Never combine
 * pages from different copies; if both exist prefer a complete copy.
 */
internal fun findMappedDownloadDirectory(
    activeRoot: File,
    readRoots: List<File>,
    path: String,
    acceptedIds: Set<String>,
    checkpoint: (() -> Unit)? = null,
): File? {
    if (!isSafeStoredChapterPath(path) || acceptedIds.isEmpty()) return null
    val candidates = (listOf(activeRoot) + readRoots)
        .distinctBy { it.absolutePath }
        .mapNotNull { root ->
            checkpoint?.invoke()
            val directory = File(root, path)
            if (!directory.isDirectory) return@mapNotNull null
            val marker = File(directory, DownloadPaths.ID_MARKER)
            val owns = if (!marker.exists()) {
                root.absolutePath == activeRoot.absolutePath
            } else {
                checkpoint?.invoke()
                marker.isFile && if (checkpoint != null) {
                    marker.readText().trim() in acceptedIds
                } else {
                    runCatching { marker.readText().trim() in acceptedIds }.getOrDefault(false)
                }
            }
            directory.takeIf { owns }
        }
    if (candidates.size <= 1) return candidates.firstOrNull()
    return candidates.firstOrNull { inspectOfflineChapter(it, checkpoint).isComplete }
        ?: candidates.first()
}

/** Read-only verification of downloaded chapter files; never removes user data. */
internal data class OfflineChapterIntegrity(
    val expectedPages: Int?,
    val availablePages: Int,
    val missingIndices: List<Int>,
    val invalidIndices: List<Int>,
    val isComplete: Boolean,
    val isCbz: Boolean = false,
)

internal fun readDownloadCompletionMarker(directory: File): String? =
    File(directory, DOWNLOAD_COMPLETE_MARKER).takeIf { it.isFile }?.readText()?.trim()

internal fun inspectOfflineChapter(dir: File): OfflineChapterIntegrity = inspectOfflineChapter(dir, null)

internal fun inspectOfflineChapter(
    dir: File,
    checkpoint: (() -> Unit)?,
    verifyArchiveContent: Boolean = false,
): OfflineChapterIntegrity {
    checkpoint?.invoke()
    val files = dir.listFiles()
    if (checkpoint != null && files == null && dir.isDirectory) {
        throw java.io.IOException("Cannot list downloaded chapter")
    }
    checkpoint?.invoke()
    val verify: (File) -> Boolean = if (checkpoint == null) {
        ::isUsableReaderPage
    } else {
        { page -> page.isFile && page.length() > 0L && hasUsablePageContent(page) }
    }
    return inspectOfflineChapterEntries(dir, files.orEmpty(), verify, checkpoint, verifyArchiveContent)
}

/** One listing can serve both integrity checking and index size accounting. */
internal fun inspectOfflineChapterEntries(
    dir: File,
    children: Array<out File>,
    verifyPage: (File) -> Boolean,
    checkpoint: (() -> Unit)? = null,
): OfflineChapterIntegrity = inspectOfflineChapterEntries(dir, children, verifyPage, checkpoint, false)

internal fun inspectOfflineChapterEntries(
    dir: File,
    children: Array<out File>,
    verifyPage: (File) -> Boolean,
    checkpoint: (() -> Unit)? = null,
    verifyArchiveContent: Boolean,
): OfflineChapterIntegrity {
    val marker = if (checkpoint != null) readDownloadCompletionMarker(dir)
        else runCatching { readDownloadCompletionMarker(dir) }.getOrNull()
    if (isCbzCompletionMarker(marker)) {
        val expected = cbzPageCount(marker)
        val archive = children.singleOrNull { it.name == DOWNLOAD_CBZ }
        val complete = expected != null && archive != null &&
            inspectDownloadedCbz(archive, expected, verifyArchiveContent, checkpoint ?: {})
        return OfflineChapterIntegrity(expected, if (complete) expected ?: 0 else 0,
            emptyList(), emptyList(), complete, isCbz = true)
    }
    val expected = marker?.toIntOrNull()?.takeIf { it in 1..2000 }
    val files = children.filter { file ->
        checkpoint?.invoke()
        isStoredChapterPage(file) || isIndexedUnreadableChapterPage(file)
    }
    val indexed = files.mapNotNull { file ->
        file.name.substringBefore('.').toIntOrNull()?.let { it to file }
    }.groupBy({ it.first }, { it.second })
    val missing = if (expected == null) emptyList() else
        (0 until expected).filter { indexed[it].isNullOrEmpty() }
    val invalid = indexed.entries.filter { (number, entries) ->
        (expected != null && number !in 0 until expected) ||
            entries.size != 1 || entries.any { checkpoint?.invoke(); !verifyPage(it) }
    }.map { it.key }.sorted()
    return OfflineChapterIntegrity(
        expectedPages = expected,
        availablePages = indexed.values.sumOf { it.size },
        missingIndices = missing,
        invalidIndices = invalid,
        isComplete = expected != null && missing.isEmpty() && invalid.isEmpty() &&
            indexed.size == expected,
    )
}

/**
 * Include numbered but empty or unreadable image files in integrity diagnostics.
 * They must not be displayed, but ignoring them would incorrectly report
 * "missing" instead of "invalid" and could hide duplicate indices.
 */
internal fun isIndexedUnreadableChapterPage(file: File): Boolean {
    if (!file.isFile || file.length() > 0L) return false
    val name = file.name
    val stem = name.substringBeforeLast('.')
    val extension = name.substringAfterLast('.', "")
    val number = if (extension.isEmpty()) name else stem
    if (number.length !in 1..8 || number.any { !it.isDigit() }) return false
    return extension.isEmpty() || extension.lowercase() in
        setOf("jpg", "jpeg", "png", "webp", "gif", "avif", "heif", "heic", "bmp")
}

/**
 * A read-only repair plan for a chapter whose expected page count is known.
 * Existing valid files are never targets. Duplicate and out-of-range pages
 * require manual resolution; automatic repair must not overwrite either copy.
 */
internal data class OfflinePageRepairPlan(
    val downloadIndices: List<Int>,
    val ambiguousIndices: List<Int>,
    val canRepairAutomatically: Boolean,
)

internal fun planOfflinePageRepair(dir: File): OfflinePageRepairPlan {
    val report = inspectOfflineChapter(dir)
    val expected = report.expectedPages?.takeUnless { report.isCbz } ?: return OfflinePageRepairPlan(
        downloadIndices = emptyList(),
        ambiguousIndices = emptyList(),
        canRepairAutomatically = false,
    )
    val storedPages = dir.listFiles().orEmpty()
        .filter { isStoredChapterPage(it) || isIndexedUnreadableChapterPage(it) }
    val entries = storedPages
        .mapNotNull { it.name.substringBefore('.').toIntOrNull() }
        .groupingBy { it }.eachCount()
    // The persistent downloader writes extensionless numeric page names.
    // A legacy .jpg/.png page with the same index would be duplicated by repair.
    val legacyIndices = storedPages.filter { '.' in it.name }
        .mapNotNull { it.name.substringBefore('.').toIntOrNull() }
    val ambiguous = (report.invalidIndices.filter { index ->
        index !in 0 until expected || (entries[index] ?: 0) > 1
    } + legacyIndices).distinct().sorted()
    val repairable = (report.missingIndices +
        report.invalidIndices.filter { it in 0 until expected && it !in ambiguous })
        .distinct().sorted()
    return OfflinePageRepairPlan(
        downloadIndices = repairable,
        ambiguousIndices = ambiguous,
        canRepairAutomatically = ambiguous.isEmpty(),
    )
}

/** A repair may reuse valid cached pages only when the source page list aligns. */
internal fun canSafelyRepairOfflineChapter(dir: File, sourcePageCount: Int): Boolean {
    if (sourcePageCount <= 0) return false
    val report = inspectOfflineChapter(dir)
    return report.expectedPages == sourcePageCount &&
        planOfflinePageRepair(dir).canRepairAutomatically
}

/** Aggregate a bounded set of offline repairs without writing to chapter folders. */
internal data class OfflineRepairBatchSummary(
    val totalChapters: Int,
    val completeChapters: Int,
    val repairableChapters: Int,
    val blockedChapters: Int,
    val pagesToRedownload: Int,
)

internal fun summarizeOfflineRepairs(directories: Collection<File>): OfflineRepairBatchSummary {
    var complete = 0
    var repairable = 0
    var blocked = 0
    var pages = 0
    directories.distinctBy { directory ->
        runCatching { directory.canonicalPath }.getOrDefault(directory.absolutePath)
    }.forEach { directory ->
        val report = inspectOfflineChapter(directory)
        if (report.isComplete) {
            complete++
        } else {
            val plan = planOfflinePageRepair(directory)
            if (plan.canRepairAutomatically && plan.downloadIndices.isNotEmpty()) {
                repairable++
                pages += plan.downloadIndices.size
            } else {
                blocked++
            }
        }
    }
    return OfflineRepairBatchSummary(
        totalChapters = complete + repairable + blocked,
        completeChapters = complete,
        repairableChapters = repairable,
        blockedChapters = blocked,
        pagesToRedownload = pages,
    )
}
