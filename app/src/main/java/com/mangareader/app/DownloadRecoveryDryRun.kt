package com.mangareader.app

import android.content.ClipData
import android.content.Context
import android.content.Intent
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal enum class DownloadRecoveryDisposition(val label: String) {
    EXACT_MARKER_MATCH("Exact chapter marker match"),
    EXACT_PATH_INDEX_MATCH("Exact download path index match"),
    UNIQUE_PATH_MATCH("Unique source/series/chapter path match"),
    AMBIGUOUS("Ambiguous metadata match"),
    AMBIGUOUS_MULTIPLE_FOLDERS("One chapter matches multiple folders"),
    EXISTING_MAPPING_CONFLICT("Existing path mapping points elsewhere"),
    MARKER_OWNER_PATH_CONFLICT("Chapter marker conflicts with source/series folder names"),
    MARKER_PATH_INDEX_CONFLICT("Chapter marker conflicts with the path index entry for this folder"),
    PATH_INDEX_OWNER_UNRESOLVED("Path index chapter has no unique source/series owner"),
    DUPLICATE_MARKER("The same chapter marker appears in multiple folders"),
    INVALID_MARKER("Chapter marker exists but is empty or unreadable"),
    UNKNOWN_MARKER("Chapter marker has no matching cached identity"),
    SERIES_MATCH_ONLY("Source and series match; chapter name does not"),
    NO_METADATA_MATCH("No matching cached source/series/chapter metadata"),
    UNSUPPORTED_LAYOUT("Folder layout does not provide enough path evidence"),
}

internal data class DownloadRecoveryCandidate(
    val sourceId: String,
    val seriesId: String,
    val chapterId: String,
    val sourceNames: Set<String>,
    val seriesTitles: Set<String>,
    val chapterNames: Set<String>,
    val evidenceSources: Set<String> = setOf("download metadata"),
)

internal data class DownloadPathIndexSnapshot(
    val fileExists: Boolean,
    val readable: Boolean,
    val sources: Map<String, String>,
    val series: Map<String, String>,
    val chapters: Map<String, String>,
    val invalidChapterIds: Set<String> = emptySet(),
    val loadedFromBackup: Boolean = false,
    val invalidChapterPathPreviews: Map<String, String> = emptyMap(),
)

internal enum class DownloadPathIndexResolutionIssue(val label: String) {
    INVALID_CHAPTER_PATH("Invalid or unsafe chapter path"),
    SOURCE_OWNER_MISSING("No source owner for chapter folder"),
    SOURCE_OWNER_AMBIGUOUS("Multiple source owners for chapter folder"),
    SERIES_OWNER_MISSING("No source-qualified series owner for chapter folder"),
    SERIES_OWNER_AMBIGUOUS("Multiple source-qualified series owners for chapter folder"),
}

internal data class DownloadPathIndexResolutionDiagnostic(
    val issue: DownloadPathIndexResolutionIssue,
    val sourceFolder: String? = null,
    val seriesFolder: String? = null,
    val sourceId: String? = null,
    val matchingSourceIds: List<String> = emptyList(),
    val matchingSeriesIds: List<String> = emptyList(),
    val invalidChapterPathPreview: String? = null,
) {
    fun describe(): String {
        val safePathPreview = invalidChapterPathPreview
            ?.filter { it.code >= 32 && it.code != 127 }
            ?.take(240)
        return when (issue) {
            DownloadPathIndexResolutionIssue.INVALID_CHAPTER_PATH ->
                "The chapter ID is mapped to an unsafe or malformed three-segment path in download_paths.json." +
                    safePathPreview?.let { " Stored path preview: '$it'." }.orEmpty()
            DownloadPathIndexResolutionIssue.SOURCE_OWNER_MISSING ->
                "No source mapping in download_paths.json owns source folder '${sourceFolder.orEmpty()}'."
            DownloadPathIndexResolutionIssue.SOURCE_OWNER_AMBIGUOUS ->
                "Source folder '${sourceFolder.orEmpty()}' is claimed by multiple source IDs: ${matchingSourceIds.sorted().joinToString()}."
            DownloadPathIndexResolutionIssue.SERIES_OWNER_MISSING ->
                "Source ID '${sourceId.orEmpty()}' has no source-qualified series mapping for folder '${seriesFolder.orEmpty()}'."
            DownloadPathIndexResolutionIssue.SERIES_OWNER_AMBIGUOUS ->
                "Series folder '${seriesFolder.orEmpty()}' under source ID '${sourceId.orEmpty()}' is claimed by multiple series IDs: ${matchingSeriesIds.sorted().joinToString()}."
        }
    }
}

internal data class DownloadPathIndexCandidateSet(
    val candidates: List<DownloadRecoveryCandidate>,
    val unresolvedChapterIds: Set<String>,
    val diagnosticsByChapterId: Map<String, DownloadPathIndexResolutionDiagnostic> = emptyMap(),
)

/**
 * Resolve source and series ownership using the same exact-folder uniqueness
 * rule as DownloadPaths.recoverIdentity(), while preserving why a lookup fails.
 * This operates only on an immutable file snapshot.
 */
