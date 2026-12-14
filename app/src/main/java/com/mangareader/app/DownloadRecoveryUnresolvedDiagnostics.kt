package com.mangareader.app

internal enum class DownloadRecoveryUnresolvedReason(val label: String) {
    SOURCE_NAME_NOT_RECORDED("Source name is not recorded"),
    SOURCE_NAME_DOES_NOT_MATCH_FOLDER("Recorded source name does not match folder"),
    SOURCE_NAME_AMBIGUOUS("Multiple source names match folder"),
    SOURCE_ID_ALREADY_MAPPED_ELSEWHERE("Matching source ID is already mapped to another folder"),
    LIBRARY_HAS_NO_SERIES_FOR_SOURCE("Library has no series for the source"),
    LIBRARY_SERIES_TITLE_NOT_MATCHED("No Library series title matches folder"),
    LIBRARY_SERIES_TITLE_AMBIGUOUS("Multiple Library series titles match folder"),
    LIBRARY_SERIES_URL_AMBIGUOUS("Multiple Library series URLs match chapter marker"),
    SERIES_ID_ALREADY_MAPPED("Matching series ID is already mapped"),
    SUPPLEMENTAL_MATCH_NOT_PRODUCED("Unique supplemental metadata match did not produce a candidate"),
    INSUFFICIENT_PATH_EVIDENCE("Path evidence is insufficient"),
}

internal data class DownloadRecoveryUnresolvedDiagnostic(
    val reason: DownloadRecoveryUnresolvedReason,
    val sourceFolder: String,
    val seriesFolder: String,
    val matchingSourceIds: List<String> = emptyList(),
    val matchingSeriesIds: List<String> = emptyList(),
    val evidence: String,
) {
    fun describe(): String = buildString {
        append(reason.label)
        append(": ")
        append(evidence)
        if (matchingSourceIds.isNotEmpty()) {
            append(" Matching source IDs: ")
            append(matchingSourceIds.sorted().joinToString())
            append('.')
        }
        if (matchingSeriesIds.isNotEmpty()) {
            append(" Matching series IDs: ")
            append(matchingSeriesIds.sorted().joinToString())
            append('.')
        }
    }
}

/**
 * Explain why each missing-owner mapping cannot be supplemented using the
 * current persisted SourceNames and Library snapshot. This function does not
 * choose an owner, mutate indexes, or create recovery candidates.
 */
