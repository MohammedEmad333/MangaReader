package com.mangareader.app

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue

/**
 * The download queue, shared by the UI and [DownloadService].
 *
 * State lives here rather than in `YomuApp` because a download now outlives the
 * Activity: the service keeps running with the app swiped away, and has to be
 * able to publish progress into a UI that may not exist yet. Both live in the
 * same process, so Compose snapshot state is enough — no flows, no binder. The
 * service writes from a background thread, which snapshot state supports, and
 * any composable reading [items] or [progress] recomposes on its own.
 *
 * The queue is mirrored to disk on every change so that being killed mid-run is
 * survivable. Combined with the resume behaviour already in `Downloads` (partial
 * page files are kept and skipped on the next attempt), a kill costs at most the
 * page that was in flight.
 */
object DownloadQueue {

    /** Waiting or in progress, head first. The head is what the service works on. */
    var items by mutableStateOf<List<DownloadItem>>(emptyList())
        private set

    /**
     * Chapters that stopped short, newest first, kept until dismissed.
     *
     * They deliberately don't stay in [items]: a chapter whose source has been
     * uninstalled would block everything behind it forever. Holding them here
     * instead means the queue keeps draining and the user still gets told, with
     * a Retry that puts the chapter back rather than making them find it again
     * in the series screen.
     */
    var failed by mutableStateOf<List<FailedDownload>>(emptyList())
        private set

    /**
     * How far the chapter being downloaded right now has got.
     *
     * **Two integers rather than a percent, deliberately.** A ratio cannot say
     * "I don't know the denominator yet", and that was the bug: the queue wrote
     * 0 both while the page list request was still out *and* once it had come
     * back with nothing downloaded, so the one screen that exists to explain a
     * stalled download could not tell "the source hasn't answered" from "the
     * source answered and no images are arriving". Those have different causes
     * and different fixes. [total] is null until the page list lands, which is
     * the distinction the old percent could not carry.
     */
    data class DownloadProgress(val ready: Int, val total: Int?) {
        /**
         * Whole percent, or null when there is no honest ratio to show — no
         * page list yet, or a page list with nothing in it. Callers with room
         * for only a number use this; callers with room for words should say
         * [ready] of [total] instead, which is strictly more informative.
         */
        val percent: Int?
            get() = if (total == null || total == 0) null else ready * 100 / total
    }

    /** chapterId -> progress, for the chapter being downloaded right now. */
    var progress by mutableStateOf<Map<String, DownloadProgress>>(emptyMap())
        private set

    /** Chapter id currently being fetched, or null when idle. */
    var activeId by mutableStateOf<String?>(null)
        private set

    var paused by mutableStateOf(false)
        private set

    /**
     * Chapters the user has paused individually, as opposed to [paused] which
     * stops the whole queue.
     *
     * **Kept as ids rather than a flag on [DownloadItem]** so the item list
     * stays the plain ordered thing [head] walks, and so a pause survives the
     * item being rewritten. Persisted alongside the queue: a chapter paused
     * before the process died must come back paused, or resuming happens by
     * itself and the user is not the one who asked for it.
     */
    var pausedIds by mutableStateOf<Set<String>>(emptySet())
        private set

    /**
     * Bumped every time a chapter leaves the queue. Screens that read download
     * state off the filesystem — the tick / check mark in the chapter list, the
     * storage row in More, the Downloads tab — key their `remember` on this.
     */
    var tick by mutableIntStateOf(0)
        private set

    private var restored = false
    private var autoCheckpoints = emptyMap<String, AutoDownloadCheckpoint>()

    // Both Android runners live in the app process. Never let them race for
    // the same files, progress state, or active row.
    internal val transferLock = kotlinx.coroutines.sync.Mutex()
    @Volatile internal var manualTransferRequested = false