internal fun resolveDownloadPathIndexCandidates(
    snapshot: DownloadPathIndexSnapshot,
): DownloadPathIndexCandidateSet {
    val candidates = mutableListOf<DownloadRecoveryCandidate>()
    val diagnostics = linkedMapOf<String, DownloadPathIndexResolutionDiagnostic>()

    snapshot.invalidChapterIds.forEach { chapterId ->
        diagnostics[chapterId] = DownloadPathIndexResolutionDiagnostic(
            issue = DownloadPathIndexResolutionIssue.INVALID_CHAPTER_PATH,
            invalidChapterPathPreview = snapshot.invalidChapterPathPreviews[chapterId],
        )
    }
    if (!snapshot.readable) {
        return DownloadPathIndexCandidateSet(
            emptyList(),
            diagnostics.keys,
            diagnostics,
        )
    }

    snapshot.chapters.forEach { (chapterId, path) ->
        val segments = path.split('/')
        if (chapterId.isBlank() || !isSafeStoredChapterPath(path)) {
            diagnostics[chapterId] = DownloadPathIndexResolutionDiagnostic(
                issue = DownloadPathIndexResolutionIssue.INVALID_CHAPTER_PATH,
                invalidChapterPathPreview = snapshot.invalidChapterPathPreviews[chapterId] ?: path.take(240),
            )
            return@forEach
        }

        val sourceOwners = snapshot.sources.entries.filter { (sourceId, folder) ->
            sourceId.isNotBlank() && folder == segments[0]
        }
        if (sourceOwners.isEmpty()) {
            diagnostics[chapterId] = DownloadPathIndexResolutionDiagnostic(
                issue = DownloadPathIndexResolutionIssue.SOURCE_OWNER_MISSING,
                sourceFolder = segments[0],
                seriesFolder = segments[1],
            )
            return@forEach
        }
        if (sourceOwners.size > 1) {
            diagnostics[chapterId] = DownloadPathIndexResolutionDiagnostic(
                issue = DownloadPathIndexResolutionIssue.SOURCE_OWNER_AMBIGUOUS,
                sourceFolder = segments[0],
                seriesFolder = segments[1],
                matchingSourceIds = sourceOwners.map { it.key }.sorted(),
            )
            return@forEach
        }

        val sourceId = sourceOwners.single().key
        val seriesPrefix = "$sourceId|"
        val seriesOwners = snapshot.series.entries.filter { (key, folder) ->
            key.startsWith(seriesPrefix) &&
                key.removePrefix(seriesPrefix).isNotBlank() &&
                folder == segments[1]
        }
        if (seriesOwners.isEmpty()) {
            diagnostics[chapterId] = DownloadPathIndexResolutionDiagnostic(
                issue = DownloadPathIndexResolutionIssue.SERIES_OWNER_MISSING,
                sourceFolder = segments[0],
                seriesFolder = segments[1],
                sourceId = sourceId,
            )
            return@forEach
        }
        if (seriesOwners.size > 1) {
            diagnostics[chapterId] = DownloadPathIndexResolutionDiagnostic(
                issue = DownloadPathIndexResolutionIssue.SERIES_OWNER_AMBIGUOUS,
                sourceFolder = segments[0],
                seriesFolder = segments[1],
                sourceId = sourceId,
                matchingSeriesIds = seriesOwners.map { it.key.removePrefix(seriesPrefix) }.sorted(),
            )
            return@forEach
        }

        val seriesId = seriesOwners.single().key.removePrefix(seriesPrefix)
        candidates += DownloadRecoveryCandidate(
            sourceId = sourceId,
            seriesId = seriesId,
            chapterId = chapterId,
            sourceNames = setOf(segments[0]),
            seriesTitles = setOf(segments[1]),
            chapterNames = setOf(segments[2]),
            evidenceSources = setOf("download_paths.json"),
        )
    }
    return DownloadPathIndexCandidateSet(
        candidates = candidates,
        unresolvedChapterIds = diagnostics.keys,
        diagnosticsByChapterId = diagnostics,
    )
}

internal data class DownloadRecoveryTarget(
    val path: String,
    val relativePath: String?,
    val bytes: Long,
    val files: Int,
    val markerPresent: Boolean,
    val markerId: String?,
)

internal data class DownloadRecoveryDryRunEntry(
    val target: DownloadRecoveryTarget,
    val disposition: DownloadRecoveryDisposition,
    val candidate: DownloadRecoveryCandidate? = null,
    val evidence: String,
)

internal data class DownloadRecoveryDryRunReport(
    val indexReadable: Boolean,
    val pathMapAvailable: Boolean,
    val entries: List<DownloadRecoveryDryRunEntry>,
    val pathIndexFileExists: Boolean = false,
    val pathIndexReadable: Boolean = false,
    val pathIndexSourceMappings: Int = 0,
    val pathIndexSeriesMappings: Int = 0,
    val pathIndexChapterMappings: Int = 0,
    val pathIndexResolvedOwners: Int = 0,
    val pathIndexUnresolvedOwners: Int = 0,
    val pathIndexLoadedFromBackup: Boolean = false,
    val pathIndexResolutionDiagnostics: Map<String, DownloadPathIndexResolutionDiagnostic> = emptyMap(),
    val unresolvedOwnerDiagnostics: Map<String, DownloadRecoveryUnresolvedDiagnostic> = emptyMap(),
) {
    fun count(disposition: DownloadRecoveryDisposition): Int =
        entries.count { it.disposition == disposition }

    val proposedCount: Int
        get() = count(DownloadRecoveryDisposition.EXACT_MARKER_MATCH) +
            count(DownloadRecoveryDisposition.EXACT_PATH_INDEX_MATCH) +
            count(DownloadRecoveryDisposition.UNIQUE_PATH_MATCH)

    val reviewCount: Int
        get() = entries.size - proposedCount
}

