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
    val progress: DownloadScanProgress? = null,
    val checkedAt: Long? = null,
)

/**
 * Single-flight background index requests. Identical active requests share
 * their flow, including when the tab is recreated. Changed revisions cancel
 * obsolete requests. A mutex prevents their blocking filesystem work from
 * overlapping with a replacement scan.
 */
internal class DownloadRefreshCoordinator<K, V>(
    private val scope: CoroutineScope,
    private val reuseCompletedForMillis: Long = 0,
    private val nowMillis: () -> Long = { System.nanoTime() / 1_000_000L },
    private val canReuse: (V) -> Boolean = { false },
) {
    private class Session<K, V>(
        val key: K,
        val state: StateFlow<V>,
        val job: Job,
    ) {
        @Volatile var completedAt: Long? = null
    }
    private var active: Session<K, V>? = null
    private val scanGate = Mutex()

    @Synchronized
    fun request(
        key: K,
        initial: V,
        operation: suspend (emit: (V) -> Unit) -> Unit,
    ): StateFlow<V> {
        active?.takeIf { it.key == key }?.let { existing ->
            // Foreground reattachment must not restart active work.
            if (existing.job.isActive) return existing.state
            val finished = existing.completedAt
            if (reuseCompletedForMillis > 0 && finished != null &&
                nowMillis() - finished in 0 until reuseCompletedForMillis &&
                canReuse(existing.state.value)
            ) return existing.state
        }
        active?.job?.cancel()
        val state = MutableStateFlow(initial)
        val readOnly = state.asStateFlow()
        lateinit var session: Session<K, V>
        val job = scope.launch(start = CoroutineStart.LAZY) {
            scanGate.withLock {
                coroutineContext.ensureActive()
                operation { value ->
                    coroutineContext.ensureActive()
                    state.value = value
                }
                coroutineContext.ensureActive()
                session.completedAt = nowMillis()
            }
        }
        session = Session(key, readOnly, job)
        active = session
        job.start()
        return readOnly
    }
}

internal object DownloadIndexCoordinator {
    internal const val REFRESH_INTERVAL_MS = 5 * 60 * 1000L

    private data class Request(
        val storage: DownloadStorageKey,
        val revision: Long,
        val availability: List<DownloadRootAvailability>,
    )

    private data class Baseline(
        val request: Request,
        val rows: DownloadDisplayRows,
        val checkedAt: Long,
        val capturedAt: Long,
    )

    // Only the single-flight worker reads or replaces this baseline.
    private var baseline: Baseline? = null

    private fun nowMillis() = System.nanoTime() / 1_000_000L
    private fun stillFresh(checkedAt: Long) = nowMillis() - checkedAt in 0 until REFRESH_INTERVAL_MS

    private val worker = DownloadRefreshCoordinator<Request, DownloadsLoadState>(
        CoroutineScope(SupervisorJob() + Dispatchers.IO),
        reuseCompletedForMillis = REFRESH_INTERVAL_MS,
        canReuse = {
            it.complete && it.error == null && !it.previousSnapshot && it.checkedAt?.let(::stillFresh) == true
        },
    )

    private fun updateKnownChapters(app: Context, key: Request, current: () -> Unit): DownloadsLoadState? {
        val prior = baseline?.takeIf {
            it.request.storage == key.storage && it.request.availability == key.availability &&
                stillFresh(it.checkedAt)
        } ?: return null
        val targets = DownloadIndex.displayTargets(prior.request.revision, key.revision) ?: return null
        current()
        val rows = if (targets.isEmpty()) prior.rows else {
            val records = DownloadIndexStorage.readForRecovery(app)
            prior.rows.update(targets, records) { id ->
                current()
                inspectIndexedChapterDirectory(Downloads.dirFor(app, id))
            }
        }
        current()
        if (observeDownloadRootAvailability(app) != key.availability || !stillFresh(prior.checkedAt)) return null
        if (rows.items != prior.rows.items) {
            DownloadDisplayCache.write(app, DownloadDisplaySnapshot(key.storage, prior.capturedAt, rows.items), key.revision)
        }
        current()
        baseline = prior.copy(request = key, rows = rows)
        return DownloadsLoadState(
            items = rows.items, complete = true, unverifiedRecords = rows.unverifiedCount,
            revision = key.revision, checkedAt = prior.checkedAt,
        )
    }