    /** Write new candidates and the observation that found them in one commit. */
    @Synchronized
    internal fun recordAutoDiscovery(
        context: Context,
        entry: LibraryEntry,
        source: Source,
        series: Series,
        chapters: List<Chapter>,
        token: String,
    ): Boolean {
        restore(context)
        if (!source.supportsDownload || source.isAnime || source.id != entry.sourceId || series.id != entry.seriesId ||
            AutoDownloadPrefs.scheduledToken(context, entry.sourceId, entry.seriesId) != token ||
            !Library.contains(context, entry.sourceId, entry.seriesId)) return true
        val key = AutoDownloadPrefs.key(entry.sourceId, entry.seriesId)
        val plan = planAutoDownloadDiscovery(
            autoCheckpoints[key], token, chapters, AutoDownloadPrefs.limit(context).value,
        ) ?: return true
        if (plan.checkpoint == autoCheckpoints[key]) return true
        val knownFailures = failed.mapTo(HashSet()) { it.item.chapterId }
        val fresh = seriesDownloadItems(series, source, plan.candidates)
            .filterNot { it.chapterId in knownFailures }
        val added = eligibleNewDownloadItems(items, fresh) { Downloads.isComplete(context, it) }
            .map { it.copy(saveAsCbz = DownloadFormatPrefs.saveAsCbz(context), scheduledToken = token) }
        val nextItems = items + added
        val nextCheckpoints = autoCheckpoints + (key to plan.checkpoint)
        if (!DownloadQueueStore.save(context, nextItems, failed, paused, pausedIds, nextCheckpoints, confirmCommit = true)) {
            return false
        }
        autoCheckpoints = nextCheckpoints
        items = nextItems
        return true
    }

    /** Remove revoked or deleted-title work, without touching manual downloads. */
    @Synchronized
    internal fun pruneAutoDownloads(context: Context): Boolean {
        restore(context)
        val valid = Library.list(context).mapNotNull { entry ->
            AutoDownloadPrefs.scheduledToken(context, entry.sourceId, entry.seriesId)?.let { token ->
                AutoDownloadPrefs.key(entry.sourceId, entry.seriesId) to token
            }
        }.toMap()
        val nextCheckpoints = autoCheckpoints.filter { (key, value) -> valid[key] == value.token }
        val nextItems = items.filter {
            !it.isScheduledAutoDownload() || valid[AutoDownloadPrefs.key(it.sourceId, it.seriesId)] == it.scheduledToken
        }
        if (nextItems == items && nextCheckpoints == autoCheckpoints) return true
        val ids = nextItems.mapTo(HashSet()) { it.chapterId }
        val nextPauses = pausedIds.intersect(ids)
        if (!DownloadQueueStore.save(context, nextItems, failed, paused, nextPauses, nextCheckpoints, confirmCommit = true)) return false
        autoCheckpoints = nextCheckpoints
        items = nextItems
        pausedIds = nextPauses
        progress = progress.filterKeys { it in ids }
        return true
    }

    @Synchronized
    internal fun stillEligibleAuto(context: Context, item: DownloadItem): Boolean =
        !paused && item.chapterId !in pausedIds && item in items &&
            AutoDownloadPrefs.scheduledToken(context, item.sourceId, item.seriesId) == item.scheduledToken &&
            Library.contains(context, item.sourceId, item.seriesId)

    /** Do not overwrite a cancel or a replacement made while the download was stopping. */
    @Synchronized
    internal fun finishAuto(context: Context, item: DownloadItem, failure: String?) {
        if (item !in items || paused || item.chapterId in pausedIds) return
        val next = items.filterNot { it.chapterId == item.chapterId }
        val nextFailures = if (failure == null) failed else listOf(FailedDownload(item, failure)) +
            failed.filterNot { it.item.chapterId == item.chapterId }
        val nextPauses = pausedIds - item.chapterId
        if (!DownloadQueueStore.save(context, next, nextFailures, paused, nextPauses, autoCheckpoints, confirmCommit = true)) return
        items = next
        failed = nextFailures
        pausedIds = nextPauses
        progress = progress - item.chapterId
        tick++
    }

    @Synchronized
    internal fun autoHead(): DownloadItem? = if (paused) null else items.firstOrNull {
        it.isScheduledAutoDownload() && it.chapterId !in pausedIds
    }

    internal fun manualHead(): DownloadItem? = items.firstOrNull {
        !it.isScheduledAutoDownload() && it.chapterId !in pausedIds
    }

    internal fun hasManualItems() = items.any { !it.isScheduledAutoDownload() }

    // ---------- queue edits (UI side) ----------