/** Pure matching stage. It never writes markers, path maps, or index records. */
internal fun analyzeDownloadRecoveryTargets(
    targets: List<DownloadRecoveryTarget>,
    candidates: List<DownloadRecoveryCandidate>,
    existingPaths: Map<String, String>,
    markerCounts: Map<String, Int>,
    indexReadable: Boolean,
    pathMapAvailable: Boolean,
    pathIndexUnresolvedIds: Set<String> = emptySet(),
    pathIndexDiagnostics: Map<String, DownloadPathIndexResolutionDiagnostic> = emptyMap(),
    pathIndexFileExists: Boolean = false,
    pathIndexReadable: Boolean = false,
    pathIndexSourceMappings: Int = 0,
    pathIndexSeriesMappings: Int = 0,
    pathIndexChapterMappings: Int = 0,
    pathIndexResolvedOwners: Int = 0,
    pathIndexUnresolvedOwners: Int = 0,
    pathIndexLoadedFromBackup: Boolean = false,
    unresolvedOwnerDiagnostics: Map<String, DownloadRecoveryUnresolvedDiagnostic> = emptyMap(),
): DownloadRecoveryDryRunReport {
    fun matches(actual: String, names: Set<String>, owner: String, fallback: String): Boolean =
        names.filter { it.isNotBlank() }.any { raw ->
            legacyDownloadFolderMatches(
                actual, DownloadPathNaming.clean(raw, fallback), owner,
            )
        }

    fun sourceMatches(segment: String, candidate: DownloadRecoveryCandidate) =
        matches(segment, candidate.sourceNames + candidate.sourceId, candidate.sourceId, candidate.sourceId)

    fun seriesMatches(segment: String, candidate: DownloadRecoveryCandidate) =
        matches(
            segment, candidate.seriesTitles, "${candidate.sourceId}|${candidate.seriesId}",
            "Unknown series",
        )

    fun chapterMatches(segment: String, candidate: DownloadRecoveryCandidate) =
        matches(segment, candidate.chapterNames, candidate.chapterId, "Chapter")

    val idsByPath = existingPaths.entries.groupBy({ it.value }, { it.key })
    val initial = targets.map { target ->
        val segments = target.relativePath?.split('/')?.filter { it.isNotBlank() }.orEmpty()
        val marker = target.markerId
        val mappedIdsAtPath = target.relativePath?.let { idsByPath[it] }.orEmpty()
        val result = when {
            target.markerPresent && marker.isNullOrBlank() ->
                DownloadRecoveryDryRunEntry(
                    target, DownloadRecoveryDisposition.INVALID_MARKER,
                    evidence = "A chapter marker exists but cannot be read as a non-empty ID.",
                )
            marker != null && (markerCounts[marker] ?: 0) > 1 ->
                DownloadRecoveryDryRunEntry(
                    target, DownloadRecoveryDisposition.DUPLICATE_MARKER,
                    evidence = "The same chapter ID marker is present in more than one audited folder.",
                )
            marker != null && marker in pathIndexUnresolvedIds ->
                DownloadRecoveryDryRunEntry(
                    target, DownloadRecoveryDisposition.PATH_INDEX_OWNER_UNRESOLVED,
                    candidates.singleOrNull { it.chapterId == marker },
                    pathIndexDiagnostics[marker]?.describe()
                        ?: "The marker ID exists in download_paths.json, but its source or source-qualified series folder does not have a unique owner.",
                )
            marker != null && mappedIdsAtPath.any { it != marker } ->
                DownloadRecoveryDryRunEntry(
                    target, DownloadRecoveryDisposition.MARKER_PATH_INDEX_CONFLICT,
                    evidence = "The physical folder is mapped to a different chapter ID in download_paths.json: ${mappedIdsAtPath.filter { it != marker }.sorted().joinToString()}.",
                )
            marker != null -> {
                val exact = candidates.filter { it.chapterId == marker }
                if (exact.isEmpty()) {
                    DownloadRecoveryDryRunEntry(
                        target, DownloadRecoveryDisposition.UNKNOWN_MARKER,
                        evidence = "The marker ID is absent from downloads_index.json, download_paths.json and the retained source-qualified chapter caches.",
                    )
                } else {
                    val ownerMatches = if (segments.size >= 2) exact.filter { candidate ->
                        sourceMatches(segments[0], candidate) && seriesMatches(segments[1], candidate)
                    } else emptyList()
                    val selected = when {
                        exact.size == 1 -> exact
                        ownerMatches.isNotEmpty() -> ownerMatches
                        else -> exact
                    }.distinctBy { Triple(it.sourceId, it.seriesId, it.chapterId) }
                    if (selected.size != 1) {
                        DownloadRecoveryDryRunEntry(
                            target, DownloadRecoveryDisposition.AMBIGUOUS,
                            evidence = "The exact marker ID is associated with multiple source/series owners.",
                        )
                    } else {
                        val candidate = selected.single()
                        val ownerPathMismatch = segments.size >= 2 &&
                            (!sourceMatches(segments[0], candidate) ||
                                !seriesMatches(segments[1], candidate))
                        val mapped = existingPaths[candidate.chapterId]
                        when {
                            ownerPathMismatch ->
                                DownloadRecoveryDryRunEntry(
                                    target, DownloadRecoveryDisposition.MARKER_OWNER_PATH_CONFLICT,
                                    candidate,
                                    "The exact chapter marker exists, but the physical source/series path does not match its cached owner.",
                                )
                            pathMapAvailable && mapped != null &&
                                (target.relativePath == null || mapped != target.relativePath) ->
                                DownloadRecoveryDryRunEntry(
                                    target, DownloadRecoveryDisposition.EXISTING_MAPPING_CONFLICT,
                                    candidate,
                                    "The path index already maps this chapter to '$mapped'.",
                                )
                            else -> DownloadRecoveryDryRunEntry(
                                target, DownloadRecoveryDisposition.EXACT_MARKER_MATCH,
                                candidate,
                                if ("download_paths.json" in candidate.evidenceSources && mapped == target.relativePath) {
                                    "Unique chapter marker, source owner, series owner and physical path all match download_paths.json."
                                } else {
                                    "Unique exact chapter ID marker matched retained source and series metadata."
                                },
                            )
                        }
                    }
                }
            }
            target.relativePath != null && mappedIdsAtPath.size > 1 ->
                DownloadRecoveryDryRunEntry(
                    target, DownloadRecoveryDisposition.AMBIGUOUS,
                    evidence = "Multiple chapter IDs in download_paths.json claim the same physical folder.",
                )
            target.relativePath != null && mappedIdsAtPath.any { it in pathIndexUnresolvedIds } ->
                DownloadRecoveryDryRunEntry(
                    target, DownloadRecoveryDisposition.PATH_INDEX_OWNER_UNRESOLVED,
                    evidence = mappedIdsAtPath.mapNotNull { pathIndexDiagnostics[it] }
                        .distinct()
                        .joinToString("; ") { it.describe() }
                        .ifBlank {
                            "download_paths.json maps this physical folder, but at least one mapped chapter has no unique source/series owner."
                        },
                )
            target.relativePath != null && mappedIdsAtPath.isNotEmpty() -> {
                val pathCandidates = candidates.filter {
                    it.chapterId in mappedIdsAtPath &&
                        sourceMatches(segments.getOrNull(0).orEmpty(), it) &&
                        seriesMatches(segments.getOrNull(1).orEmpty(), it) &&
                        chapterMatches(segments.getOrNull(2).orEmpty(), it)
                }.distinctBy { Triple(it.sourceId, it.seriesId, it.chapterId) }
                when {
                    pathCandidates.size == 1 ->
                        DownloadRecoveryDryRunEntry(
                            target, DownloadRecoveryDisposition.EXACT_PATH_INDEX_MATCH,
                            pathCandidates.single(),
                            "The source-qualified path index maps this exact physical folder to one chapter identity; no chapter marker is present.",
                        )
                    pathCandidates.size > 1 ->
                        DownloadRecoveryDryRunEntry(
                            target, DownloadRecoveryDisposition.AMBIGUOUS,
                            evidence = "Multiple source-qualified chapter identities claim this physical folder.",
                        )
                    else ->
                        DownloadRecoveryDryRunEntry(
                            target, DownloadRecoveryDisposition.PATH_INDEX_OWNER_UNRESOLVED,
                            evidence = "download_paths.json maps this physical folder, but the source/series ownership could not be resolved uniquely.",
                        )
                }
            }
            segments.size != 3 ->
                DownloadRecoveryDryRunEntry(
                    target, DownloadRecoveryDisposition.UNSUPPORTED_LAYOUT,
                    evidence = "No chapter marker and the folder is not in Source/Series/Chapter layout.",
                )
            else -> {
                val sourceSeries = candidates.filter { candidate ->
                    sourceMatches(segments[0], candidate) && seriesMatches(segments[1], candidate)
                }
                val exact = sourceSeries.filter { chapterMatches(segments[2], it) }
                    .distinctBy { Triple(it.sourceId, it.seriesId, it.chapterId) }
                when {
                    exact.size > 1 -> DownloadRecoveryDryRunEntry(
                        target, DownloadRecoveryDisposition.AMBIGUOUS,
                        evidence = "More than one chapter identity matches the same source/series/chapter folder names.",
                    )
                    exact.size == 1 -> {
                        val candidate = exact.single()
                        val mapped = existingPaths[candidate.chapterId]
                        when {
                            pathMapAvailable && mapped != null && mapped != target.relativePath ->
                                DownloadRecoveryDryRunEntry(
                                    target, DownloadRecoveryDisposition.EXISTING_MAPPING_CONFLICT,
                                    candidate,
                                    "The path index already maps this chapter to '$mapped'.",
                                )
                            else -> DownloadRecoveryDryRunEntry(
                                target, DownloadRecoveryDisposition.UNIQUE_PATH_MATCH,
                                candidate,
                                "Source, series and chapter names uniquely match the saved metadata.",
                            )
                        }
                    }
                    sourceSeries.isNotEmpty() -> DownloadRecoveryDryRunEntry(
                        target, DownloadRecoveryDisposition.SERIES_MATCH_ONLY,
                        evidence = "Source and series names match, but no unique chapter name matches.",
                    )
                    else -> DownloadRecoveryDryRunEntry(
                        target, DownloadRecoveryDisposition.NO_METADATA_MATCH,
                        evidence = "No cached metadata matches all path ownership segments.",
                    )
                }
            }
        }
        result
    }

    val proposedOwners = initial.mapNotNull { entry ->
        val candidate = entry.candidate ?: return@mapNotNull null
        if (entry.disposition != DownloadRecoveryDisposition.EXACT_MARKER_MATCH &&
            entry.disposition != DownloadRecoveryDisposition.EXACT_PATH_INDEX_MATCH &&
            entry.disposition != DownloadRecoveryDisposition.UNIQUE_PATH_MATCH
        ) return@mapNotNull null
        Triple(candidate.sourceId, candidate.seriesId, candidate.chapterId)
    }
    val duplicateOwners = proposedOwners.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
    val final = initial.map { entry ->
        val candidate = entry.candidate
        if (candidate != null &&
            Triple(candidate.sourceId, candidate.seriesId, candidate.chapterId) in duplicateOwners &&
            (entry.disposition == DownloadRecoveryDisposition.EXACT_MARKER_MATCH ||
                entry.disposition == DownloadRecoveryDisposition.EXACT_PATH_INDEX_MATCH ||
                entry.disposition == DownloadRecoveryDisposition.UNIQUE_PATH_MATCH)
        ) entry.copy(
            disposition = DownloadRecoveryDisposition.AMBIGUOUS_MULTIPLE_FOLDERS,
            evidence = "The same source/series/chapter identity matches multiple physical folders.",
        ) else entry
    }
    return DownloadRecoveryDryRunReport(
        indexReadable = indexReadable,
        pathMapAvailable = pathMapAvailable,
        entries = final,
        pathIndexFileExists = pathIndexFileExists,
        pathIndexReadable = pathIndexReadable,
        pathIndexSourceMappings = pathIndexSourceMappings,
        pathIndexSeriesMappings = pathIndexSeriesMappings,
        pathIndexChapterMappings = pathIndexChapterMappings,
        pathIndexResolvedOwners = pathIndexResolvedOwners,
        pathIndexUnresolvedOwners = pathIndexUnresolvedOwners,
        pathIndexLoadedFromBackup = pathIndexLoadedFromBackup,
        pathIndexResolutionDiagnostics = pathIndexDiagnostics,
        unresolvedOwnerDiagnostics = unresolvedOwnerDiagnostics,
    )
}

