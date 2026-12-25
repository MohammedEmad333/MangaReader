package com.mangareader.app

import android.content.Context
import java.io.File
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking

/** Integrity and bytes measured against the same chapter listing. */
internal data class IndexedChapterInspection(
    val complete: Boolean,
    val bytes: Long,
    val pageCount: Int? = null,
)

internal fun inspectIndexedChapterDirectory(
    directory: File,
    verifyPage: (File) -> Boolean = ::isUsableReaderPage,
): IndexedChapterInspection {
    val files = directory.listFiles() ?: return IndexedChapterInspection(false, 0L)
    val integrity = inspectOfflineChapterEntries(directory, files, verifyPage)
    val bytes = if (integrity.isComplete) files.sumOf { child ->
        when {
            child.isFile -> child.length()
            child.isDirectory -> runCatching {
                child.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
            }.getOrDefault(0L)
            else -> 0L
        }
    } else 0L
    return IndexedChapterInspection(integrity.isComplete, bytes, integrity.expectedPages.takeIf { integrity.isComplete })
}

/** Stage-local progress; unknown totals are not percentages. */
internal data class DownloadScanProgress(
    val stage: String,
    val checked: Int = 0,
    val total: Int? = null,
) {
    val label: String get() = if (total == null) stage else "$stage: $checked / $total"
}

/** Shared storage answers several small reads at once; more gains little. */
private const val SCAN_WORKERS = 4
private const val SCAN_BATCH = 16

private val scanDispatcher: CoroutineDispatcher by lazy { Dispatchers.IO.limitedParallelism(SCAN_WORKERS) }

/** Runs [work] on a few threads and returns the results in order. For blocking callers off the main thread. */
internal fun <T, R> readInParallel(items: List<T>, work: (T) -> R): List<R> =
    if (items.size < 2) items.map(work)
    else runBlocking { items.map { async(scanDispatcher) { work(it) } }.awaitAll() }

/**
 * A short-lived index scan, never a persistent proof of offline integrity.
 * Share a listing, integrity result and byte total across both index stages.
 * Re-resolve paths after metadata repair. A new refresh starts with no
 * integrity evidence, and reader/worker/manual repair checks remain independent.
 *
 * One caller drives a scan. Chapters announced through [expect] are inspected a
 * few at a time ahead of that caller; the maps are only touched by the caller.
 */
internal class DownloadIndexScan(
    private val directoryFor: (String) -> File,
    private val inspectDirectory: (File) -> IndexedChapterInspection = { inspectIndexedChapterDirectory(it) },
    private val checkpoint: () -> Unit = {},
    private val reportProgress: (DownloadScanProgress) -> Unit = {},
) {
    private data class Evidence(
        val directory: String,
        val modified: Long,
        val markerModified: Long,
        val markerBytes: Long,
        val identityModified: Long,
        val identityBytes: Long,
        val archiveModified: Long,
        val archiveBytes: Long,
    )

    private val paths = mutableMapOf<String, File>()
    private val inspections = mutableMapOf<Evidence, IndexedChapterInspection>()
    private val measured = mutableMapOf<String, IndexedChapterInspection>()

    constructor(
        context: Context,
        checkpoint: () -> Unit = {},
        reportProgress: (DownloadScanProgress) -> Unit = {},
    ) : this({ Downloads.dirFor(context, it) }, checkpoint = checkpoint, reportProgress = reportProgress)

    private val upcoming = LinkedHashSet<String>()

    /** Chapters about to be checked, in order. A hint: any chapter can still be asked for. */
    fun expect(ids: Collection<String>) {
        upcoming.clear()
        upcoming.addAll(ids)
    }

    private var progress: DownloadScanProgress? = null
    private val checkedIds = mutableSetOf<String>()

    fun phase(stage: String, total: Int? = null) {
        checkpoint()
        checkedIds.clear()
        upcoming.clear()
        progress = DownloadScanProgress(stage, total = total)
        reportProgress(progress!!)
    }

    fun report(stage: String, checked: Int, total: Int) {
        checkpoint()
        reportProgress(DownloadScanProgress(stage, checked.coerceIn(0, total), total))
    }

    private fun directory(id: String): File = paths.getOrPut(id) { directoryFor(id) }

    private fun evidence(dir: File): Evidence {
        val marker = File(dir, DOWNLOAD_COMPLETE_MARKER)
        val identity = File(dir, ".chapterid")
        val archive = File(dir, DOWNLOAD_CBZ)
        val archiveBytes = archive.length()
        return Evidence(
            dir.absolutePath, dir.lastModified(), marker.lastModified(), marker.length(),
            identity.lastModified(), identity.length(),
            if (archiveBytes > 0L) archive.lastModified() else 0L, archiveBytes,
        )
    }

    private fun inspect(id: String): IndexedChapterInspection {
        checkpoint()
        val key = evidence(directory(id))
        inspections[key]?.let {
            upcoming.remove(id)
            return it
        }
        if (upcoming.remove(id)) return inspectAhead(id, key)
        return inspectDirectory(directory(id)).also { inspections[key] = it }
    }

    private fun inspectAhead(id: String, key: Evidence): IndexedChapterInspection {
        val batch = listOf(id) + upcoming.take(SCAN_BATCH - 1)
        upcoming.removeAll(batch.toSet())
        val known = batch.associateWith { paths[it] }
        val done = inspections.keys.toSet()
        val results = readInParallel(batch) { next ->
            checkpoint()
            val dir = known[next] ?: directoryFor(next)
            // Evidence is taken before the pages are read, so a chapter that
            // changes meanwhile no longer matches and is inspected again.
            val seen = if (next == id) key else evidence(dir)
            Triple(dir, seen, if (seen in done) null else inspectDirectory(dir))
        }
        batch.forEachIndexed { index, next ->
            val (dir, seen, result) = results[index]
            paths[next] = dir
            if (result != null) inspections[seen] = result
        }
        return inspections.getValue(key)
    }

    fun isComplete(id: String): Boolean {
        val result = inspect(id).complete
        val current = progress
        val total = current?.total
        if (current != null && total != null && checkedIds.add(id)) {
            val count = checkedIds.size.coerceAtMost(total)
            if (count == 1 || count % 10 == 0 || count == total) {
                reportProgress(current.copy(checked = count))
            }
        }
        return result
    }

    fun detailsOf(id: String): IndexedChapterInspection = inspect(id).also { measured[id] = it }

    fun sizeOf(id: String): Long = detailsOf(id).bytes

    fun measuredBytes(id: String): Long? = measured[id]?.bytes

    fun pathsChanged() {
        paths.clear()
        // Changed chapter location or marker metadata gets a new evidence key.
    }

    fun restart() {
        upcoming.clear()
        paths.clear()
        inspections.clear()
        measured.clear()
    }
}
