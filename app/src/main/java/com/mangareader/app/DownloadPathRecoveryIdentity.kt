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

/** Only the precise owner-derived suffix used by DownloadPathNaming is evidence. */
internal fun legacyDownloadFolderMatches(actual: String, desired: String, ownerId: String): Boolean =
    actual == desired || actual == "$desired (${offlineKey(ownerId).take(6)})"

internal data class LegacyRecoveryBinding(
    val sourceId: String,
    val seriesId: String,
    val chapterId: String,
    val path: String,
)

/**
 * Resolve a one-to-one relation at every level before writing any marker.
 * Reject a candidate if any competing owner or alternate path exists.
 */
internal fun uniqueLegacyRecoveryBindings(
    candidates: List<LegacyRecoveryBinding>,
): List<LegacyRecoveryBinding> {
    val valid = candidates.distinct().filter {
        it.sourceId.isNotBlank() && it.seriesId.isNotBlank() &&
            it.chapterId.isNotBlank() && isSafeStoredChapterPath(it.path)
    }
    fun sourcePath(binding: LegacyRecoveryBinding) = binding.path.substringBefore('/')
    fun seriesPath(binding: LegacyRecoveryBinding) = binding.path.substringBeforeLast('/')
    fun seriesOwner(binding: LegacyRecoveryBinding) = binding.sourceId to binding.seriesId
    val sourceOwners = valid.groupBy(::sourcePath)
    val sourcePaths = valid.groupBy { it.sourceId }
    val seriesOwners = valid.groupBy(::seriesPath)
    val seriesPaths = valid.groupBy(::seriesOwner)
    val chapterOwners = valid.groupBy { it.path }
    val chapterPaths = valid.groupBy { it.chapterId }
    return valid.filter { binding ->
        sourceOwners.getValue(sourcePath(binding)).map { it.sourceId }.distinct().size == 1 &&
            sourcePaths.getValue(binding.sourceId).map(::sourcePath).distinct().size == 1 &&
            seriesOwners.getValue(seriesPath(binding)).map(::seriesOwner).distinct().size == 1 &&
            seriesPaths.getValue(seriesOwner(binding)).map(::seriesPath).distinct().size == 1 &&
            chapterOwners.getValue(binding.path).size == 1 &&
            chapterPaths.getValue(binding.chapterId).size == 1
    }
}