/** Read the index without AtomicFile.openRead(), which may repair a backup file. */
internal fun readDownloadIndexReadOnly(context: Context): Pair<Boolean, List<DownloadIndexRecord>> =
    runCatching {
        val base = File(context.applicationContext.filesDir, "downloads_index.json")
        val file = when {
            base.isFile -> base
            File(base.path + ".bak").isFile -> File(base.path + ".bak")
            else -> return@runCatching emptyList()
        }
        val array = JSONArray(file.readText(Charsets.UTF_8))
        (0 until array.length()).map { index ->
            val obj = array.getJSONObject(index)
            DownloadIndexRecord(
                chapterId = obj.getString("chapterId"),
                chapterName = obj.optString("chapterName"),
                sourceId = obj.optString("sourceId"),
                seriesId = obj.optString("seriesId"),
                title = obj.optString("title"),
                cover = obj.optString("cover"),
            )
        }
    }.fold({ true to it }, { false to emptyList() })

/**
 * Read all three identity maps from download_paths.json without invoking
 * DownloadPaths.load(), rebuild(), or AtomicFile.openRead().
 */
internal fun readDownloadPathIndexReadOnly(context: Context): DownloadPathIndexSnapshot {
    val base = File(context.applicationContext.filesDir, "download_paths.json")
    val files = listOf(base, File(base.path + ".bak")).filter { it.isFile }
    if (files.isEmpty()) {
        return DownloadPathIndexSnapshot(false, false, emptyMap(), emptyMap(), emptyMap())
    }
    for (file in files) {
        val root = runCatching { JSONObject(file.readText(Charsets.UTF_8)) }.getOrNull() ?: continue
        val sources = readSafeFolderMap(root.optJSONObject("sources"), chapterPaths = false)
        val series = readSafeFolderMap(root.optJSONObject("series"), chapterPaths = false)
            .filterKeys { key ->
                val separator = key.indexOf('|')
                separator > 0 && separator < key.lastIndex
            }
        val invalidChapterIds = mutableSetOf<String>()
        val invalidChapterPathPreviews = mutableMapOf<String, String>()
        val chapters = readSafeFolderMap(
            root.optJSONObject("chapters"),
            chapterPaths = true,
            invalidKeys = invalidChapterIds,
            invalidPathPreviews = invalidChapterPathPreviews,
        )
        return DownloadPathIndexSnapshot(
            fileExists = true,
            readable = true,
            sources = sources,
            series = series,
            chapters = chapters,
            invalidChapterIds = invalidChapterIds,
            loadedFromBackup = file.name.endsWith(".bak"),
            invalidChapterPathPreviews = invalidChapterPathPreviews,
        )
    }
    return DownloadPathIndexSnapshot(true, false, emptyMap(), emptyMap(), emptyMap())
}

