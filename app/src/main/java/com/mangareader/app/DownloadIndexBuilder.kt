package com.mangareader.app

import android.content.Context
import java.io.IOException

internal object DownloadIndexBuilder {
    // Reopen the old one-shot gate once for the multi-root recovery policy.
    private const val RECOVERY_DONE = "download_index_recovered_v2"

    fun build(context: Context): List<DownloadedSeries> {
        val stored = DownloadIndexStorage.readForRecovery(context)
        val selectedUnavailable = StorageLocation.chosen(context) != null &&
            !StorageLocation.active(context)
        // An incomplete fallback scan must not consume the recovery stamp.
        if (selectedUnavailable) clearRecovery(context)

        // Repair readable folders before filtering stored records by isComplete:
        // without their path mapping the old records would be discarded first.
        DownloadPaths.recoverUnmarkedFromIndex(
            context,
            Downloads.downloadsRoot(context),
            stored,
        )
        DownloadPaths.recoverUnmarkedFromLibrary(
            context,
            Downloads.downloadsRoot(context),
        )
        Downloads.invalidateCompletion()

        val live = verifiedIndexedDownloadRecords(stored) {
            Downloads.isComplete(context, it)
        }
        val known = live.map { it.chapterId }.toMutableSet()
        val storedById = stored.associateBy { it.chapterId }

        val recovered = mutableListOf<DownloadIndexRecord>()

        // First recover directly from download_paths.json. This path does not
        // require the series to still be in the library and covers downloads
        // created after readable paths existed but before downloads_index.json
        // was populated reliably.
        DownloadPaths.knownChapterIds(context).forEach { chapterId ->
            if (chapterId in known) return@forEach
            if (!Downloads.isComplete(context, chapterId)) return@forEach
            val identity = DownloadPaths.recoverIdentity(context, chapterId)
                ?: return@forEach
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

        val scanned = needsRecovery(context, known)

        if (scanned) {
            for (entry in Library.list(context)) {
                for (chapter in ChapterCache.load(context, entry.sourceId, entry.seriesId)) {
                    if (chapter.id in known) continue
                    if (!Downloads.isComplete(context, chapter.id)) continue

                    known.add(chapter.id)
                    recovered += storedById[chapter.id]?.takeIf {
                        it.sourceId.isNotBlank() && it.seriesId.isNotBlank()
                    } ?: DownloadIndexRecord(
                        chapterId = chapter.id,
                        chapterName = chapter.name,
                        sourceId = entry.sourceId,
                        seriesId = entry.seriesId,
                        title = entry.title,
                        cover = entry.cover,
                    )
                }
            }
        }

        // Persist recovered records so the expensive repair is one-time and
        // later launches do not depend on the library/cache still being present.
        if (recovered.isNotEmpty()) {
            // Merge with the latest persisted records, not the visible subset
            // captured before a potentially slow scan. Keep temporarily
            // unavailable chapters and concurrent queue completions.
            val persisted = DownloadIndexStorage.update(context) { current ->
                mergeRecoveredDownloadRecords(current, recovered)
            }
            if (!persisted) throw IOException("Could not safely update the download index")
        }

        if (scanned && !selectedUnavailable) {
            runCatching {
                prefs(context)
                    .edit()
                    .putBoolean(RECOVERY_DONE, true)
                    .apply()
            }
        }

        return groupDownloadedRecords((live + recovered).distinctBy { it.chapterId }) { chapterId ->
            Downloads.sizeOf(context, chapterId)
        }
    }

    fun clearRecovery(context: Context) {
        runCatching {
            prefs(context)
                .edit()
                .remove(RECOVERY_DONE)
                .apply()
        }
    }

    private fun needsRecovery(
        context: Context,
        known: Set<String>,
    ): Boolean {
        // New evidence on disk always wins over an old "recovery done" stamp.
        // A previous build may have stamped recovery before path metadata or a
        // chapter cache was available.
        // Incomplete queued chapters do not justify a full-library scan.
        if (DownloadPaths.knownChapterIds(context).any { chapterId ->
                chapterId !in known && Downloads.isComplete(context, chapterId)
            }) return true
        if (prefs(context).getBoolean(RECOVERY_DONE, false)) return false

        return StorageLocation.legacyReadRoots(context).any { root ->
            root.listFiles()?.any { it.isDirectory } == true
        }
    }
}
