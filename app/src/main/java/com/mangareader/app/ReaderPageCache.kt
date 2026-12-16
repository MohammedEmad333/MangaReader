package com.mangareader.app

import android.content.Context
import android.util.Log
import java.io.Closeable
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Keeps `cacheDir/pages` — the pages of chapters read online — bounded.
 *
 * Every chapter streamed by the reader leaves its images in its own folder
 * there. Android only trims an app's cache when the device runs short of
 * storage, and then it removes the oldest files across the *whole* cache
 * directory, so an oversized page cache also costs the cover and HTTP caches.
 *
 * Lifecycle, in three parts:
 *
 * - **Leases.** Whoever reads or writes a chapter folder holds a
 *   [ReaderPageCacheLease] for it: the reader session for the chapter on
 *   screen (and the one it preloaded), the page loader while it streams, the
 *   preloader while it fetches. Leases are reference-counted, so several
 *   holders of one folder are fine; closing one is idempotent. A leased folder
 *   is never removed. When its last lease closes the folder becomes evictable
 *   and is stamped as just used, so it goes to the recent end of the LRU order.
 * - **Pruning.** Runs on one background thread at startup and whenever a lease
 *   is released or a load finishes, coalesced: a burst of requests is one scan,
 *   and scans are at least [MIN_PRUNE_INTERVAL_MS] apart. Removes whole chapter
 *   folders, never single pages. The policy is [planReaderPageCachePrune].
 * - **Deletion.** A folder chosen for removal is re-checked against the lease
 *   table and renamed to a tombstone in one critical section, then deleted
 *   outside it. A lease taken a moment later finds no folder and the loader
 *   recreates it; a lease taken a moment earlier keeps the folder. Tombstones
 *   left by a killed process are removed by the next prune.
 *
 * See docs/adr/0015-bounded-reader-page-cache-and-chapter-preload.md.
 */
internal object ReaderPageCache {

    private const val TAG = "ReaderPageCache"

    /** Folders not used for this long are removed regardless of the total size. */
    const val MAX_AGE_MS = 7L * 24 * 60 * 60 * 1000

    /** Above this total, the least recently used unleased folders are removed first. */
    const val MAX_BYTES = 512L * 1024 * 1024

    /** Scans are at least this far apart; requests in between are coalesced into one. */
    const val MIN_PRUNE_INTERVAL_MS = 30_000L

    /**
     * The first scan waits this long after startup. Even on a background
     * thread a scan competes for storage with the app's own cold start
     * (measured: a wider startup tail on the emulator when it ran at once);
     * nothing needs it sooner, because leases protect whatever opens first.
     */
    const val FIRST_PRUNE_DELAY_MS = 10_000L

    /** Process-wide: survives screens, so the lease table is the single source of truth. */
    val leases = ReaderPageCacheLeases()

    @Volatile
    private var store: ReaderPageCacheStore? = null

    @Volatile
    private var runner: CoalescingPruneRunner? = null

    private val executor by lazy {
        ScheduledThreadPoolExecutor(1) { task ->
            Thread(task, "reader-page-cache-prune").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
        }
    }

    fun root(context: Context): File = File(context.applicationContext.cacheDir, "pages")

    /** The cache folder name of a chapter; pure, so it is safe on the main thread. */
    fun keyFor(chapterId: String): String = offlineKey(chapterId)

    /**
     * Wire the cache to this process's storage and schedule the first prune.
     * Idempotent. Does no file I/O on the calling thread.
     */
    fun init(context: Context) {
        if (runner != null) return
        synchronized(this) {
            if (runner != null) return
            val created = newStore(context)
            store = created
            leases.onFreed = { requestPrune() }
            runner = CoalescingPruneRunner(
                minIntervalMs = MIN_PRUNE_INTERVAL_MS,
                firstRunDelayMs = FIRST_PRUNE_DELAY_MS,
                schedule = { delayMs, task -> executor.schedule(task, delayMs, TimeUnit.MILLISECONDS) },
                task = {
                    try {
                        val result = created.pruneNow()
                        if (result.removed > 0 || result.failed > 0) Log.i(TAG, result.toString())
                    } catch (error: Exception) {
                        Log.w(TAG, "Reader page cache prune failed", error)
                    }
                },
            )
        }
        requestPrune()
    }

