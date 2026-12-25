package com.mangareader.app

import android.content.Context

/** One downloaded chapter, as shown under its series. */
data class DownloadedChapter(
    val chapterId: String,
    val name: String,
    val pageCount: Int? = null,
    val sizeBytes: Long? = null,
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

    private val indexChanges = DownloadIndexChanges()
    internal val changes = indexChanges.flow
    internal fun revision(): Long = indexChanges.revision
    internal fun displayTargets(from: Long, to: Long): Set<String>? = indexChanges.targets(from, to)
    private val reconcileLock = Any()
    @Volatile private var reviewedRecovery = false

    internal fun reviewedRecoveryInProgress(): Boolean = reviewedRecovery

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

    private val badges = DownloadBadgeCache()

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
        val changed = setOf(item.chapterId, DownloadAliases.resolve(context, item.chapterId))
        try {
            if (item.seriesId.isBlank() || item.sourceId.isBlank() || item.chapterId.isBlank()) return
            recordCompletedChapter(context, item)
        } finally {
            invalidateChapters(changed)
        }
    }

    private fun recordCompletedChapter(context: Context, item: DownloadItem) {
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

    fun invalidate() = publishChange(null)

    internal fun invalidateChapters(ids: Set<String>) {
        if (ids.isNotEmpty()) publishChange(ids)
    }

    private fun publishChange(ids: Set<String>?) = badges.invalidate {
        cached = null
        indexChanges.advance(ids)
    }

    /** Quickly display locally verified records without legacy recovery. */
    fun listIndexed(context: Context): List<DownloadedSeries> =
        listIndexed(context, DownloadIndexScan(context.applicationContext))

    internal fun listIndexed(context: Context, scan: DownloadIndexScan): List<DownloadedSeries> {
        val records = DownloadIndexStorage.readForRecovery(context.applicationContext)
        val ids = indexedChapterIds(records)
        scan.phase("Checking indexed chapters", ids.size)
        scan.expect(ids)
        val valid = verifiedIndexedDownloadRecords(records, scan::isComplete).distinctBy { it.chapterId }
        return groupDownloadedRecordsWithEvidence(valid, scan::detailsOf)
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

        val ids = result.mapTo(mutableSetOf()) { it.seriesId }
        badges.publishFull(BadgeKey(expectedRevision, storage), ids) {
            checkCurrent(appContext, expectedRevision, storage)
            cached = CachedIndex(expectedRevision, storage, result)
        }
        return result
    }

    internal fun checkCurrent(context: Context, expectedRevision: Long, storage: DownloadStorageKey) {
        if (revision() != expectedRevision || DownloadStorageKey.current(context) != storage) {
            throw DownloadIndexChangedException()
        }
    }

    /** Synchronous compatibility for chapter alias reconciliation on its worker. */
    fun seriesIds(context: Context): Set<String> = try {
        kotlinx.coroutines.runBlocking { verifiedIds(context, badgeKey(context)) }
    } catch (cancelled: kotlinx.coroutines.CancellationException) {
        throw cancelled
    } catch (_: Exception) {
        emptySet()
    }

    internal fun badgeKey(context: Context) = BadgeKey(revision(), DownloadStorageKey.current(context))

    /** Call on IO. Skip size accounting and recovery, never page integrity. */
    internal suspend fun verifiedIds(context: Context, key: BadgeKey): Set<String> =
        badges.verified(key, { badgeKey(context) }) { checkpoint ->
            val ids = mutableSetOf<String>()
            for (record in DownloadIndexStorage.readForRecovery(context)) {
                checkpoint()
                val dir = Downloads.dirFor(context, record.chapterId, checkpoint)
                if (inspectOfflineChapter(dir, checkpoint).isComplete) ids.add(record.seriesId)
            }
            ids
        }

    /** Clears the stamp, so the next [list] scans again. For a moved tree. */
    fun forgetRecovery(context: Context) {
        invalidate()
        DownloadIndexBuilder.clearRecovery(context)
        invalidate()
    }

    // ---------- deleting ----------

    /** Deletes every downloaded chapter of a series, pages and cover included. */
    @Synchronized
    fun deleteSeries(context: Context, series: DownloadedSeries) {
        val ids = series.chapters.map { it.chapterId }.filter { it.isNotBlank() }.toSet()
        if (ids.isEmpty()) return
        val changed = ids + ids.map { DownloadAliases.resolve(context, it) }
        try {
            val gone = Downloads.deleteChapterDirectories(context, ids)
            if (gone == ids) DownloadCovers.delete(context, series.sourceId, series.seriesId)
            DownloadIndexStorage.update(context) { records ->
                records.filterNot { it.chapterId in gone }
            }
        } finally {
            invalidateChapters(changed)
        }
    }
}

internal class DownloadIndexChangedException : java.io.IOException("Downloads changed during verification")

internal fun indexedChapterIds(records: List<DownloadIndexRecord>): Set<String> =
    records.asSequence()
        .filter { it.chapterId.isNotBlank() && it.sourceId.isNotBlank() && it.seriesId.isNotBlank() }
        .map { it.chapterId }.toSet()
