package com.mangareader.app

import android.content.Context
import java.io.File

/**
 * A short-lived index scan, never a persistent proof of offline integrity.
 * Reuse directory inspection and size work inside one refresh, including its
 * quick-index and recovery stages. Re-resolve paths after metadata repair.
 * Readers, download workers and explicit repairs still check files directly.
 */
internal class DownloadIndexScan(
    private val directoryFor: (String) -> File,
    private val verifyDirectory: (File) -> Boolean = { inspectOfflineChapter(it).isComplete },
    private val measureDirectory: (File) -> Long = { directory ->
        runCatching {
            directory.walkBottomUp().filter { it.isFile }.sumOf { it.length() }
        }.getOrDefault(0L)
    },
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
    private val verified = mutableMapOf<Evidence, Boolean>()
    private val sizes = mutableMapOf<Evidence, Long>()

    constructor(context: Context) : this({ Downloads.dirFor(context, it) })

    private fun directory(id: String): File = paths.getOrPut(id) { directoryFor(id) }

    private fun evidence(dir: File): Evidence {
        val marker = File(dir, ".complete")
        val identity = File(dir, ".chapterid")
        return Evidence(
            dir.absolutePath, dir.lastModified(), marker.lastModified(), marker.length(),
            identity.lastModified(), identity.length(),
        )
    }

    fun isComplete(id: String): Boolean {
        val dir = directory(id)
        val key = evidence(dir)
        return verified.getOrPut(key) { verifyDirectory(dir) }
    }

    fun sizeOf(id: String): Long {
        val dir = directory(id)
        return sizes.getOrPut(evidence(dir)) { measureDirectory(dir) }
    }

    fun pathsChanged() {
        paths.clear()
        // Both caches are keyed by the current directory and marker metadata.
        // If reconciliation changes a marker, its evidence key changes too.
    }

    fun restart() {
        paths.clear()
        verified.clear()
        sizes.clear()
    }
}