    /**
     * Adds chapters that aren't already downloaded or already queued.
     * Returns how many were actually added, so the caller can decide whether
     * there's any point starting the service.
     */
    @Synchronized
    fun enqueue(context: Context, newItems: List<DownloadItem>): Int {
        val added = eligibleNewDownloadItems(items, newItems) { chapterId ->
            Downloads.isComplete(context, chapterId)
        }
        if (added.isEmpty()) return 0
        val saveAsCbz = DownloadFormatPrefs.saveAsCbz(context)
        items = items + added.map { it.copy(saveAsCbz = saveAsCbz) }
        // Re-queued downloads should not inherit stale individual pause flags.
        pausedIds = pausedIds - added.map { it.chapterId }.toSet()
        // Re-queuing something clears its old failure, so the same chapter can't
        // sit in both lists at once.
        failed = failed.filterNot { f -> added.any { it.chapterId == f.item.chapterId } }
        save(context)
        return added.size
    }

    /**
     * Schedule a chapter next while preserving the active transfer and all
     * other queued chapters' relative order. Persist the new order for restart.
     */
    @Synchronized
    fun prioritize(context: Context, chapterId: String): Boolean {
        if (chapterId.isBlank() || chapterId == activeId ||
            items.none { it.chapterId == chapterId }) return false
        val reordered = prioritizeQueuedItem(items, chapterId, activeId) { it.chapterId }
        if (reordered == items) return false
        items = reordered
        save(context)
        return true
    }

    /** Move a waiting chapter one slot earlier, keeping active work undisturbed. */
    @Synchronized
    fun moveUp(context: Context, chapterId: String): Boolean {
        val reordered = moveQueuedItemUp(items, chapterId, activeId) { it.chapterId }
        if (reordered == items) return false
        items = reordered
        save(context)
        return true
    }

    /** Move a waiting chapter down by one slot, persisting the change. */
    @Synchronized
    fun moveDown(context: Context, chapterId: String): Boolean {
        val reordered = moveQueuedItemDown(items, chapterId, activeId) { it.chapterId }
        if (reordered == items) return false
        items = reordered
        save(context)
        return true
    }

    @Synchronized
    fun remove(context: Context, chapterId: String) {
        items = items.filterNot { it.chapterId == chapterId }
        progress = progress - chapterId
        // A pause on a chapter that is no longer queued is dead state, and it
        // would come back to life if the same chapter were queued again.
        pausedIds = pausedIds - chapterId
        save(context)
    }

    /**
     * Drops every queued chapter belonging to one series, and reports which.
     *
     * The series screen's Stop used to call [clear], which emptied the whole
     * queue — stopping one series' downloads also threw away every other
     * series waiting behind it, with no warning and no undo. The caller needs
     * the returned ids to work out whether the chapter currently being fetched
     * was one of them, since that one is held by the service and has to be
     * skipped rather than merely delisted.
     *
     * Blank [sourceId] or [seriesId] matches nothing on purpose: items queued before the
     * field was stored carry "", and those must not all be treated as one
     * series. They are unreachable from this path and only [clear] removes them.
     */
    @Synchronized
    fun removeSeries(context: Context, sourceId: String, seriesId: String): Set<String> {
        val hit = queuedChapterIdsForSeries(items, sourceId, seriesId)
        if (hit.isEmpty()) return emptySet()
        items = items.filterNot {
            it.sourceId == sourceId && it.seriesId == seriesId && it.chapterId in hit
        }
        progress = progress - hit
        // Removed downloads must not retain per-chapter pause flags if re-queued.
        pausedIds = pausedIds - hit
        save(context)
        return hit
    }

    /** True only when the given source-qualified series is queued. */
    fun hasSeries(sourceId: String, seriesId: String): Boolean =
        queuedChapterIdsForSeries(items, sourceId, seriesId).isNotEmpty()

    @Synchronized
    fun clear(context: Context) {
        items = emptyList()
        progress = emptyMap()
        pausedIds = emptySet()
        activeId = null
        save(context)
    }

    @Synchronized
    fun setPaused(context: Context, value: Boolean) {
        if (paused == value) return
        paused = value
        save(context)
    }

    /** Pauses or resumes one chapter, independently of the queue-wide [paused]. */
    @Synchronized
    fun setItemPaused(context: Context, chapterId: String, value: Boolean) {
        // Do not persist pause entries for chapters no longer in the queue.
        if (value && items.none { it.chapterId == chapterId }) return
        if ((chapterId in pausedIds) == value) return
        pausedIds = if (value) pausedIds + chapterId else pausedIds - chapterId
        save(context)
    }

    /** True when this chapter is paused on its own. */
    fun isItemPaused(chapterId: String): Boolean = chapterId in pausedIds

