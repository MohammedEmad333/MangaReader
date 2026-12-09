package com.mangareader.app

import android.content.Context
import java.io.File
import java.util.UUID

/** What a reorganise run did, for the message afterwards. */
internal data class ReorganiseReport(
    val moved: Int,
    val alreadyFiled: Int,
    val unidentified: Int,
    val skipped: Int = 0,
)

/**
 * Files chapters downloaded before the readable tree existed into it.
 *
 * The folder name is an MD5 of the chapter id and that hash is one-way, so the
 * only way back to a name is a record that already knows it. [DownloadIndex] is
 * exactly that record, and it can recover more than it was written with: for any
 * series in the library it re-derives the mapping from [ChapterCache], so
 * chapters downloaded before the index existed are still placeable as long as
 * the series was saved.
 *
 * Whatever it still can't name is **left exactly where it is and keeps working**,
 * because `Downloads.dirFor` reads both layouts. That's the difference between
 * this being a migration and being a gamble — a chapter that can't be identified
 * loses its readable folder, not its pages.
 *
 * Not suspend, but it walks and copies directories: call it off the main thread.
 */
internal fun reorganiseDownloads(context: Context): Result<ReorganiseReport> = runCatching {
    // Every chapter folder is about to move, so anything remembered about where
    // they were is now wrong.
    Downloads.invalidateCompletion()
    // Resolved once. Classloading 26 extension APKs per chapter would dominate
    // the run, and the cache behind this returns the same list anyway.
    val sourceNames = runCatching {
        SourceManager.listAllSources(context).associate { it.id to it.name }
    }.getOrDefault(emptyMap())

    val root = Downloads.downloadsRoot(context)
    var moved = 0
    var alreadyFiled = 0
    var skipped = 0
    val legacyRoots = StorageLocation.legacyReadRoots(context)
        .mapTo(mutableSetOf()) { it.canonicalFile }

    DownloadIndex.list(context).forEach { series ->
        series.chapters.forEach { chapter ->
            // Read before register(), which assigns the new path: afterwards
            // dirFor prefers that path and there'd be no way back to the folder
            // the pages are actually in.
            val from = Downloads.dirFor(context, chapter.chapterId)
            if (!from.isDirectory) return@forEach
            // Reorganisation migrates legacy hash directories only. Modern
            // chapters in a selected or fallback root are already filed and
            // must not be moved merely because another root became active.
            if (from.canonicalFile.parentFile !in legacyRoots) {
                alreadyFiled++
                return@forEach
            }

            val item = DownloadItem(
                sourceId = series.sourceId,
                chapterId = chapter.chapterId,
                chapterName = chapter.name,
                seriesTitle = series.title,
                seriesId = series.seriesId,
                cover = series.cover
            )
            val to = File(
                root,
                DownloadPaths.register(context, item, sourceNames[series.sourceId])
            )
            if (from.absolutePath == to.absolutePath) {
                alreadyFiled++
                return@forEach
            }

            val ok = moveLegacyChapterWithoutReplacing(from, to, root.parentFile ?: root)

            if (ok) {
                // The marker the old layout never had. Writing it here is what
                // makes these chapters recoverable by a scan from now on.
                runCatching { File(to, DownloadPaths.ID_MARKER).writeText(chapter.chapterId) }
                moved++
            } else {
                // An occupied destination or failed copy is not permission to
                // overwrite a saved chapter. Leave the old folder recoverable.
                skipped++
            }
        }
    }

    val legacy = StorageLocation.legacyRoots(context)
    val unidentified = legacy.sumOf { dir ->
        dir.listFiles()?.count { it.isDirectory } ?: 0
    }
    // delete() only succeeds on an empty directory, so this tidies away the old
    // folder when everything moved and leaves it alone when something didn't.
    legacy.forEach { runCatching { it.delete() } }

    Downloads.invalidateCompletion()
    ReorganiseReport(moved, alreadyFiled, unidentified, skipped)
}

/**
 * Never replace a destination, even when it carries the same chapter marker.
 * On cross-volume moves, stage outside the scanned downloads tree and verify
 * the complete copy before publishing it or removing the original.
 */
internal fun moveLegacyChapterWithoutReplacing(from: File, to: File, stagingBase: File): Boolean =
    runCatching {
        if (from.canonicalFile == to.canonicalFile) return@runCatching false
        if (!inspectOfflineChapter(from).isComplete || to.exists()) return@runCatching false
        val parent = to.parentFile ?: return@runCatching false
        if (!parent.isDirectory && !parent.mkdirs() && !parent.isDirectory) return@runCatching false
        if (to.exists()) return@runCatching false
        if (from.renameTo(to)) return@runCatching true

        val staging = File(stagingBase, ".yomu-reorganise-" + UUID.randomUUID().toString())
        if (!staging.mkdir()) return@runCatching false
        try {
            val copy = File(staging, "chapter")
            if (!from.copyRecursively(copy, overwrite = false)) return@runCatching false
            val original = inspectOfflineChapter(from)
            val copied = inspectOfflineChapter(copy)
            if (!original.isComplete || !copied.isComplete ||
                original.expectedPages != copied.expectedPages) return@runCatching false
            if (to.exists() || !copy.renameTo(to)) return@runCatching false
            // The destination is now complete. A failed source cleanup may
            // leave a duplicate but must never destroy the verified copy.
            from.deleteRecursively()
            true
        } finally {
            staging.deleteRecursively()
        }
    }.getOrDefault(false)