    /** Protect a chapter's folder until the returned lease is closed. In memory only. */
    fun acquire(key: String): ReaderPageCacheLease = leases.acquire(key)

    /** Ask for a background prune. Cheap, coalesced and safe from any thread. */
    fun requestPrune() {
        runner?.request()
    }

    /** Move [dir] to the recent end of the LRU order. File I/O: call off the main thread. */
    fun touch(dir: File) {
        runCatching { dir.setLastModified(System.currentTimeMillis()) }
    }

    /** One prune now, on the calling thread. Blocking file I/O; for tests and tooling. */
    fun pruneNow(context: Context): ReaderPageCachePruneResult =
        (store ?: newStore(context)).pruneNow()

    /**
     * The manual "clear page cache" action: remove every folder nobody holds a
     * lease on. The chapter open in the reader, a running preload and a
     * running load keep theirs. Blocking file I/O; call off the main thread.
     */
    fun clear(context: Context): ReaderPageCachePruneResult =
        (store ?: newStore(context)).clearUnleased()

    private fun newStore(context: Context) = ReaderPageCacheStore(
        root = root(context),
        leases = leases,
        maxBytes = MAX_BYTES,
        maxAgeMs = MAX_AGE_MS,
        log = { message, error -> Log.w(TAG, message, error) },
    )
}

/**
 * Reference-counted protection of cache folders, keyed by folder name.
 *
 * Every count change and every "is this folder free to delete" decision
 * happens under one lock, which is what makes acquisition and eviction
 * mutually exclusive: see [ifUnleased].
 */
internal class ReaderPageCacheLeases {
    private val lock = Any()
    private val counts = HashMap<String, Int>()

    /** Folders whose last lease closed since the store last stamped them. */
    private val freed = ConcurrentHashMap.newKeySet<String>()

    /** Called after a folder's last lease closes; wired to a prune request. */
    @Volatile
    var onFreed: (() -> Unit)? = null

    fun acquire(key: String): ReaderPageCacheLease {
        synchronized(lock) { counts[key] = (counts[key] ?: 0) + 1 }
        return ReaderPageCacheLease(key, this)
    }

    fun isLeased(key: String): Boolean = synchronized(lock) { (counts[key] ?: 0) > 0 }

    fun leasedKeys(): Set<String> = synchronized(lock) { counts.keys.toSet() }

    fun count(key: String): Int = synchronized(lock) { counts[key] ?: 0 }

    /** Run [action] only if [key] is unleased, atomically with respect to [acquire]. */
    fun <T : Any> ifUnleased(key: String, action: () -> T?): T? =
        synchronized(lock) { if ((counts[key] ?: 0) > 0) null else action() }

    /** Folders freed since the last call; each is reported once. */
    fun drainFreed(): Set<String> {
        val drained = freed.toSet()
        freed.removeAll(drained)
        return drained
    }

    internal fun release(key: String) {
        val nowFree = synchronized(lock) {
            val current = counts[key] ?: return
            if (current <= 1) {
                counts.remove(key)
                true
            } else {
                counts[key] = current - 1
                false
            }
        }
        if (nowFree) {
            freed += key
            onFreed?.invoke()
        }
    }
}

/** One holder's protection of one cache folder. Closing it more than once is harmless. */
internal class ReaderPageCacheLease internal constructor(
    val key: String,
    private val owner: ReaderPageCacheLeases,
) : Closeable {
    private val released = AtomicBoolean(false)

    val isReleased: Boolean get() = released.get()

    override fun close() {
        if (released.compareAndSet(false, true)) owner.release(key)
    }
}

/**
 * Serializes and coalesces prune requests. Any number of [request] calls while
 * one run is already scheduled are that run; a run starts no sooner than
 * [minIntervalMs] after the previous one began, and the very first no sooner
 * than [firstRunDelayMs] after the first request. [schedule] must run tasks
 * one at a time (a single-thread executor), which also serializes the scans.
 */
