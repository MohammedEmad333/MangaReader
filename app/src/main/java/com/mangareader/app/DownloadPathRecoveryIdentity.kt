package com.mangareader.app

import java.io.File

/**
 * A folder name may not identify a unique extension after corrupt imports or
 * interrupted index repairs. Prefer no recovery over assigning the wrong owner.
 */
internal fun uniqueDownloadFolderOwner(
    owners: Map<String, String>,
    folder: String,
    keyPrefix: String? = null,
): String? {
    if (folder.isBlank()) return null
    return owners.entries.singleOrNull { (key, mappedFolder) ->
        key.isNotBlank() && mappedFolder == folder &&
            (keyPrefix == null || key.startsWith(keyPrefix))
    }?.key
}

/**
 * A duplicated .chapterid marker in two directories is ambiguous. Reusing
 * the last file returned by listFiles() could surface an unrelated chapter.
 */
internal fun uniqueScannedChapterPaths(
    observed: List<Pair<String, String>>,
): Map<String, String> = observed.asSequence()
    .filter { (chapterId, path) ->
        chapterId.isNotBlank() && isSafeStoredChapterPath(path)
    }
    .groupBy { it.first }
    .mapNotNull { (chapterId, hits) ->
        val distinctPaths = hits.map { it.second }.distinct()
        distinctPaths.singleOrNull()?.let { chapterId to it }
    }
    .toMap()

/**
 * Collect marker evidence across all known readable trees before resolving
 * identity conflicts. Unavailable roots contribute no observations and never
 * erase a mapping solely because the directory cannot currently be listed.
 */
internal fun collectScannedChapterMarkers(roots: List<File>): List<Pair<String, String>> {
    val observed = mutableListOf<Pair<String, String>>()
    for (root in roots.distinctBy { it.absolutePath }) {
        for (source in root.listFiles().orEmpty().filter { it.isDirectory }) {
            for (series in source.listFiles().orEmpty().filter { it.isDirectory }) {
                for (chapter in series.listFiles().orEmpty().filter { it.isDirectory }) {
                    val path = "${source.name}/${series.name}/${chapter.name}"
                    if (!isSafeStoredChapterPath(path)) continue
                    val marker = File(chapter, ".chapterid")
                    if (!marker.isFile) continue
                    val id = runCatching { marker.readText().trim() }.getOrNull()
                    if (!id.isNullOrBlank()) observed += id to path
                }
            }
        }
    }
    return observed
}
