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
 * current persisted SourceNames, Library and chapter-marker snapshot.
 * This function never selects an ambiguous owner or mutates persistent data.
 */
internal fun diagnoseUnresolvedDownloadPathIndexOwners(
    snapshot: DownloadPathIndexSnapshot,
    resolution: DownloadPathIndexCandidateSet,
    sourceNames: Map<String, String>,
    libraryEntries: List<LibraryEntry>,
): Map<String, DownloadRecoveryUnresolvedDiagnostic> {
    val result = linkedMapOf<String, DownloadRecoveryUnresolvedDiagnostic>()

    for ((chapterId, pathDiagnostic) in resolution.diagnosticsByChapterId) {
        if (pathDiagnostic.issue != DownloadPathIndexResolutionIssue.SOURCE_OWNER_MISSING &&
            pathDiagnostic.issue != DownloadPathIndexResolutionIssue.SERIES_OWNER_MISSING
        ) continue

        val storedPath = snapshot.chapters[chapterId]
        if (storedPath == null || !isSafeStoredChapterPath(storedPath)) {
            result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                DownloadRecoveryUnresolvedReason.INSUFFICIENT_PATH_EVIDENCE,
                pathDiagnostic.sourceFolder.orEmpty(),
                pathDiagnostic.seriesFolder.orEmpty(),
                evidence = "The stored chapter path is unavailable or unsafe.",
            )
            continue
        }

        val segments = storedPath.split('/')
        if (segments.size != 3) {
            result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                DownloadRecoveryUnresolvedReason.INSUFFICIENT_PATH_EVIDENCE,
                segments.getOrElse(0) { "" },
                segments.getOrElse(1) { "" },
                evidence = "The stored chapter path does not contain exactly three segments.",
            )
            continue
        }

        val sourceFolder = segments[0]
        val seriesFolder = segments[1]
        val markerIdentity = parseTachiyomiChapterMarkerIdentity(chapterId)

        val sourceId = when (pathDiagnostic.issue) {
            DownloadPathIndexResolutionIssue.SOURCE_OWNER_MISSING -> {
                if (markerIdentity != null) {
                    val persistedName = sourceNames[markerIdentity.sourceId]
                        ?.takeIf { it.isNotBlank() }
                    if (persistedName == null) {
                        result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                            DownloadRecoveryUnresolvedReason.SOURCE_NAME_NOT_RECORDED,
                            sourceFolder,
                            seriesFolder,
                            matchingSourceIds = listOf(markerIdentity.sourceId),
                            evidence = "The marker contains a numeric Tachiyomi source ID, but no persisted SourceNames entry exists for it.",
                        )
                        continue
                    }
                    if (!legacyDownloadFolderMatches(
                            sourceFolder,
                            DownloadPathNaming.clean(persistedName, markerIdentity.sourceId),
                            markerIdentity.sourceId,
                        )
                    ) {
                        result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                            DownloadRecoveryUnresolvedReason.SOURCE_NAME_DOES_NOT_MATCH_FOLDER,
                            sourceFolder,
                            seriesFolder,
                            matchingSourceIds = listOf(markerIdentity.sourceId),
                            evidence = "The marker source ID has a persisted name, but that name does not corroborate the stored source folder.",
                        )
                        continue
                    }
                    val existingFolder = snapshot.sources[markerIdentity.sourceId]
                    if (existingFolder != null) {
                        result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                            DownloadRecoveryUnresolvedReason.SOURCE_ID_ALREADY_MAPPED_ELSEWHERE,
                            sourceFolder,
                            seriesFolder,
                            matchingSourceIds = listOf(markerIdentity.sourceId),
                            evidence = "The marker source ID is already mapped to '$existingFolder'.",
                        )
                        continue
                    }
                    markerIdentity.sourceId
                } else {
                    if (hasNumericTachiyomiMarkerPrefix(chapterId)) {
                        result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                            DownloadRecoveryUnresolvedReason.INSUFFICIENT_PATH_EVIDENCE,
                            sourceFolder,
                            seriesFolder,
                            evidence = "The marker has a numeric Tachiyomi prefix but its URL is malformed or unsupported.",
                        )
                        continue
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
                                sourceFolder,
                                seriesFolder,
                                evidence = "No nonblank persisted SourceNames entries are available.",
                            )
                            continue
                        }
                        matchingIds.isEmpty() -> {
                            result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                                DownloadRecoveryUnresolvedReason.SOURCE_NAME_DOES_NOT_MATCH_FOLDER,
                                sourceFolder,
                                seriesFolder,
                                evidence = "Persisted source names exist, but none matches the stored source folder under the download naming policy.",
                            )
                            continue
                        }
                        matchingIds.size > 1 -> {
                            result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                                DownloadRecoveryUnresolvedReason.SOURCE_NAME_AMBIGUOUS,
                                sourceFolder,
                                seriesFolder,
                                matchingSourceIds = matchingIds,
                                evidence = "More than one persisted source ID maps to this folder name.",
                            )
                            continue
                        }
                        else -> {
                            val matched = matchingIds.single()
                            val existingFolder = snapshot.sources[matched]
                            if (existingFolder != null) {
                                result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                                    DownloadRecoveryUnresolvedReason.SOURCE_ID_ALREADY_MAPPED_ELSEWHERE,
                                    sourceFolder,
                                    seriesFolder,
                                    matchingSourceIds = matchingIds,
                                    evidence = "The uniquely matching source ID is already mapped to '$existingFolder'.",
                                )
                                continue
                            }
                            matched
                        }
                    }
                }
            }

            DownloadPathIndexResolutionIssue.SERIES_OWNER_MISSING -> {
                val resolvedSourceId = pathDiagnostic.sourceId
                if (resolvedSourceId == null) {
                    result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                        DownloadRecoveryUnresolvedReason.INSUFFICIENT_PATH_EVIDENCE,
                        sourceFolder,
                        seriesFolder,
                        evidence = "The path-index diagnostic does not contain a uniquely resolved source ID.",
                    )
                    continue
                }
                if (markerIdentity != null && markerIdentity.sourceId != resolvedSourceId) {
                    result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                        DownloadRecoveryUnresolvedReason.INSUFFICIENT_PATH_EVIDENCE,
                        sourceFolder,
                        seriesFolder,
                        matchingSourceIds = listOf(resolvedSourceId, markerIdentity.sourceId).sorted(),
                        evidence = "The chapter marker source ID conflicts with the uniquely resolved path-index source ID.",
                    )
                    continue
                }
                resolvedSourceId
            }

            else -> continue
        }

        val sourceSeries = libraryEntries.filter {
            it.sourceId == sourceId && it.seriesId.isNotBlank() && it.title.isNotBlank()
        }.distinctBy { it.seriesId }

        if (sourceSeries.isEmpty()) {
            result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                DownloadRecoveryUnresolvedReason.LIBRARY_HAS_NO_SERIES_FOR_SOURCE,
                sourceFolder,
                seriesFolder,
                matchingSourceIds = listOf(sourceId),
                evidence = "No nonblank Library series entry is stored for this source ID.",
            )
            continue
        }

        val urlMatchedSeries = markerIdentity?.let { identity ->
            sourceSeries.filter { entry ->
                tachiyomiSeriesUrlRelation(identity, entry.seriesId) != null
            }
        }.orEmpty().distinctBy { it.seriesId }

        if (urlMatchedSeries.size > 1) {
            result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                DownloadRecoveryUnresolvedReason.LIBRARY_SERIES_URL_AMBIGUOUS,
                sourceFolder,
                seriesFolder,
                matchingSourceIds = listOf(sourceId),
                matchingSeriesIds = urlMatchedSeries.map { it.seriesId }.sorted(),
                evidence = "The chapter marker URL is a valid relationship to multiple source-qualified Library series IDs.",
            )
            continue
        }

        val matchingSeries = if (urlMatchedSeries.size == 1) {
            urlMatchedSeries
        } else {
            sourceSeries.filter { entry ->
                legacyDownloadFolderMatches(
                    seriesFolder,
                    DownloadPathNaming.clean(entry.title, "Unknown series"),
                    "$sourceId|${entry.seriesId}",
                )
            }.distinctBy { it.seriesId }.sortedBy { it.seriesId }
        }

        when {
            matchingSeries.isEmpty() -> result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                DownloadRecoveryUnresolvedReason.LIBRARY_SERIES_TITLE_NOT_MATCHED,
                sourceFolder,
                seriesFolder,
                matchingSourceIds = listOf(sourceId),
                evidence = "Library contains ${sourceSeries.size} series for this source, but neither marker URL identity nor a sanitized title matches the stored series folder.",
            )
            matchingSeries.size > 1 -> result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                DownloadRecoveryUnresolvedReason.LIBRARY_SERIES_TITLE_AMBIGUOUS,
                sourceFolder,
                seriesFolder,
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
                        sourceFolder,
                        seriesFolder,
                        matchingSourceIds = listOf(sourceId),
                        matchingSeriesIds = listOf(entry.seriesId),
                        evidence = "The matching Library series ID is already mapped to '$existingFolder'.",
                    )
                } else {
                    result[chapterId] = DownloadRecoveryUnresolvedDiagnostic(
                        DownloadRecoveryUnresolvedReason.SUPPLEMENTAL_MATCH_NOT_PRODUCED,
                        sourceFolder,
                        seriesFolder,
                        matchingSourceIds = listOf(sourceId),
                        matchingSeriesIds = listOf(entry.seriesId),
                        evidence = "A unique source and Library series candidate exists, but the supplemental resolver did not produce a candidate. Review its matching and folder-name evidence.",
                    )
                }
            }
        }
    }

    return result
}