internal class CoalescingPruneRunner(
    private val minIntervalMs: Long,
    private val schedule: (delayMs: Long, task: Runnable) -> Unit,
    private val task: () -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
    private val firstRunDelayMs: Long = 0L,
) {
    private val scheduled = AtomicBoolean(false)

    @Volatile
    private var lastStartedAt: Long? = null

    fun request() {
        if (!scheduled.compareAndSet(false, true)) return
        val delay = lastStartedAt?.let { (it + minIntervalMs - clock()).coerceAtLeast(0L) } ?: firstRunDelayMs
        try {
            schedule(delay, Runnable {
                // Cleared first: a request arriving during this run schedules the next.
                scheduled.set(false)
                lastStartedAt = clock()
                task()
            })
        } catch (error: RuntimeException) {
            // A rejected schedule must not wedge every later request.
            scheduled.set(false)
            throw error
        }
    }
}

internal data class ReaderPageCachePruneResult(
    val scanned: Int,
    val bytesBefore: Long,
    val bytesAfter: Long,
    val removed: Int,
    val failed: Int,
    val keptLeased: Int,
    val durationMs: Long,
)

/** The filesystem half of the cache; plain JVM, so it runs in unit tests. */
internal class ReaderPageCacheStore(
    private val root: File,
    private val leases: ReaderPageCacheLeases,
    private val maxBytes: Long,
    private val maxAgeMs: Long,
    private val log: (String, Throwable?) -> Unit,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    /** Enforce [planReaderPageCachePrune] once. Blocking; never call on the main thread. */
    fun pruneNow(): ReaderPageCachePruneResult = sweep { entries, now ->
        planReaderPageCachePrune(
            entries,
            nowMs = now,
            maxBytes = maxBytes,
            maxAgeMs = maxAgeMs,
            protected = leases.leasedKeys(),
        )
    }

    /** Remove every unleased folder. Blocking; never call on the main thread. */
    fun clearUnleased(): ReaderPageCachePruneResult = sweep { entries, _ ->
        entries.map { it.name }.filterNot(leases::isLeased).toSet()
    }

    private fun sweep(
        choose: (List<ReaderPageCacheEntry>, Long) -> Set<String>,
    ): ReaderPageCachePruneResult {
        val started = clock()
        stampFreedFolders(started)
        removeTombstones()
        val folders = root.listFiles()
            ?.filter { it.isDirectory && !it.name.startsWith(TOMBSTONE_PREFIX) }
            .orEmpty()
        val entries = folders.map { folder ->
            val (bytes, lastUsed) = measure(folder)
            ReaderPageCacheEntry(folder.name, bytes, lastUsed)
        }
        val doomed = choose(entries, started)
        var removed = 0
        var failed = 0
        var removedBytes = 0L
        val byName = entries.associateBy { it.name }
        for (name in doomed) {
            when (removeIfUnleased(name)) {
                Removal.REMOVED -> {
                    removed++
                    removedBytes += byName[name]?.bytes ?: 0L
                }
                Removal.FAILED -> failed++
                Removal.LEASED, Removal.GONE -> Unit
            }
        }
        val before = entries.sumOf { it.bytes }
        return ReaderPageCachePruneResult(
            scanned = entries.size,
            bytesBefore = before,
            bytesAfter = before - removedBytes,
            removed = removed,
            failed = failed,
            keptLeased = entries.count { leases.isLeased(it.name) },
            durationMs = clock() - started,
        )
    }

    private enum class Removal { REMOVED, LEASED, GONE, FAILED }

    /**
     * The re-check and the rename are one critical section with lease
     * acquisition; the slow recursive delete is not, so taking a lease on the
     * main thread never waits for a folder's files to be removed.
     */
    private fun removeIfUnleased(name: String): Removal {
        val folder = File(root, name)
        val tombstone = File(root, "$TOMBSTONE_PREFIX$name-${System.nanoTime()}")
        var gone = false
        val moved = leases.ifUnleased(name) {
            if (!folder.exists()) {
                gone = true
                false
            } else {
                folder.renameTo(tombstone)
            }
        }
        when {
            moved == null -> return Removal.LEASED
            gone -> return Removal.GONE
            !moved -> {
                log("Could not move cached chapter folder $name aside for removal", null)
                return Removal.FAILED
            }
        }
        if (!tombstone.deleteRecursively()) {
            // Left for the next prune, which removes tombstones first.
            log("Could not fully remove cached chapter folder $name", null)
            return Removal.FAILED
        }
        return Removal.REMOVED
    }

    private fun removeTombstones() {
        root.listFiles()
            ?.filter { it.name.startsWith(TOMBSTONE_PREFIX) }
            ?.forEach { runCatching { it.deleteRecursively() } }
    }

    /**
     * A file's mtime does not change when it is only read, so a folder's own
     * mtime is its "last used" stamp. Released folders are stamped here, on
     * the prune thread, rather than by whoever released them (often the UI).
     */
    private fun stampFreedFolders(now: Long) {
        for (name in leases.drainFreed()) {
            val folder = File(root, name)
            if (folder.isDirectory) runCatching { folder.setLastModified(now) }
        }
    }

    /**
     * Total bytes of every file below [folder], nested folders included, and
     * the newest mtime among the folder and its files. Tolerates files and
     * whole folders vanishing mid-walk (a concurrent clear, Android's own
     * cache trimming): they simply stop counting.
     */
    private fun measure(folder: File): Pair<Long, Long> {
        var bytes = 0L
        var lastUsed = runCatching { folder.lastModified() }.getOrDefault(0L)
        runCatching {
            folder.walkTopDown().onFail { _, _ -> }.forEach { file ->
                if (file.isFile) {
                    bytes += runCatching { file.length() }.getOrDefault(0L)
                    lastUsed = maxOf(lastUsed, runCatching { file.lastModified() }.getOrDefault(0L))
                }
            }
        }
        return bytes to lastUsed
    }

    companion object {
        const val TOMBSTONE_PREFIX = ".trash-"
    }
}

