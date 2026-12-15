package com.mangareader.app

import android.content.Context
import android.util.Log
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * Keeps `cacheDir/pages` — the pages of chapters read online — bounded.
 *
 * Every chapter streamed by the reader leaves its images in its own folder
 * there, and before this nothing ever removed them except the manual
 * "clear page cache" setting. Android only trims an app's cache when the
 * device runs short of storage, and when it does it removes the oldest files
 * across the *whole* cache directory: an oversized page cache therefore also
 * costs the cover image cache and the HTTP cache, which are much cheaper to
 * keep and much more visible when lost.
 *
 * The prune runs once per process, on a background thread at startup. It
 * removes whole chapter folders, never single pages, so a chapter is either
 * still fully cached or simply streamed again on its next open.
 *
 * See docs/adr/0014-bounded-reader-page-cache-and-chapter-preload.md.
 */
internal object ReaderPageCache {

    private const val TAG = "ReaderPageCache"

    /** Folders not used for this long are removed regardless of the total size. */
    const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

    /** Above this total, the least recently used folders are removed first. */
    const val MAX_BYTES = 512L * 1024 * 1024

    /** Never removed, however large the cache: protects a chapter read moments ago. */
    const val RECENT_GUARD_MS = 60L * 60 * 1000

    /**
     * Folders the reader or the preloader opened in this process. Kept for the
     * life of the process: a reader can display a finished chapter for hours
     * after its loader returned, so "the loader finished" is not "unused".
     */
    private val inUse = ConcurrentHashMap.newKeySet<String>()
    private val lock = Any()

    fun root(context: Context): File = File(context.applicationContext.cacheDir, "pages")

    /**
     * Record that [dir] is being read now: protects it from a prune in this
     * process and moves it to the recent end of the LRU order for later ones.
     * A file's mtime does not change when it is only read, so the folder's own
     * mtime is the "last used" stamp.
     */
    fun markUsed(dir: File) {
        synchronized(lock) {
            inUse.add(dir.name)
            dir.mkdirs()
            dir.setLastModified(System.currentTimeMillis())
        }
    }

    /** Prune [root]. Returns the number of chapter folders removed. */
    fun prune(context: Context, nowMs: Long = System.currentTimeMillis()): Int {
        val root = root(context)
        val folders = root.listFiles()?.filter { it.isDirectory } ?: return 0
        val entries = folders.map { folder ->
            ReaderPageCacheEntry(
                name = folder.name,
                bytes = folder.listFiles()?.sumOf { if (it.isFile) it.length() else 0L } ?: 0L,
                lastUsedMs = lastUsed(folder),
            )
        }
        val doomed = planReaderPageCachePrune(
            entries,
            nowMs = nowMs,
            maxBytes = MAX_BYTES,
            maxAgeMs = MAX_AGE_MS,
            recentGuardMs = RECENT_GUARD_MS,
            protected = inUse.toSet(),
        )
        var removed = 0
        for (name in doomed) {
            // Re-check under the lock: the reader may have opened this folder
            // between planning and now.
            synchronized(lock) {
                if (name in inUse) return@synchronized
                if (File(root, name).deleteRecursively()) {
                    removed++
                } else {
                    Log.w(TAG, "Could not fully remove cached chapter folder $name")
                }
            }
        }
        return removed
    }

    private fun lastUsed(folder: File): Long =
        maxOf(folder.lastModified(), folder.listFiles()?.maxOfOrNull { it.lastModified() } ?: 0L)
}

internal data class ReaderPageCacheEntry(
    val name: String,
    val bytes: Long,
    val lastUsedMs: Long,
)

/**
 * Which chapter folders to remove. Pure, so the policy is testable on the JVM.
 *
 * 1. Folders in [protected] or used within [recentGuardMs] are always kept.
 * 2. The rest are removed when older than [maxAgeMs].
 * 3. If the folders left still exceed [maxBytes], the least recently used
 *    unprotected folders go next until the total fits (or nothing removable
 *    is left — the guard wins over the budget).
 */
internal fun planReaderPageCachePrune(
    entries: List<ReaderPageCacheEntry>,
    nowMs: Long,
    maxBytes: Long,
    maxAgeMs: Long,
    recentGuardMs: Long,
    protected: Set<String>,
): Set<String> {
    fun isGuarded(entry: ReaderPageCacheEntry) =
        entry.name in protected || nowMs - entry.lastUsedMs < recentGuardMs

    val doomed = linkedSetOf<String>()
    entries.filter { !isGuarded(it) && nowMs - it.lastUsedMs > maxAgeMs }
        .forEach { doomed += it.name }

    var total = entries.filter { it.name !in doomed }.sumOf { it.bytes }
    if (total > maxBytes) {
        entries.filter { it.name !in doomed && !isGuarded(it) }
            .sortedBy { it.lastUsedMs }
            .forEach { entry ->
                if (total <= maxBytes) return@forEach
                doomed += entry.name
                total -= entry.bytes
            }
    }
    return doomed
}
