package com.mangareader.app

/**
 * Resolve missing path-index owner links from independent, persisted identity
 * evidence. This is deliberately limited to missing owners: malformed paths and
 * ambiguous source/series owners remain unresolved.
 *
 * Chapter IDs are source-local in this app, but TachiyomiModelMapper encodes
 * its numeric source ID in the marker as "<numeric-id>:<chapter-url>". That
 * prefix is used only when persisted SourceNames independently corroborates it.
 *
 * For a missing source owner, exactly one persisted SourceNames entry must
 * match the stored source folder using the app's owner-derived suffix rule.
 * For a missing series owner, the path index must already resolve exactly one
 * source owner. In both cases exactly one Library entry for that source must
 * match the stored series folder, or a strict source-qualified URL relationship
 * independently identifies exactly one saved series.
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

        val sourceId = when (diagnostic.issue) {
            DownloadPathIndexResolutionIssue.SOURCE_OWNER_MISSING -> {
                val markerIdentity = parseTachiyomiChapterMarkerIdentity(chapterId)
                if (markerIdentity != null) {
                    val persistedName = sourceNames[markerIdentity.sourceId]?.takeIf { it.isNotBlank() } ?: return@forEach
                    if (!legacyDownloadFolderMatches(segments[0], DownloadPathNaming.clean(persistedName, markerIdentity.sourceId), markerIdentity.sourceId)) return@forEach
                    if (snapshot.sources.containsKey(markerIdentity.sourceId)) return@forEach
                    markerIdentity.sourceId
                } else {
                    if (hasNumericTachiyomiMarkerPrefix(chapterId)) return@forEach
                    val matchingSourceIds = sourceNames.filter { (id, name) ->
                        id.isNotBlank() && name.isNotBlank() &&
                            legacyDownloadFolderMatches(
                                segments[0],
                                DownloadPathNaming.clean(name, id),
                                id,
                            )
                    }.keys.distinct()
                    val matched = matchingSourceIds.singleOrNull() ?: return@forEach
                    if (snapshot.sources.containsKey(matched)) return@forEach
                    matched
                }
            }
            DownloadPathIndexResolutionIssue.SERIES_OWNER_MISSING -> {
                val resolvedSourceId = diagnostic.sourceId ?: return@forEach
                // A marker source prefix, when present, must agree with the
                // uniquely resolved path-index source owner.
                val markerIdentity = parseTachiyomiChapterMarkerIdentity(chapterId)
                if (markerIdentity != null && markerIdentity.sourceId != resolvedSourceId) return@forEach
                if (hasNumericTachiyomiMarkerPrefix(chapterId) && markerIdentity == null) return@forEach
                if (snapshot.sources[resolvedSourceId] != segments[0]) return@forEach
                resolvedSourceId
            }
            else -> return@forEach
        }

        val sourceLibraryEntries = libraryEntries.filter {
            it.sourceId == sourceId && it.seriesId.isNotBlank() && it.title.isNotBlank()
        }.distinctBy { it.seriesId }
        val markerIdentity = parseTachiyomiChapterMarkerIdentity(chapterId)
        val urlMatchedEntries = markerIdentity?.let { identity ->
            sourceLibraryEntries.filter { entry -> tachiyomiSeriesUrlRelation(identity, entry.seriesId) != null }
        }.orEmpty()
        val matchingLibraryEntries = if (urlMatchedEntries.isNotEmpty()) urlMatchedEntries else {
            sourceLibraryEntries.filter { entry ->
                val desired = DownloadPathNaming.clean(entry.title, "Unknown series")
                legacyDownloadFolderMatches(segments[1], desired, "$sourceId|${entry.seriesId}")
            }
        }

        // A title that maps to zero or multiple saved series is not an owner.
        val libraryEntry = matchingLibraryEntries.singleOrNull() ?: return@forEach
        val seriesKey = "$sourceId|${libraryEntry.seriesId}"

        // A stale mapping for this exact series ID is a conflict, not a missing
        // mapping that supplemental evidence may replace.
        if (snapshot.series.containsKey(seriesKey)) return@forEach

        val candidateSourceNames = when (diagnostic.issue) {
            DownloadPathIndexResolutionIssue.SOURCE_OWNER_MISSING ->
                setOfNotNull(sourceNames[sourceId]?.takeIf { it.isNotBlank() })
            DownloadPathIndexResolutionIssue.SERIES_OWNER_MISSING ->
                setOf(segments[0]) + setOfNotNull(sourceNames[sourceId]?.takeIf { it.isNotBlank() })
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
                add("persisted SourceNames")
                add("source-qualified Library series identity")
                if (markerIdentity != null) add("Tachiyomi chapter marker source and URL identity")
                if (diagnostic.issue == DownloadPathIndexResolutionIssue.SERIES_OWNER_MISSING) {
                    add("download_paths.json source mapping")
                }
            },
        )
    }

    return candidates
}