    fun request(context: Context): StateFlow<DownloadsLoadState> {
        val app = context.applicationContext
        val key = Request(
            DownloadStorageKey.current(app), DownloadIndex.revision(),
            observeDownloadRootAvailability(app),
        )
        val memory = DownloadDisplayCache.peek(key.storage)
        return worker.request(
            key,
            DownloadsLoadState(
                items = memory?.items, previousSnapshot = memory != null, revision = key.revision,
            ),
        ) { emit ->
            val jobContext = coroutineContext
            DownloadIndex.withOrdinaryDownloadRefresh(app) {
                val previous = DownloadDisplayCache.read(app, key.storage)?.items
                var indexed: List<DownloadedSeries>? = null
                var unavailable = false
                var unverified = 0
                var presentation = DownloadsLoadState(
                    items = previous, previousSnapshot = previous != null, revision = key.revision,
                )
                fun publish(next: DownloadsLoadState) {
                    presentation = next
                    emit(next)
                }
                fun current() {
                    jobContext.ensureActive()
                    DownloadIndex.checkCurrent(app, key.revision, key.storage)
                }
                try {
                    current()
                    updateKnownChapters(app, key, ::current)?.let {
                        emit(it)
                        return@withOrdinaryDownloadRefresh
                    }
                    baseline = null
                    publish(presentation.copy(progress = DownloadScanProgress("Preparing local storage")))
                    StorageLocation.invalidate()
                    Downloads.invalidateCompletion(invalidateIndex = false)
                    val scan = DownloadIndexScan(
                        app,
                        checkpoint = { jobContext.ensureActive() },
                        reportProgress = { progress -> publish(presentation.copy(progress = progress)) },
                    )
                    // Publish the freshly verified index before legacy recovery,
                    // including on warm starts with a previous display snapshot.
                    val quick = DownloadIndex.listIndexed(app, scan)
                    indexed = quick
                    current()
                    unavailable = StorageLocation.chosen(app) != null && !StorageLocation.active(app)
                    unverified = unverifiedDownloadRecordCount(DownloadIndexStorage.readForRecovery(app), quick)
                    val showPrevious = quick.isEmpty() && !previous.isNullOrEmpty()
                    publish(DownloadsLoadState(
                        items = if (showPrevious) previous else quick,
                        previousSnapshot = showPrevious,
                        storageUnavailable = unavailable,
                        unverifiedRecords = unverified, revision = key.revision,
                        progress = DownloadScanProgress("Checking older download folders"),
                    ))
                    // First successful quick verification can seed display history.
                    // Do not replace existing nonempty history with a partial result.
                    if (!unavailable && previous.isNullOrEmpty() && quick.isNotEmpty()) {
                        DownloadDisplayCache.write(
                            app, DownloadDisplaySnapshot(key.storage, System.currentTimeMillis(), quick),
                            key.revision,
                        )
                    }

                    jobContext.ensureActive()
                    val recovered = DownloadIndex.list(app, scan, key.revision, key.storage)
                    current()
                    unavailable = StorageLocation.chosen(app) != null && !StorageLocation.active(app)
                    val records = DownloadIndexStorage.readForRecovery(app)
                    unverified = unverifiedDownloadRecordCount(records, recovered)
                    val capturedAt = System.currentTimeMillis()
                    current()
                    if (!unavailable && (recovered.isNotEmpty() || unverified == 0)) {
                        DownloadDisplayCache.write(app, DownloadDisplaySnapshot(key.storage, capturedAt, recovered), key.revision)
                    }
                    val checkedAt = nowMillis()
                    val rows = if (!unavailable) DownloadDisplayRows.fromAudit(recovered, records, scan::measuredBytes) else null
                    current()
                    baseline = rows?.let { Baseline(key, it, checkedAt, capturedAt) }
                    emit(DownloadsLoadState(
                        items = recovered, complete = true, storageUnavailable = unavailable,
                        unverifiedRecords = unverified, revision = key.revision, checkedAt = checkedAt,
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
}
