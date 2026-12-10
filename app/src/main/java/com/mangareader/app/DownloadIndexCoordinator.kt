package com.mangareader.app

import android.content.Context
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.coroutines.coroutineContext

/** A snapshot can be useful to display even when it cannot authorize actions. */
internal data class DownloadsLoadState(
    val items: List<DownloadedSeries>? = null,
    val complete: Boolean = false,
    val error: String? = null,
    val storageUnavailable: Boolean = false,
    val unverifiedRecords: Int = 0,
    val previousSnapshot: Boolean = false,
    val revision: Long = -1,
)

/**
 * Single-flight background index requests. Identical active requests share
 * their flow, including when the tab is recreated. Changed revisions cancel
 * obsolete requests. A mutex prevents their blocking filesystem work from
 * overlapping with a replacement scan.
 */
internal class DownloadRefreshCoordinator<K, V>(
    private val scope: CoroutineScope,
) {
    private data class Session<K, V>(val key: K, val state: StateFlow<V>, val job: Job)
    private var active: Session<K, V>? = null
    private val scanGate = Mutex()

    @Synchronized
    fun request(
        key: K,
        initial: V,
        operation: suspend (emit: (V) -> Unit) -> Unit,
    ): StateFlow<V> {
        active?.takeIf { it.key == key && it.job.isActive }?.let { return it.state }
        active?.job?.cancel()
        val state = MutableStateFlow(initial)
        val readOnly = state.asStateFlow()
        val job = scope.launch(start = CoroutineStart.LAZY) {
            scanGate.withLock {
                coroutineContext.ensureActive()
                operation { value ->
                    coroutineContext.ensureActive()
                    state.value = value
                }
            }
        }
        active = Session(key, readOnly, job)
        job.start()
        return readOnly
    }
}

internal object DownloadIndexCoordinator {
    private data class Request(val storage: DownloadStorageKey, val revision: Long)

    private val worker = DownloadRefreshCoordinator<Request, DownloadsLoadState>(
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
    )

    fun request(context: Context): StateFlow<DownloadsLoadState> {
        val app = context.applicationContext
        val key = Request(DownloadStorageKey.current(app), DownloadIndex.revision())
        val memory = DownloadDisplayCache.peek(key.storage)
        return worker.request(
            key,
            DownloadsLoadState(
                items = memory?.items, previousSnapshot = memory != null, revision = key.revision,
            ),
        ) { emit ->
            val previous = DownloadDisplayCache.read(app, key.storage)?.items
            var indexed: List<DownloadedSeries>? = null
            var unavailable = false
            var unverified = 0
            val jobContext = coroutineContext
            fun current() {
                jobContext.ensureActive()
                DownloadIndex.checkCurrent(app, key.revision, key.storage)
            }
            try {
                current()
                emit(DownloadsLoadState(
                    items = previous, previousSnapshot = previous != null, revision = key.revision,
                ))
                StorageLocation.invalidate()
                Downloads.invalidateCompletion(invalidateIndex = false)
                val scan = DownloadIndexScan(app) { jobContext.ensureActive() }
                // A cached list already supplies the initial presentation.
                // Go straight to reconciliation in that case instead of
                // resolving the entire index twice. A cold start still gets
                // a separately verified quick list before legacy recovery.
                if (previous.isNullOrEmpty()) {
                    indexed = DownloadIndex.listIndexed(app, scan)
                    current()
                    unavailable = StorageLocation.chosen(app) != null && !StorageLocation.active(app)
                    unverified = unverifiedDownloadRecordCount(DownloadIndexStorage.readForRecovery(app), indexed)
                    emit(DownloadsLoadState(
                        items = indexed,
                        storageUnavailable = unavailable,
                        unverifiedRecords = unverified, revision = key.revision,
                    ))
                }

                coroutineContext.ensureActive()
                val recovered = DownloadIndex.list(app, scan, key.revision, key.storage)
                current()
                unavailable = StorageLocation.chosen(app) != null && !StorageLocation.active(app)
                unverified = unverifiedDownloadRecordCount(DownloadIndexStorage.readForRecovery(app), recovered)
                current()
                if (!unavailable && (recovered.isNotEmpty() || unverified == 0)) {
                    DownloadDisplayCache.write(
                        app,
                        DownloadDisplaySnapshot(key.storage, System.currentTimeMillis(), recovered),
                        key.revision,
                    )
                }
                current()
                emit(DownloadsLoadState(
                    items = recovered, complete = true, storageUnavailable = unavailable,
                    unverifiedRecords = unverified, revision = key.revision,
                ))
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: DownloadIndexChangedException) {
                emit(DownloadsLoadState(
                    items = previous, previousSnapshot = true, complete = true,
                    error = "Downloads changed. Checking again or tap Retry.",
                    revision = key.revision,
                ))
            } catch (_: Exception) {
                // Previously verified rows are display-only when no current
                // indexed result was obtained. Never replace the saved cache
                // with an empty or failed scan.
                val changed = runCatching { current() }.isFailure
                val verified = indexed?.takeUnless { changed }
                emit(DownloadsLoadState(
                    items = verified ?: previous, previousSnapshot = verified == null,
                    complete = true, storageUnavailable = unavailable,
                    unverifiedRecords = unverified,
                    error = if (verified == null) "Could not verify downloads. Check storage and retry."
                        else "Older folders could not be checked. Verified chapters remain available.",
                    revision = key.revision,
                ))
            }
        }
    }
}
