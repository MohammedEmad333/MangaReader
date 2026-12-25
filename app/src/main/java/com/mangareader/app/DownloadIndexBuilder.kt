package com.mangareader.app

import android.content.Context
import java.io.IOException

internal object DownloadIndexBuilder {
    // Reopen the old one-shot gate once for the multi-root recovery policy.
    private const val RECOVERY_DONE = "download_index_recovered_v3"
    private const val LIBRARY_BATCH = 64

    fun build(
        context: Context,
        scan: DownloadIndexScan,
        ensureCurrent: () -> Unit,
    ): List<DownloadedSeries> {
        ensureCurrent()
        val stored = DownloadIndexStorage.readForRecovery(context)
        val selectedUnavailable = StorageLocation.chosen(context) != null &&
            !StorageLocation.active(context)
        // An incomplete fallback scan must not consume the recovery stamp.
        if (selectedUnavailable) clearRecovery(context)

        // Repair readable folders before filtering stored records by isComplete:
        // without their path mapping the old records would be discarded first.
        scan.phase("Recovering older folder identities")
        DownloadPaths.recoverUnmarkedFromMetadata(
            context,
            Downloads.downloadsRoot(context),
            stored,
            ensureCurrent,
            reportProgress = scan::report,
        )
        Downloads.invalidateCompletion(invalidateIndex = false)
        scan.pathsChanged()

        val storedIds = indexedChapterIds(stored)
        scan.phase("Verifying saved chapter records", storedIds.size)
        scan.expect(storedIds)
        val live = verifiedIndexedDownloadRecords(stored, scan::isComplete)
            .distinctBy { it.chapterId }
        val known = live.map { it.chapterId }.toMutableSet()
        val storedById = stored.associateBy { it.chapterId }

        val recovered = mutableListOf<DownloadIndexRecord>()
        val unresolvedComplete = mutableSetOf<String>()

        // First recover directly from download_paths.json. This path does not
        // require the series to still be in the library and covers downloads
        // created after readable paths existed but before downloads_index.json
        // was populated reliably.
        val additionalIds = DownloadPaths.knownChapterIds(context) - known
        scan.phase("Checking additional saved paths", additionalIds.size)
        scan.expect(additionalIds)
        additionalIds.forEach { chapterId ->
            if (!scan.isComplete(chapterId)) return@forEach
            val identity = DownloadPaths.recoverIdentity(context, chapterId)
            if (identity == null) {
                unresolvedComplete += chapterId
                return@forEach
            }
            known.add(chapterId)
            recovered += storedById[chapterId]?.takeIf {
                it.sourceId.isNotBlank() && it.seriesId.isNotBlank()
            } ?: DownloadIndexRecord(
                chapterId = identity.chapterId,
                chapterName = identity.chapterName,
                sourceId = identity.sourceId,
                seriesId = identity.seriesId,
                title = identity.seriesTitle,
                cover = "",
            )
        }

        // A lost source/series map can leave a valid chapter marker without an
        // owner. Consult exact cached chapter IDs even if legacy recovery was
        // stamped earlier. For old hash folders, filter by actual directory
        // names before resolving or opening files for thousands of library entries.
        val legacyHashes = if (prefs(context).getBoolean(RECOVERY_DONE, false)) {
            emptySet()
        } else {
            existingLegacyDownloadHashes(
                StorageLocation.legacyReadRoots(context) + StorageLocation.downloadReadRoots(context),
            )
        }
        val scanned = unresolvedComplete.isNotEmpty() || legacyHashes.isNotEmpty()

        if (scanned) {
            val candidates = mutableListOf<DownloadIndexRecord>()
            val library = Library.list(context)
            scan.phase("Matching library metadata", library.size)
            // Read a few cached chapter lists at once, but judge them in library
            // order so the result does not depend on which finished first.
            var matched = 0
            for (entries in library.chunked(LIBRARY_BATCH)) {
                ensureCurrent()
                val lists = readInParallel(entries) { ChapterCache.load(context, it.sourceId, it.seriesId) }
                for ((entry, chapters) in entries.zip(lists)) {
                    for (chapter in chapters) {
                        if (chapter.id.isBlank()) continue
                        // A current alias alone is not independent evidence of the
                        // old folder's source/series ownership.
                        val id = chapter.id
                        if (id in known) continue
                        if (id !in unresolvedComplete &&
                            (legacyHashes.isEmpty() || offlineKey(id) !in legacyHashes)) continue
                        candidates += DownloadIndexRecord(
                            chapterId = id,
                            chapterName = chapter.name,
                            sourceId = entry.sourceId,
                            seriesId = entry.seriesId,
                            title = entry.title,
                            cover = entry.cover,
                        )
                    }
                }
                matched += entries.size
                scan.report("Matching library metadata", matched, library.size)
            }
            val owners = uniqueCachedDownloadOwners(candidates)
            scan.phase("Verifying recovered identities", owners.size)
            for (candidate in owners) {
                val id = candidate.chapterId
                if (!scan.isComplete(id) || !known.add(id)) continue
                recovered += storedById[id]?.takeIf {
                    it.sourceId.isNotBlank() && it.seriesId.isNotBlank()
                } ?: candidate
            }
        }

        // Persist recovered records so the expensive repair is one-time and
        // later launches do not depend on the library/cache still being present.
        if (recovered.isNotEmpty()) {
            // Merge with the latest persisted records, not the visible subset
            // captured before a potentially slow scan. Keep temporarily
            // unavailable chapters and concurrent queue completions.
            ensureCurrent()
            val persisted = DownloadIndexStorage.update(context) { current ->
                ensureCurrent()
                mergeRecoveredDownloadRecords(current, recovered)
            }
            ensureCurrent()
            if (!persisted) throw IOException("Could not safely update the download index")
        }

        ensureCurrent()
        scan.phase("Saving verified download list")
        if (scanned && !selectedUnavailable) {
            runCatching {
                prefs(context)
                    .edit()
                    .putBoolean(RECOVERY_DONE, true)
                    .apply()
            }
        }

        return groupDownloadedRecordsWithEvidence((live + recovered).distinctBy { it.chapterId }, scan::detailsOf)
    }

    fun clearRecovery(context: Context) {
        runCatching {
            prefs(context)
                .edit()
                .remove(RECOVERY_DONE)
                .apply()
        }
    }

}

/** A hash is only a lookup hint; the resolved folder still needs full verification. */
internal fun existingLegacyDownloadHashes(roots: List<java.io.File>): Set<String> =
    roots.distinctBy { it.absolutePath }.flatMap { root ->
        root.listFiles().orEmpty().filter { directory ->
            directory.isDirectory && directory.name.matches(Regex("[0-9a-f]{32}")) &&
                java.io.File(directory, ".complete").isFile
        }.map { it.name }
    }.toSet()

/** An exact ID found in two different source/series scopes is ambiguous. */
internal fun uniqueCachedDownloadOwners(
    records: List<DownloadIndexRecord>,
): List<DownloadIndexRecord> = records
    .filter { it.chapterId.isNotBlank() && it.sourceId.isNotBlank() && it.seriesId.isNotBlank() }
    .groupBy { it.chapterId }
    .values
    .mapNotNull { matches ->
        matches.distinctBy { it.sourceId to it.seriesId }.singleOrNull()
    }