internal fun diagnoseUnresolvedDownloadPathIndexOwners(
    snapshot: DownloadPathIndexSnapshot,
    resolution: DownloadPathIndexCandidateSet,
    sourceNames: Map<String, String>,
    libraryEntries: List<LibraryEntry>,
): Map<String, DownloadRecoveryUnresolvedDiagnostic> {
    val result = linkedMapOf<String, DownloadRecoveryUnresolvedDiagnostic>()

    resolution.diagnosticsByChapterId.forEach { (chapterId, diagnostic) ->
        if (diagnostic.issue != DownloadPathIndexResolutionIssue.SOURCE_OWNER_MISSING &&
            diagnostic.issue != DownloadPathIndexResolutionIssue.SERIES_OWNER_MISSING
        ) return@forEach

        val path = snapshot.chapters[chapterId]
        if (path == null || !isSafeStoredChapterPath(path)) {
            result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                DownloadRecoveryUnresolvedReason.INSUFFICIENT_PATH_EVIDENCE,
                diagnostic.sourceFolder.orEmpty(),
                diagnostic.seriesFolder.orEmpty(),
                evidence = "The stored chapter path is unavailable or unsafe.",
            )
            return@forEach
        }
        val segments = path.split('/')
        if (segments.size != 3) {
            result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                DownloadRecoveryUnresolvedReason.INSUFFICIENT_PATH_EVIDENCE,
                segments.getOrElse(0) { "" },
                segments.getOrElse(1) { "" },
                evidence = "The stored chapter path does not contain exactly three segments.",
            )
            return@forEach
        }
        val sourceFolder = segments[0]
        val seriesFolder = segments[1]

        val markerIdentity = parseTachiyomiChapterMarkerIdentity(chapterId)
        val sourceId = when (diagnostic.issue) {
            DownloadPathIndexResolutionIssue.SOURCE_OWNER_MISSING -> {
                if (markerIdentity != null) {
                    val persistedName = sourceNames[markerIdentity.sourceId]?.takeIf { it.isNotBlank() }
                    if (persistedName == null || !legacyDownloadFolderMatches(
                            sourceFolder,
                            DownloadPathNaming.clean(persistedName, markerIdentity.sourceId),
                            markerIdentity.sourceId,
                        )
                    ) {
                        result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                            DownloadRecoveryUnresolvedReason.SOURCE_NAME_DOES_NOT_MATCH_FOLDER,
                            sourceFolder, seriesFolder,
                            matchingSourceIds = listOf(markerIdentity.sourceId),
                            evidence = "The numeric Tachiyomi source ID is present in the marker, but its persisted source name does not corroborate this folder.",
                        )
                        return@forEach
                    }
                    if (snapshot.sources.containsKey(markerIdentity.sourceId)) {
                        result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                            DownloadRecoveryUnresolvedReason.SOURCE_ID_ALREADY_MAPPED_ELSEWHERE,
                            sourceFolder, seriesFolder,
                            matchingSourceIds = listOf(markerIdentity.sourceId),
                            evidence = "The marker source ID is already present in the source map, so the missing-owner diagnosis conflicts with the current snapshot.",
                        )
                        return@forEach
                    }
                    markerIdentity.sourceId
                } else {
                    if (hasNumericTachiyomiMarkerPrefix(chapterId)) {
                        result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                            DownloadRecoveryUnresolvedReason.INSUFFICIENT_PATH_EVIDENCE,
                            sourceFolder, seriesFolder,
                            evidence = "The marker has a numeric Tachiyomi prefix but its URL is malformed or unsupported.",
                        )
                        return@forEach
                    }
                val matchingIds = sourceNames.asSequence()
                    .filter { (id, name) -> id.isNotBlank() && name.isNotBlank() }
                    .filter { (id, name) ->
                        legacyDownloadFolderMatches(
                            sourceFolder,
                            DownloadPathNaming.clean(name, id),
                            id,
                        )
                    }
                    .map { it.key }
                    .distinct()
                    .sorted()
                    .toList()

                when {
                    matchingIds.isEmpty() && sourceNames.values.none { it.isNotBlank() } -> {
                        result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                            DownloadRecoveryUnresolvedReason.SOURCE_NAME_NOT_RECORDED,
                            sourceFolder, seriesFolder,
                            evidence = "No nonblank persisted SourceNames entries are available.",
                        )
                        return@forEach
                    }
                    matchingIds.isEmpty() -> {
                        result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                            DownloadRecoveryUnresolvedReason.SOURCE_NAME_DOES_NOT_MATCH_FOLDER,
                            sourceFolder, seriesFolder,
                            evidence = "Persisted source names exist, but none matches the stored source folder under the download naming policy.",
                        )
                        return@forEach
                    }
                    matchingIds.size > 1 -> {
                        result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                            DownloadRecoveryUnresolvedReason.SOURCE_NAME_AMBIGUOUS,
                            sourceFolder, seriesFolder,
                            matchingSourceIds = matchingIds,
                            evidence = "More than one persisted source ID maps to this folder name.",
                        )
                        return@forEach
                    }
                    else -> {
                        val matched = matchingIds.single()
                        val existingFolder = snapshot.sources[matched]
                        if (existingFolder != null) {
                            result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                                DownloadRecoveryUnresolvedReason.SOURCE_ID_ALREADY_MAPPED_ELSEWHERE,
                                sourceFolder, seriesFolder,
                                matchingSourceIds = matchingIds,
                                evidence = "The uniquely matching source ID is already mapped to '$existingFolder'.",
                            )
                            return@forEach
                        }
                        matched
                    }
                    }
                }
            }
            DownloadPathIndexResolutionIssue.SERIES_OWNER_MISSING -> {
                diagnostic.sourceId ?: run {
                    result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                        DownloadRecoveryUnresolvedReason.INSUFFICIENT_PATH_EVIDENCE,
                        sourceFolder, seriesFolder,
                        evidence = "The diagnostic does not contain a uniquely resolved source ID.",
                    )
                    return@forEach
                }
            }
            else -> return@forEach
        }

        val sourceSeries = libraryEntries.filter {
            it.sourceId == sourceId && it.seriesId.isNotBlank() && it.title.isNotBlank()
        }
        if (sourceSeries.isEmpty()) {
            result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                DownloadRecoveryUnresolvedReason.LIBRARY_HAS_NO_SERIES_FOR_SOURCE,
                sourceFolder, seriesFolder,
                matchingSourceIds = listOf(sourceId),
                evidence = "No nonblank Library series entry is stored for this source ID.",
            )
            return@forEach
        }

        val urlMatchedSeries = markerIdentity?.let { identity ->
            sourceSeries.filter { entry ->
                tachiyomiSeriesUrlRelation(identity, entry.seriesId) != null
            }
        }.orEmpty()
        val matchingSeries = if (urlMatchedSeries.isNotEmpty()) urlMatchedSeries else {
            sourceSeries.filter { entry ->
                legacyDownloadFolderMatches(
                    seriesFolder,
                    DownloadPathNaming.clean(entry.title, "Unknown series"),
                    "$sourceId|${entry.seriesId}",
                )
            }
        }.distinctBy { it.seriesId }.sortedBy { it.seriesId }

        when {
            urlMatchedSeries.distinctBy { it.seriesId }.size > 1 -> result[chapterId] =
                DownloadRecoveryUnresolvedDiagnostic(
                    DownloadRecoveryUnresolvedReason.LIBRARY_SERIES_URL_AMBIGUOUS,
                    sourceFolder, seriesFolder,
                    matchingSourceIds = listOf(sourceId),
                    matchingSeriesIds = urlMatchedSeries.map { it.seriesId }.distinct().sorted(),
                    evidence = "The chapter marker URL is a valid relationship to multiple source-qualified Library series IDs.",
                )
            matchingSeries.isEmpty() -> result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                DownloadRecoveryUnresolvedReason.LIBRARY_SERIES_TITLE_NOT_MATCHED,
                sourceFolder, seriesFolder,
                matchingSourceIds = listOf(sourceId),
                evidence = "Library contains ${sourceSeries.size} series for this source, but no sanitized title matches the stored series folder.",
            )
            matchingSeries.size > 1 -> result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                DownloadRecoveryUnresolvedReason.LIBRARY_SERIES_TITLE_AMBIGUOUS,
                sourceFolder, seriesFolder,
                matchingSourceIds = listOf(sourceId),
                matchingSeriesIds = matchingSeries.map { it.seriesId },
                evidence = "Multiple source-qualified Library series titles match the stored folder.",
            )
            else -> {
                val entry = matchingSeries.single()
                val existingFolder = snapshot.series["$sourceId|${entry.seriesId}"]
                if (existingFolder != null) {
                    result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                        DownloadRecoveryUnresolvedReason.SERIES_ID_ALREADY_MAPPED,
                        sourceFolder, seriesFolder,
                        matchingSourceIds = listOf(sourceId),
                        matchingSeriesIds = listOf(entry.seriesId),
                        evidence = "The matching Library series ID is already mapped to '$existingFolder'.",
                    )
                } else {
                    result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                        DownloadRecoveryUnresolvedReason.SUPPLEMENTAL_MATCH_NOT_PRODUCED,
                        sourceFolder, seriesFolder,
                        matchingSourceIds = listOf(sourceId),
                        matchingSeriesIds = listOf(entry.seriesId),
                        evidence = "A unique source and Library series candidate exists, but the original supplemental resolver did not produce a candidate. Review its matching and folder-name evidence.",
                    )
                }
            }
        }
    }
    return result
}
