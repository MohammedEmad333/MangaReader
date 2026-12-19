package com.mangareader.app

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/** One downloaded chapter, as shown under its series. */
data class DownloadedChapter(
    val chapterId: String,
    val name: String
)

/** A series with at least one fully downloaded chapter. */
data class DownloadedSeries(
    val sourceId: String,
    val seriesId: String,
    val title: String,
    val cover: String,
    val chapters: List<DownloadedChapter>,
    val sizeBytes: Long
)

/**
 * Which series each downloaded chapter belongs to.
 *
 * `Downloads` stores pages in a directory named after an MD5 of the chapter id,
 * and that hash is one-way — given a folder full of downloads there is no way to
 * work out what series they came from, or even what their chapter ids were. Fine
 * while downloads were only ever reached *through* a series screen; not enough to
 * build a screen that lists them.
 *
 * So the service writes a record here as each chapter completes. Two properties
 * matter:
 *
 * - **It is retained identity metadata, not proof of availability.** The
 *   pages on disk determine the verified offline view. Recovery adds records
 *   without dropping unreadable ones; an incomplete scan is not deletion
 *   evidence. Readers still verify page integrity before offering offline access.
 * - **It backfills from the library.** Chapters downloaded before this index
 *   existed have no record. For anything saved to the library the mapping can be
 *   recovered anyway: `ChapterCache` now uses source-qualified series IDs,
 *   so its stored chapter lists can be re-checked against what's on disk.
 *   Downloads of series that were never saved to the library stay invisible here
 *   — nothing short of re-downloading them can recover that.
 */
object DownloadIndex {

    private val revisionFlow = MutableStateFlow(0L)
    internal val changes = revisionFlow.asStateFlow()
    internal fun revision(): Long = revisionFlow.value
    private val reconcileLock = Any()
    @Volatile private var reviewedRecovery = false

    internal fun beginReviewedRecovery() = synchronized(reconcileLock) {
        check(!reviewedRecovery) { "Reviewed recovery is already open." }
        reviewedRecovery = true
    }

    internal fun endReviewedRecovery() = synchronized(reconcileLock) {
        reviewedRecovery = false
        invalidate()
    }

    internal fun withReviewedRecoveryLock(operation: () -> Unit) = synchronized(reconcileLock) {
        check(reviewedRecovery) { "The reviewed recovery screen is closed." }
        operation()
    }

    internal fun withOrdinaryDownloadRefresh(context: Context, operation: () -> Unit) = synchronized(reconcileLock) {
        if (!reviewedRecovery && !reviewedRecoveryHasPendingJournal(context)) operation()
    }

    private data class CachedIndex(
        val revision: Long,
        val storage: DownloadStorageKey,
        val series: List<DownloadedSeries>,
    )

    private data class CachedSeriesIds(
        val revision: Long,
        val storage: DownloadStorageKey,
        val ids: Set<String>,
    )

    // ---------- writing ----------

    /**
     * Files a finished chapter under its series.
     *
     * A blank [DownloadItem.seriesId] is skipped rather than stored: without it
     * the entry couldn't be grouped or reopened, so a half-record would only put
     * an un-openable row on the screen. That case is limited to queue entries
     * written by 0.20, before the field existed.
     */
    @Synchronized
    fun record(context: Context, item: DownloadItem) {
        invalidate()
        if (item.seriesId.isBlank() || item.sourceId.isBlank() ||
            item.chapterId.isBlank()
        ) return
        // Keep the cover with the offline data as soon as the first chapter of
        // the series finishes. ensure() is idempotent, so later chapters reuse
        // the same file instead of fetching the image again.
        val localCover = DownloadCovers.ensure(context, item)
        val record = DownloadIndexRecord(
            chapterId = item.chapterId,
            chapterName = item.chapterName,
            sourceId = item.sourceId,
            seriesId = item.seriesId,
            title = item.seriesTitle,
            cover = localCover
        )
        DownloadIndexStorage.update(context) { current ->
            current.filterNot { it.chapterId == item.chapterId } + record
        }
        // A scan begun during the write must not publish the older record set.
        invalidate()
    }

    // ---------- reading ----------

    /**
     * The last result of [list].
     *
     * Everything below is disk work — reading records, sizing folders, and
     * sometimes scanning for orphans — and none of it changes unless a download
     * finishes or something is deleted, both of which clear this. Without it the
     * whole lot ran again every time the tab was opened.
     */
    @Volatile
    private var cached: CachedIndex? = null