internal data class ReaderPageCacheEntry(
    val name: String,
    val bytes: Long,
    val lastUsedMs: Long,
)

/**
 * Which chapter folders to remove. Pure and deterministic, so the policy is
 * testable on the JVM.
 *
 * 1. Folders in [protected] (leased: open in the reader, being loaded or
 *    preloaded) are always kept, and still count towards the total.
 * 2. The rest are removed when unused for longer than [maxAgeMs].
 * 3. If what is left still exceeds [maxBytes], the least recently used
 *    unprotected folders go next (ties broken by name) until the total fits
 *    or nothing unprotected is left. There is no "recently used" exemption:
 *    recency only decides the order, so it can never defeat the budget.
 *
 * A stamp in the future (clock change) counts as "used now".
 */
internal fun planReaderPageCachePrune(
    entries: List<ReaderPageCacheEntry>,
    nowMs: Long,
    maxBytes: Long,
    maxAgeMs: Long,
    protected: Set<String>,
): Set<String> {
    fun lastUsed(entry: ReaderPageCacheEntry) = minOf(entry.lastUsedMs, nowMs)
    val lruOrder = compareBy<ReaderPageCacheEntry>({ lastUsed(it) }, { it.name })

    val doomed = linkedSetOf<String>()
    entries.filter { it.name !in protected && nowMs - lastUsed(it) > maxAgeMs }
        .sortedWith(lruOrder)
        .forEach { doomed += it.name }

    var total = entries.filter { it.name !in doomed }.sumOf { it.bytes.coerceAtLeast(0L) }
    if (total > maxBytes) {
        for (entry in entries.filter { it.name !in doomed && it.name !in protected }.sortedWith(lruOrder)) {
            if (total <= maxBytes) break
            doomed += entry.name
            total -= entry.bytes.coerceAtLeast(0L)
        }
    }
    return doomed
}
