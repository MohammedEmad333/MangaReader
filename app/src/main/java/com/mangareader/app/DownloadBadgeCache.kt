package com.mangareader.app

import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

internal data class BadgeKey(val revision: Long, val storage: DownloadStorageKey)

/** Serialize ID scans, but never hold the publication lock during a filesystem walk. */
internal class DownloadBadgeCache {
    private val scans = Mutex()
    private var snapshot: Pair<BadgeKey, Set<String>>? = null

    @Synchronized
    fun invalidate(change: () -> Unit) {
        snapshot = null
        change()
    }

    @Synchronized
    fun publishFull(key: BadgeKey, ids: Set<String>, publishIndex: () -> Unit) {
        publishIndex()
        snapshot = key to ids
    }

    suspend fun verified(
        key: BadgeKey,
        current: () -> BadgeKey,
        scan: (checkpoint: () -> Unit) -> Set<String>,
    ): Set<String> = scans.withLock {
        val context = currentCoroutineContext()
        fun checkKey() {
            context.ensureActive()
            if (current() != key) throw DownloadIndexChangedException()
        }
        synchronized(this) {
            checkKey()
            snapshot?.takeIf { it.first == key }?.let { return@withLock it.second }
        }
        val ids = scan { context.ensureActive() }
        synchronized(this) {
            checkKey()
            // Reconciliation may have recovered extra series while this scan ran.
            snapshot?.takeIf { it.first == key }?.second ?: ids.also { snapshot = key to it }
        }
    }
}