private fun readSafeFolderMap(
    obj: JSONObject?,
    chapterPaths: Boolean,
    invalidKeys: MutableSet<String> = mutableSetOf(),
    invalidPathPreviews: MutableMap<String, String> = mutableMapOf(),
): Map<String, String> {
    if (obj == null) return emptyMap()
    val result = linkedMapOf<String, String>()
    val keys = obj.keys()
    while (keys.hasNext()) {
        val key = keys.next()
        val value = obj.optString(key)
        val valid = if (chapterPaths) isSafeStoredChapterPath(value)
        else isSafeStoredDownloadFolder(value)
        if (key.isBlank() || !valid) {
            if (chapterPaths && key.isNotBlank()) {
                invalidKeys += key
                invalidPathPreviews[key] = value.take(240)
            }
            continue
        }
        result[key] = value
    }
    return result
}

/** Read a chapter cache without creating directories or asking AtomicFile to repair backups. */
internal fun readChapterCacheReadOnly(
    context: Context,
    sourceId: String,
    seriesId: String,
    legacyCacheAllowed: Boolean,
): List<Chapter> = runCatching {
    val directory = File(context.applicationContext.filesDir, "chapterlists")
    val scoped = File(directory, "${chapterCacheScopeKey(sourceId, seriesId)}.json")
    val legacy = File(directory, "${offlineKey(seriesId)}.json")
    val file = when {
        scoped.isFile -> scoped
        File(scoped.path + ".bak").isFile -> File(scoped.path + ".bak")
        legacyCacheAllowed && legacy.isFile -> legacy
        legacyCacheAllowed && File(legacy.path + ".bak").isFile ->
            File(legacy.path + ".bak")
        else -> return emptyList()
    }
    val array = JSONArray(file.readText(Charsets.UTF_8))
    (0 until array.length()).map { index ->
        val obj = array.getJSONObject(index)
        Chapter(
            id = obj.getString("id"),
            name = obj.optString("name"),
            handle = null,
            dateUploaded = obj.optLong("date", 0L),
            scanlator = obj.optString("scanlator").takeIf { it.isNotBlank() },
            number = ChapterRecognition.parse(
                seriesTitle = "",
                chapterName = obj.optString("name"),
                fromSource = obj.optDouble("number", Chapter.NO_NUMBER.toDouble()).toFloat(),
            ),
        )
    }
}.getOrDefault(emptyList())

