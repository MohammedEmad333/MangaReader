package com.mangareader.app

import android.content.Context
import java.io.File

/** Integrity and bytes measured against the same chapter listing. */
internal data class IndexedChapterInspection(val complete: Boolean, val bytes: Long)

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
    return IndexedChapterInspection(integrity.isComplete, bytes)
}

/**
 * A short-lived index scan, never a persistent proof of offline integrity.
 * Share a listing, integrity result and byte total across both index stages.
 * Re-resolve paths after metadata repair. A new refresh starts with no
 * integrity evidence, and reader/worker/manual repair checks remain independent.
 */
internal class DownloadIndexScan(
    private val directoryFor: (String) -> File,
    private val inspectDirectory: (File) -> IndexedChapterInspection = { inspectIndexedChapterDirectory(it) },
    private val checkpoint: () -> Unit = {},
) {
    private data class Evidence(
        val directory: String,
        val modified: Long,
        val markerModified: Long,
        val markerBytes: Long,
        val identityModified: Long,
        val identityBytes: Long,
    )

    private val paths = mutableMapOf<String, File>()
    private val inspections = mutableMapOf<Evidence, IndexedChapterInspection>()

    constructor(context: Context, checkpoint: () -> Unit = {}) :
        this({ Downloads.dirFor(context, it) }, checkpoint = checkpoint)

    private fun directory(id: String): File = paths.getOrPut(id) { directoryFor(id) }

    private fun evidence(dir: File): Evidence {
        val marker = File(dir, ".complete")
        val identity = File(dir, ".chapterid")
        return Evidence(
            dir.absolutePath, dir.lastModified(), marker.lastModified(), marker.length(),
            identity.lastModified(), identity.length(),
        )
    }

    private fun inspect(id: String): IndexedChapterInspection {
        checkpoint()
        val dir = directory(id)
        val key = evidence(dir)
        return inspections.getOrPut(key) { inspectDirectory(dir) }
    }

    fun isComplete(id: String): Boolean = inspect(id).complete

    fun sizeOf(id: String): Long = inspect(id).bytes

    fun pathsChanged() {
        paths.clear()
        // Changed chapter location or marker metadata gets a new evidence key.
    }

    fun restart() {
        paths.clear()
        inspections.clear()
    }
}