    /**
     * The answer to [seriesIds], cached separately.
     *
     * Separate because it can be filled by the cheap path *or* by the expensive
     * one. [seriesIds] populates it without sizing or recovering; [list]
     * overwrites it with the fuller answer as a side effect, so opening the
     * Downloads tab once upgrades every later badge lookup for the rest of the
     * process. Both are dropped together by [invalidate].
     */
    @Volatile
    private var cachedIds: CachedSeriesIds? = null

    fun invalidate() {
        cached = null
        cachedIds = null
        revisionFlow.update { it + 1 }
    }

    /** Quickly display locally verified records without legacy recovery. */
    fun listIndexed(context: Context): List<DownloadedSeries> =
        listIndexed(context, DownloadIndexScan(context.applicationContext))

    internal fun listIndexed(context: Context, scan: DownloadIndexScan): List<DownloadedSeries> {
        val records = DownloadIndexStorage.readForRecovery(context.applicationContext)
        scan.phase("Checking indexed chapters", indexedChapterIds(records).size)
        val valid = verifiedIndexedDownloadRecords(records, scan::isComplete).distinctBy { it.chapterId }
        return groupDownloadedRecords(valid, scan::sizeOf)
    }

    /**
     * Downloaded series, largest first.
     *
     * Before trusting the persisted indexes, reconcile the readable download
     * tree from its per-chapter `.chapterid` markers. A stale
     * `download_paths.json` can otherwise make every `isComplete()` lookup
     * miss even while gigabytes of complete chapters are still on disk.
     *
     * If the first rebuild still returns nothing but the disk scanner can see
     * complete chapters, reopen the one-shot legacy recovery gate and retry.
     * This handles installs where an earlier recovery pass completed before the
     * current storage tree/library metadata was available.
     */
    fun list(context: Context): List<DownloadedSeries> = synchronized(reconcileLock) {
        val version = revision()
        val storage = DownloadStorageKey.current(context)
        cached?.takeIf { it.revision == version && it.storage == storage }?.series
            ?: rebuild(context.applicationContext, DownloadIndexScan(context.applicationContext), version, storage)
    }

    internal fun list(
        context: Context,
        scan: DownloadIndexScan,
        expectedRevision: Long = revision(),
        storage: DownloadStorageKey = DownloadStorageKey.current(context),
    ): List<DownloadedSeries> = synchronized(reconcileLock) {
        rebuild(context.applicationContext, scan, expectedRevision, storage)
    }

    private fun rebuild(
        appContext: Context,
        scan: DownloadIndexScan,
        expectedRevision: Long,
        storage: DownloadStorageKey,
    ): List<DownloadedSeries> {
        checkCurrent(appContext, expectedRevision, storage)
        // Other entry points (e.g. a cached chapter list) may also request reconciliation.
        if (reviewedRecovery || reviewedRecoveryHasPendingJournal(appContext)) return emptyList()
        if (BuildConfig.REHEARSAL) return listIndexed(appContext, scan)
        // Reconciliation clears lookup caches without declaring a new external
        // mutation. User/worker mutations increment the revision separately.
        Downloads.invalidateCompletion(invalidateIndex = false)
        scan.phase("Reconciling folder mappings")
        DownloadPaths.rebuild(appContext, StorageLocation.downloadReadRoots(appContext))
        scan.pathsChanged()
        val ensureCurrent = { checkCurrent(appContext, expectedRevision, storage) }
        var result = DownloadIndexBuilder.build(appContext, scan, ensureCurrent)

        if (result.isEmpty() && Downloads.count(appContext) > 0) {
            checkCurrent(appContext, expectedRevision, storage)
            DownloadIndexBuilder.clearRecovery(appContext)
            Downloads.invalidateCompletion(invalidateIndex = false)
            scan.phase("Rechecking older folder mappings")
            DownloadPaths.rebuild(appContext, StorageLocation.downloadReadRoots(appContext))
            scan.restart()
            result = DownloadIndexBuilder.build(appContext, scan, ensureCurrent)
        }

        checkCurrent(appContext, expectedRevision, storage)
        cached = CachedIndex(expectedRevision, storage, result)
        cachedIds = CachedSeriesIds(
            expectedRevision, storage, result.mapTo(mutableSetOf()) { it.seriesId },
        )
        return result
    }

