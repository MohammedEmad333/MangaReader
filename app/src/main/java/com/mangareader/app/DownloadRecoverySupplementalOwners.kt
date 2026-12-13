package com.mangareader.app

/**
 * Tachiyomi chapter IDs are stored as "<numeric source id>:<chapter URL>".
 * Only accept that exact numeric-prefix form; never infer an owner from a
 * folder name or from a non-Tachiyomi marker.
 */
internal fun tachiyomiSourceIdFromChapterId(chapterId: String): String? {
    val match = Regex("^([0-9]+):(.+)$").matchEntire(chapterId) ?: return null
    return "tachi:${match.groupValues[1]}"
}

/**
 * Resolve missing path-index owner links from independent, persisted identity
 * evidence. This is deliberately limited to missing owners: malformed paths and
 * ambiguous source/series owners remain unresolved.
 *
 * A source owner is supplemented only when the marker's Tachiyomi source ID
 * maps to a persisted SourceNames entry that matches the stored source folder.
 * A series owner is supplemented only when one Library entry for that source
 * uniquely matches the stored series folder. The chapter ID -> path mapping
 * itself remains the exact chapter/folder link and is checked again by the
 * dry-run matcher against the physical folder.
 */
internal fun resolveSupplementalDownloadPathIndexCandidates(
    snapshot: DownloadPathIndexSnapshot,
    resolution: DownloadPathIndexCandidateSet,
    sourceNames: Map<String, String>,
    libraryEntries: List<LibraryEntry>,
): Map<String, DownloadRecoveryCandidate> {
    val candidates = linkedMapOf<String, DownloadRecoveryCandidate>()

    resolution.diagnosticsByChapterId.forEach { (chapterId, diagnostic) ->
        if (diagnostic.issue != DownloadPathIndexResolutionIssue.SOURCE_OWNER_MISSING &&
            diagnostic.issue != DownloadPathIndexResolutionIssue.SERIES_OWNER_MISSING
        ) return@forEach

        val storedPath = snapshot.chapters[chapterId] ?: return@forEach
        if (!isSafeStoredChapterPath(storedPath)) return@forEach
        val segments = storedPath.split('/')
        if (segments.size != 3) return@forEach

        val markerSourceId = tachiyomiSourceIdFromChapterId(chapterId) ?: return@forEach
        val sourceId = when (diagnostic.issue) {
            DownloadPathIndexResolutionIssue.SOURCE_OWNER_MISSING -> {
                // Do not overwrite or reinterpret a source ID already mapped
                // to a different folder.
                if (snapshot.sources.containsKey(markerSourceId)) return@forEach
                val persistedName = sourceNames[markerSourceId]
                    ?.takeIf { it.isNotBlank() }
                    ?: return@forEach
                val desired = DownloadPathNaming.clean(persistedName, markerSourceId)
                if (!legacyDownloadFolderMatches(segments[0], desired, markerSourceId)) {
                    return@forEach
                }
                markerSourceId
            }
            DownloadPathIndexResolutionIssue.SERIES_OWNER_MISSING -> {
                val resolvedSourceId = diagnostic.sourceId ?: return@forEach
                if (resolvedSourceId != markerSourceId) return@forEach
                // The original resolver reached this diagnostic only after
                // finding exactly one source owner for this folder.
                if (snapshot.sources[resolvedSourceId] != segments[0]) return@forEach
                resolvedSourceId
            }
            else -> return@forEach
        }

        val matchingLibraryEntries = libraryEntries.asSequence()
            .filter { entry ->
                entry.sourceId == sourceId &&
                    entry.seriesId.isNotBlank() &&
                    entry.title.isNotBlank()
            }
            .filter { entry ->
                val desired = DownloadPathNaming.clean(entry.title, "Unknown series")
                legacyDownloadFolderMatches(
                    segments[1],
                    desired,
                    "$sourceId|${entry.seriesId}",
                )
            }
            .distinctBy { it.seriesId }
            .toList()

        // A title that maps to zero or multiple saved series is not an owner.
        val libraryEntry = matchingLibraryEntries.singleOrNull() ?: return@forEach
        val seriesKey = "$sourceId|${libraryEntry.seriesId}"

        // A stale mapping for this exact series ID is a conflict, not a missing
        // mapping that supplemental evidence may replace.
        if (snapshot.series.containsKey(seriesKey)) return@forEach

        val persistedSourceName = sourceNames[sourceId]?.takeIf { it.isNotBlank() }
        val candidateSourceNames = when (diagnostic.issue) {
            DownloadPathIndexResolutionIssue.SOURCE_OWNER_MISSING ->
                setOfNotNull(persistedSourceName)
            DownloadPathIndexResolutionIssue.SERIES_OWNER_MISSING ->
                setOf(segments[0]) + setOfNotNull(persistedSourceName)
            else -> emptySet()
        }
        if (candidateSourceNames.isEmpty()) return@forEach

        candidates[chapterId] = DownloadRecoveryCandidate(
            sourceId = sourceId,
            seriesId = libraryEntry.seriesId,
            chapterId = chapterId,
            sourceNames = candidateSourceNames,
            seriesTitles = setOf(libraryEntry.title),
            chapterNames = setOf(segments[2]),
            evidenceSources = buildSet {
                add("supplemental owner evidence")
                add("download_paths.json chapter mapping")
                add("chapter marker source ID")
                add("Library series identity")
                if (diagnostic.issue == DownloadPathIndexResolutionIssue.SOURCE_OWNER_MISSING) {
                    add("persisted SourceNames")
                } else {
                    add("download_paths.json source mapping")
                }
            },
        )
    }

    return candidates
}