internal fun readChapterMarker(directory: File): Pair<Boolean, String?> {
    val marker = File(directory, DownloadPaths.ID_MARKER)
    if (!marker.exists()) return false to null
    val id = runCatching {
        if (!marker.isFile || marker.length() > 4096L || marker.canonicalPath != marker.absolutePath) null
        else marker.readText(Charsets.UTF_8).trim().takeIf { it.isNotBlank() }
    }.getOrNull()
    return true to id
}

private fun knownDownloadRoots(context: Context): List<File> {
    val app = context.applicationContext
    val selected = StorageLocation.chosen(app)
    val selectedBase = selected?.let(StorageLocation::appFolderIn)
    val active = StorageLocation.peekResolvedBase(app)
    val modern = listOfNotNull(active, selectedBase, app.filesDir).map { File(it, StorageLocation.DOWNLOADS) }
    val legacy = listOfNotNull(active, selected, app.filesDir, selectedBase).map { File(it, StorageLocation.CHAPTERS) }
    return (modern + legacy).distinctBy { it.absolutePath }
}

private fun relativeDownloadPath(directory: File, roots: List<File>): String? {
    val canonical = runCatching { directory.canonicalPath }.getOrNull() ?: return null
    if (canonical != directory.absolutePath) return null
    return roots.asSequence().mapNotNull { root ->
        val base = runCatching { root.canonicalPath }.getOrNull() ?: return@mapNotNull null
        val prefix = base.trimEnd(File.separatorChar) + File.separator
        canonical.takeIf { it.startsWith(prefix) }?.removePrefix(prefix)?.replace(File.separatorChar, '/')
    }.firstOrNull()
}

/**
 * Complete read-only analysis of every complete, unlinked folder in an audit.
 * No DownloadPaths.load/rebuild, DownloadIndex.list/update, marker writes,
 * page moves, deletes or network requests are performed.
 */
