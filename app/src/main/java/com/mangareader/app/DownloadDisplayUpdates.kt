package com.mangareader.app

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** A gap or an unknown change requires a new full refresh, never a guessed delta. */
internal class DownloadIndexChanges(private val maxEvents: Int = 128) {
    private val revisions = MutableStateFlow(0L)
    val flow = revisions.asStateFlow()
    val revision: Long get() = revisions.value
    private val events = ArrayDeque<Pair<Long, Set<String>>>()
    private var earliest = 0L

    @Synchronized
    fun advance(chapterIds: Set<String>?) {
        val next = revision + 1
        if (chapterIds == null) {
            events.clear()
            earliest = next
        } else {
            events.addLast(next to chapterIds.toSet())
            if (events.size > maxEvents) earliest = events.removeFirst().first
        }
        revisions.value = next
    }

    @Synchronized
    fun targets(from: Long, to: Long): Set<String>? {
        if (to != revision || from !in earliest..to) return null
        return events.asSequence().filter { it.first > from }.flatMap { it.second.asSequence() }.toSet()
    }
}

/** In-process display data only. No page access or authorization is cached here. */
internal class DownloadDisplayRows private constructor(
    val items: List<DownloadedSeries>,
    private val chapters: Map<String, Chapter>,
    private val unverified: Set<String>,
) {
    private data class Chapter(val record: DownloadIndexRecord, val evidence: IndexedChapterInspection)
    val unverifiedCount: Int get() = unverified.size

    fun update(
        targets: Set<String>,
        records: List<DownloadIndexRecord>,
        inspect: (String) -> IndexedChapterInspection,
    ): DownloadDisplayRows {
        if (targets.isEmpty()) return this
        val changed = displayRecords(records.asSequence().filter { it.chapterId in targets })
        val next = chapters.toMutableMap()
        val affected = mutableSetOf<Pair<String, String>>()
        for (id in targets) {
            next.remove(id)?.record?.let { affected += it.seriesKey() }
            val record = changed[id] ?: continue
            val evidence = inspect(id)
            if (evidence.complete) {
                next[id] = Chapter(record, evidence)
                affected += record.seriesKey()
            }
        }
        val groups = affected.associateWith { linkedSetOf<String>() }
        // Keep the order of existing chapters. New chapters append to the same source/series.
        for (item in items) {
            val key = item.sourceId to item.seriesId
            val group = groups[key] ?: continue
            item.chapters.filter { next[it.chapterId]?.record?.seriesKey() == key }
                .forEach { group += it.chapterId }
        }
        for (id in targets) next[id]?.record?.let { groups.getValue(it.seriesKey()).add(id) }
        val replacements = groups.mapNotNull { (key, ids) ->
            groupDownloadedRecordsWithEvidence(ids.map { next.getValue(it).record }) { next.getValue(it).evidence }
                .singleOrNull()?.let { key to it }
        }.toMap(linkedMapOf())
        val updated = items.mapNotNull { item ->
            val key = item.sourceId to item.seriesId
            if (key in affected) replacements.remove(key) else item
        } + replacements.values
        return DownloadDisplayRows(
            updated.sortedByDescending { it.sizeBytes }, next,
            (unverified - targets) + changed.keys.filterNot { it in next },
        )
    }

    companion object {
        fun fromAudit(
            items: List<DownloadedSeries>,
            records: List<DownloadIndexRecord>,
            measuredBytes: (String) -> Long?,
        ): DownloadDisplayRows? {
            val indexed = displayRecords(records.asSequence())
            val chapters = mutableMapOf<String, Chapter>()
            for (item in items) for (chapter in item.chapters) {
                val id = chapter.chapterId
                val record = indexed[id] ?: return null
                if (record.seriesKey() != (item.sourceId to item.seriesId)) return null
                val bytes = measuredBytes(id) ?: return null
                chapters[id] = Chapter(record, IndexedChapterInspection(true, bytes, chapter.pageCount))
            }
            return DownloadDisplayRows(items, chapters, indexed.keys - chapters.keys)
        }

        private fun displayRecords(records: Sequence<DownloadIndexRecord>) = records
            .filter { it.chapterId.isNotBlank() && it.sourceId.isNotBlank() && it.seriesId.isNotBlank() }
            .distinctBy { it.chapterId }
            .associateBy { it.chapterId }

        private fun DownloadIndexRecord.seriesKey() = sourceId to seriesId
    }
}