    /**
     * Releases every individual hold.
     *
     * Separate from [setPaused] on purpose. The queue-wide pause and a set of
     * per-chapter holds are different intents, and resuming one must not
     * silently discard the other — globally pausing while three chapters are
     * held, then resuming, has to leave those three held. This is only for the
     * case where holds are the ONLY thing stopping the queue, where "resume"
     * has no other possible meaning.
     */
    @Synchronized
    fun clearItemPauses(context: Context) {
        if (pausedIds.isEmpty()) return
        pausedIds = emptySet()
        save(context)
    }

    /** True when the given chapter is queued but not yet started. */
    fun isQueued(chapterId: String): Boolean = items.any { it.chapterId == chapterId }

    // ---------- failures ----------

    @Synchronized
    fun retry(context: Context, chapterIds: Set<String>): Int {
        val edit = DownloadQueueFailures.retry(items, failed, chapterIds)
        if (edit.changed == 0) return 0
        items = edit.items
        failed = edit.failed
        save(context)
        return edit.changed
    }

    fun retryAll(context: Context): Int =
        retry(context, failed.map { it.item.chapterId }.toSet())

    @Synchronized
    fun dismissFailed(context: Context, chapterId: String) {
        val edit = DownloadQueueFailures.dismiss(items, failed, chapterId)
        if (edit.changed == 0) return
        failed = edit.failed
        save(context)
    }

    @Synchronized
    fun clearFailed(context: Context) {
        if (failed.isEmpty()) return
        failed = DownloadQueueFailures.clear(items, failed).failed
        save(context)
    }

    // ---------- service side ----------

    /**
     * The chapter the service should work on next, or null when there's nothing.
     *
     * **Skips individually paused items rather than stopping at them.** The
     * head used to be simply the first item; once a single chapter can be
     * paused, stopping at it would let one paused row hold up every runnable
     * chapter behind it — a pause that reads as a freeze. Skipping leaves the
     * paused item exactly where it is in [items], so resuming it does not send
     * it to the back of the queue.
     */
    fun head(): DownloadItem? = items.firstOrNull { it.chapterId !in pausedIds }

    /** True when every queued chapter is individually paused. */
    fun allItemsPaused(): Boolean = items.isNotEmpty() && items.all { it.chapterId in pausedIds }

    fun setActive(chapterId: String?) {
        activeId = chapterId
    }

    /**
     * Records progress for [chapterId].
     *
     * [total] null means the page list has not come back yet. Pass it null
     * rather than 0 — 0 is a page list that arrived empty, which is a different
     * and much rarer thing.
     */
    fun setProgress(chapterId: String, ready: Int, total: Int?) {
        progress = progress + (chapterId to DownloadProgress(ready, total))
    }

    /**
     * Takes a chapter out of the queue, whether it succeeded or not.
     *
     * A non-null [failure] files it under [failed] on the way out. Its partial
     * pages stay on disk either way, so a retry resumes rather than restarts.
     */
    @Synchronized
    fun finish(context: Context, item: DownloadItem, failure: String? = null) {
        items = items.filterNot { it.chapterId == item.chapterId }
        progress = progress - item.chapterId
        pausedIds = pausedIds - item.chapterId
        if (activeId == item.chapterId) activeId = null
        if (failure != null) {
            failed = listOf(FailedDownload(item, failure)) +
                failed.filterNot { it.item.chapterId == item.chapterId }
        }
        tick++
        save(context)
    }

    // ---------- persistence ----------

    private fun save(context: Context) {
        DownloadQueueStore.save(
            context = context,
            items = items,
            failed = failed,
            paused = paused,
            pausedIds = pausedIds,
            autoCheckpoints = autoCheckpoints,
        )
    }

    /**
     * Reloads the queue written by a previous process.
     *
     * Called from `App.onCreate`, so it runs for any entry point — the Activity
     * launching, or the system restarting the service on its own. The guard makes
     * the second call a no-op rather than clobbering a queue that's already live.
     */
    @Synchronized
    fun restore(context: Context) {
        if (restored) return
        restored = true
        DownloadQueueStore.restore(context)?.let { snapshot ->
            autoCheckpoints = snapshot.autoCheckpoints
            paused = snapshot.paused
            items = snapshot.items
            // Drop pause flags for chapters no longer in the restored queue.
            // This also repairs stale state saved by older app versions.
            pausedIds = snapshot.pausedIds.intersect(items.map { it.chapterId }.toSet())
            failed = snapshot.failed
        }
    }
}