internal fun buildDownloadRecoveryDryRun(
    context: Context,
    audit: DownloadStorageAudit,
): DownloadRecoveryDryRunReport {
    val app = context.applicationContext
    val (indexReadable, records) = readDownloadIndexReadOnly(app)
    val pathIndex = readDownloadPathIndexReadOnly(app)
    val pathIndexCandidates = resolveDownloadPathIndexCandidates(pathIndex)
    val inMemoryPaths = DownloadPaths.snapshotForAudit()
    val existingPaths = if (pathIndex.readable) pathIndex.chapters else inMemoryPaths.orEmpty()
    val pathMapAvailable = pathIndex.readable || inMemoryPaths != null

    val library = Library.list(app)
    val sourceNames = SourceNames.all(app)
    val legacyCacheReadable = library.groupingBy { it.seriesId }.eachCount()
    val candidateRows = mutableListOf<DownloadRecoveryCandidate>()
    candidateRows += pathIndexCandidates.candidates.map { candidate ->
        candidate.copy(
            sourceNames = candidate.sourceNames + setOfNotNull(sourceNames[candidate.sourceId]),
        )
    }
    records.filter {
        it.chapterId.isNotBlank() && it.sourceId.isNotBlank() && it.seriesId.isNotBlank()
    }.forEach { record ->
        candidateRows += DownloadRecoveryCandidate(
            record.sourceId, record.seriesId, record.chapterId,
            setOfNotNull(sourceNames[record.sourceId]),
            setOf(record.title).filter { it.isNotBlank() }.toSet(),
            setOf(record.chapterName).filter { it.isNotBlank() }.toSet(),
            setOf("downloads_index.json"),
        )
    }
    library.forEach { entry ->
        readChapterCacheReadOnly(
            app, entry.sourceId, entry.seriesId,
            legacyCacheReadable[entry.seriesId] == 1,
        ).forEach { chapter ->
            if (chapter.id.isNotBlank()) {
                candidateRows += DownloadRecoveryCandidate(
                    entry.sourceId, entry.seriesId, chapter.id,
                    setOfNotNull(sourceNames[entry.sourceId]),
                    setOf(entry.title).filter { it.isNotBlank() }.toSet(),
                    setOf(chapter.name).filter { it.isNotBlank() }.toSet(),
                    setOf("source-qualified chapter cache"),
                )
            }
        }
    }
    val supplementalCandidates = resolveSupplementalDownloadPathIndexCandidates(
        snapshot = pathIndex,
        resolution = pathIndexCandidates,
        sourceNames = sourceNames,
        libraryEntries = library,
    )
    candidateRows += supplementalCandidates.values
    val unresolvedOwnerDiagnostics = diagnoseUnresolvedDownloadPathIndexOwners(
        snapshot = pathIndex,
        resolution = pathIndexCandidates,
        sourceNames = sourceNames,
        libraryEntries = library,
    ) - supplementalCandidates.keys
    val candidates = candidateRows.groupBy {
        Triple(it.sourceId, it.seriesId, it.chapterId)
    }.map { (key, values) ->
        DownloadRecoveryCandidate(
            key.first, key.second, key.third,
            values.flatMapTo(mutableSetOf()) { it.sourceNames },
            values.flatMapTo(mutableSetOf()) { it.seriesTitles },
            values.flatMapTo(mutableSetOf()) { it.chapterNames },
            values.flatMapTo(mutableSetOf()) { it.evidenceSources },
        )
    }
    val allMarkers = audit.folders.mapNotNull { folder ->
        readChapterMarker(File(folder.path)).second
    }.groupingBy { it }.eachCount()
    val roots = knownDownloadRoots(app)
    val targets = audit.folders.filter { it.kind == DownloadAuditKind.COMPLETE_UNLINKED }.map { folder ->
        val directory = File(folder.path)
        val marker = readChapterMarker(directory)
        DownloadRecoveryTarget(
            folder.path,
            relativeDownloadPath(directory, roots),
            folder.bytes,
            folder.files,
            marker.first,
            marker.second,
        )
    }
    return analyzeDownloadRecoveryTargets(
        targets = targets,
        candidates = candidates,
        existingPaths = existingPaths,
        markerCounts = allMarkers,
        indexReadable = indexReadable,
        pathMapAvailable = pathMapAvailable,
        pathIndexUnresolvedIds = pathIndexCandidates.unresolvedChapterIds - supplementalCandidates.keys,
        pathIndexDiagnostics = pathIndexCandidates.diagnosticsByChapterId - supplementalCandidates.keys,
        pathIndexFileExists = pathIndex.fileExists,
        pathIndexReadable = pathIndex.readable,
        pathIndexSourceMappings = pathIndex.sources.size,
        pathIndexSeriesMappings = pathIndex.series.size,
        pathIndexChapterMappings = pathIndex.chapters.size + pathIndex.invalidChapterIds.size,
        pathIndexResolvedOwners = pathIndexCandidates.candidates.size + supplementalCandidates.size,
        pathIndexUnresolvedOwners = pathIndexCandidates.unresolvedChapterIds.size - supplementalCandidates.size,
        pathIndexLoadedFromBackup = pathIndex.loadedFromBackup,
        unresolvedOwnerDiagnostics = unresolvedOwnerDiagnostics,
    )
}

