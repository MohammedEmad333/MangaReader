package com.mangareader.app

/** Only complete, unambiguously owned local chapters should appear offline. */
internal fun verifiedIndexedDownloadRecords(
    records: List<DownloadIndexRecord>,
    isComplete: (String) -> Boolean,
): List<DownloadIndexRecord> = records.filter { record ->
    record.chapterId.isNotBlank() && record.sourceId.isNotBlank() &&
        record.seriesId.isNotBlank() && isComplete(record.chapterId)
}

/** Never aggregate downloads from different extensions under the same series ID. */
internal fun groupDownloadedRecords(
    records: List<DownloadIndexRecord>,
    sizeOf: (String) -> Long,
): List<DownloadedSeries> = groupDownloadedRecordsWithEvidence(records) { id ->
    IndexedChapterInspection(true, sizeOf(id))
}

internal fun groupDownloadedRecordsWithEvidence(
    records: List<DownloadIndexRecord>,
    inspectionOf: (String) -> IndexedChapterInspection,
): List<DownloadedSeries> = records
    .groupBy { it.sourceId to it.seriesId }
    .map { (identity, sameSeries) ->
        val first = sameSeries.first()
        val chapters = sameSeries.map { record ->
            val inspection = inspectionOf(record.chapterId)
            DownloadedChapter(record.chapterId, record.chapterName, inspection.pageCount, inspection.bytes)
        }
        DownloadedSeries(
            sourceId = identity.first,
            seriesId = identity.second,
            title = first.title.ifBlank { "Unknown series" },
            cover = sameSeries.firstOrNull { it.cover.isNotBlank() }?.cover ?: "",
            chapters = chapters,
            sizeBytes = chapters.sumOf { it.sizeBytes ?: 0L },
        )
    }
    .sortedByDescending { it.sizeBytes }

/** Legacy series-only covers remain untouched; new covers are source-qualified. */
internal fun downloadCoverCacheKey(sourceId: String, seriesId: String): String =
    offlineKey("${sourceId.length}:$sourceId${seriesId.length}:$seriesId")