    internal fun checkCurrent(context: Context, expectedRevision: Long, storage: DownloadStorageKey) {
        if (revision() != expectedRevision || DownloadStorageKey.current(context) != storage) {
            throw DownloadIndexChangedException()
        }
    }

    /**
     * Which series have at least one complete download — and nothing else.
     *
     * The library screen wants a set of ids to decide which covers get a
     * download badge. It used to get them from [list], which meant that drawing
     * the library paid for a size walk per downloaded chapter, a size-descending
     * sort, and — through [needsRecovery] — a `ChapterCache` read for every
     * entry in the library. On a 3571-entry library that measured **19.9
     * seconds of a cold start** (`SESSION_HANDOFF_0.71_RESULT.md` §2). It was the
     * whole of the "app takes some time to open" board item: turning the badge
     * off took the open from about thirty seconds to three.
     *
     * So this is the same question asked without the Downloads tab's answer
     * attached. What it drops:
     *
     * - **Sizes.** `Downloads.sizeOf` walks every page file in a chapter folder.
     *   Nothing on the library screen shows a size.
     * - **The sort.** Ordering by size to build a `Set` is wasted twice over.
     * - **Recovery.** The O(library) scan for downloads made before this index
     *   existed. Its cost belongs to the Downloads tab, which is where the user
     *   would notice something missing. See the note below.
     *
     * **What it keeps, and this is the part not to optimise away:** the
     * `isComplete` check per record. `Downloads.delete` → `forget()` calls
     * [invalidate] but **never prunes the record** from `downloads_index.json` —
     * only [deleteSeries] does, and only `DownloadQueueScreen` calls that. The
     * series-screen delete paths in `MainActivity` are the un-pruning kind. So a
     * version of this that trusted the records without checking disk would leave
     * a download badge on a series whose downloads you had just deleted, and it
     * would stay until something else rebuilt the file. The self-healing filter
     * is load-bearing for an in-app path, not only for out-of-band deletes.
     *
     * **The one behaviour change.** Downloads made before this index existed are
     * only recoverable by the scan, so until the Downloads tab is opened once in
     * a given process, those series get no badge here. That is a badge appearing
     * late rather than a wrong badge, and it is the trade the measurement asks
     * for. Opening the Downloads tab fills [cachedIds] with the full answer.
     *
     * Still O(downloaded chapters) in filesystem stats, because `isComplete`
     * misses hit `dirFor`, which probes the tree path and then every legacy
     * root. That is bounded by how much has been downloaded rather than by the
     * size of the library, which is the difference that matters — and it is
     * marked at the call site so the next report says what it costs.
     */
    fun seriesIds(context: Context): Set<String> {
        val version = revision()
        val storage = DownloadStorageKey.current(context)
        cachedIds?.takeIf { it.revision == version && it.storage == storage }?.let { return it.ids }
        return DownloadIndexStorage.read(context)
            .filter { Downloads.isComplete(context, it.chapterId) }
            .mapTo(mutableSetOf()) { it.seriesId }
            .also {
                if (revision() == version && DownloadStorageKey.current(context) == storage) {
                    cachedIds = CachedSeriesIds(version, storage, it)
                }
            }
    }

    /** Clears the stamp, so the next [list] scans again. For a moved tree. */
    fun forgetRecovery(context: Context) {
        if (BuildConfig.REHEARSAL) return
        invalidate()
        DownloadIndexBuilder.clearRecovery(context)
        invalidate()
    }

    // ---------- deleting ----------

    /** Deletes every downloaded chapter of a series, pages and cover included. */
    @Synchronized
    fun deleteSeries(context: Context, series: DownloadedSeries) {
        invalidate()
        val gone = series.chapters.map { it.chapterId }.toSet()
        Downloads.deleteMany(context, gone)
        DownloadCovers.delete(context, series.sourceId, series.seriesId)
        DownloadIndexStorage.update(context) { records ->
            records.filterNot { it.chapterId in gone }
        }
        invalidate()
    }
}

internal class DownloadIndexChangedException : java.io.IOException("Downloads changed during verification")

internal fun indexedChapterIds(records: List<DownloadIndexRecord>): Set<String> =
    records.asSequence()
        .filter { it.chapterId.isNotBlank() && it.sourceId.isNotBlank() && it.seriesId.isNotBlank() }
        .map { it.chapterId }.toSet()