internal fun DownloadRecoveryDryRunReport.toPlainText(): String = buildString {
    appendLine("Yomu download recovery dry-run")
    appendLine("Mode: READ ONLY — no download folders, markers or indexes were changed.")
    appendLine("Complete unlinked folders analyzed: ${entries.size}")
    appendLine("Potentially recoverable by exact evidence: $proposedCount")
    appendLine("Needs review / ambiguous: $reviewCount")
    appendLine("downloads_index.json readable: $indexReadable")
    appendLine("In-memory path map available: $pathMapAvailable")
    appendLine("download_paths.json exists: $pathIndexFileExists")
    appendLine("download_paths.json readable: $pathIndexReadable")
    appendLine("Path index loaded from backup: $pathIndexLoadedFromBackup")
    appendLine("Path index source mappings: $pathIndexSourceMappings")
    appendLine("Path index series mappings: $pathIndexSeriesMappings")
    appendLine("Path index chapter mappings: $pathIndexChapterMappings")
    appendLine("Path index identities resolved: $pathIndexResolvedOwners")
    appendLine("Path index identities unresolved: $pathIndexUnresolvedOwners")
    appendLine("Path index unresolved-owner reason counts:")
    DownloadPathIndexResolutionIssue.values().forEach { issue ->
        appendLine("  ${issue.label}: ${pathIndexResolutionDiagnostics.values.count { it.issue == issue }}")
    }
    appendLine()
    appendLine("Detailed unresolved path-index chapter ownership")
    if (pathIndexResolutionDiagnostics.isEmpty()) {
        appendLine("  None")
    } else {
        pathIndexResolutionDiagnostics.toSortedMap().forEach { (chapterId, diagnostic) ->
            appendLine("  Chapter ID: $chapterId")
            appendLine("  Issue: ${diagnostic.issue.label}")
            appendLine("  Evidence: ${diagnostic.describe()}")
        }
    }
    appendLine("Detailed supplemental unresolved-owner diagnostics")
    if (unresolvedOwnerDiagnostics.isEmpty()) {
        appendLine("  None")
    } else {
        unresolvedOwnerDiagnostics.toSortedMap().forEach { (chapterId, diagnostic) ->
            appendLine("  Chapter ID: $chapterId")
            appendLine("  Source folder: ${diagnostic.sourceFolder}")
            appendLine("  Series folder: ${diagnostic.seriesFolder}")
            appendLine("  Reason: ${diagnostic.describe()}")
        }
    }
    appendLine()
    DownloadRecoveryDisposition.values().forEach { disposition ->
        appendLine("${disposition.label}: ${count(disposition)}")
    }
    appendLine()
    appendLine("Detailed folder analysis")
    entries.forEachIndexed { index, entry ->
        val candidate = entry.candidate
        appendLine("${index + 1}. ${entry.disposition.label}")
        appendLine("   Size: ${formatBytes(entry.target.bytes)} (${entry.target.bytes} bytes)")
        appendLine("   Files: ${entry.target.files}")
        appendLine("   Path: ${entry.target.path}")
        appendLine("   Relative path: ${entry.target.relativePath ?: "unknown"}")
        appendLine("   Marker ID: ${entry.target.markerId ?: if (entry.target.markerPresent) "invalid" else "absent"}")
        entry.target.markerId?.let { markerId ->
            pathIndexResolutionDiagnostics[markerId]?.let { diagnostic ->
                appendLine("   Path index owner issue: ${diagnostic.issue.label}")
                appendLine("   Path index owner evidence: ${diagnostic.describe()}")
            }
        }
        if (candidate != null) {
            appendLine("   Candidate source ID: ${candidate.sourceId}")
            appendLine("   Candidate series ID: ${candidate.seriesId}")
            appendLine("   Candidate chapter ID: ${candidate.chapterId}")
            appendLine("   Candidate source names: ${candidate.sourceNames.sorted().joinToString(" | ")}")
            appendLine("   Candidate series titles: ${candidate.seriesTitles.sorted().joinToString(" | ")}")
            appendLine("   Candidate chapter names: ${candidate.chapterNames.sorted().joinToString(" | ")}")
            appendLine("   Candidate evidence sources: ${candidate.evidenceSources.sorted().joinToString(" | ")}")
        }
        appendLine("   Evidence: ${entry.evidence}")
    }
    appendLine()
    appendLine("A proposed match is diagnostic evidence only. This report does not apply recovery.")
    appendLine("Before a separate recovery change, re-check page integrity, marker uniqueness, current paths and index revision.")
}

internal fun writeDownloadRecoveryDryRunFile(
    context: Context,
    report: DownloadRecoveryDryRunReport,
): File {
    val directory = File(context.applicationContext.cacheDir, "reports")
    if (!directory.isDirectory && !directory.mkdirs() && !directory.isDirectory) {
        error("Could not create the private report cache directory.")
    }
    val file = File(directory, "download-recovery-dry-run-${System.currentTimeMillis()}.txt")
    file.writeText(report.toPlainText(), Charsets.UTF_8)
    return file
}

internal fun shareDownloadRecoveryDryRunFile(context: Context, file: File) {
    require(file.isFile && file.canonicalPath.startsWith(context.cacheDir.canonicalPath + File.separator))
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
    val send = Intent(Intent.ACTION_SEND).apply {
        type = "text/plain"
        putExtra(Intent.EXTRA_SUBJECT, "Yomu download recovery dry-run report")
        putExtra(Intent.EXTRA_STREAM, uri)
        clipData = ClipData.newUri(context.contentResolver, "Recovery dry-run report", uri)
        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    }
    context.startActivity(Intent.createChooser(send, "Share recovery report").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
}
