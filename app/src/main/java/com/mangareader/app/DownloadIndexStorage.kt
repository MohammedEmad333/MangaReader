package com.mangareader.app

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

internal data class DownloadIndexRecord(
    val chapterId: String,
    val chapterName: String,
    val sourceId: String,
    val seriesId: String,
    val title: String,
    val cover: String,
)

internal object DownloadIndexStorage {
    private const val FILE = "downloads_index.json"

    private fun file(context: Context): File =
        File(context.applicationContext.filesDir, FILE)

    @Synchronized
    fun read(context: Context): List<DownloadIndexRecord> =
        runCatching { readRecords(context) }.getOrDefault(emptyList())

    /** A scan must report a damaged index rather than presenting a false empty list. */
    @Synchronized
    fun readForRecovery(context: Context): List<DownloadIndexRecord> = readRecords(context)

    // Mutations must not confuse a failed read with an empty index.
    private fun readRecords(context: Context): List<DownloadIndexRecord> {
        val target = file(context)
        if (!target.exists() && !File(target.path + ".bak").exists()) return emptyList()

        val arr = JSONArray(
            AtomicFile(target).openRead().bufferedReader(Charsets.UTF_8).use { it.readText() }
        )
        return (0 until arr.length()).map { index ->
            val obj = arr.getJSONObject(index)
            DownloadIndexRecord(
                chapterId = obj.getString("chapterId"),
                chapterName = obj.optString("chapterName"),
                sourceId = obj.optString("sourceId"),
                seriesId = obj.optString("seriesId"),
                title = obj.optString("title"),
                cover = obj.optString("cover"),
            )
        }
    }

    /** One read-modify-write transaction, shared by recovery and queue updates. */
    @Synchronized
    fun update(
        context: Context,
        transform: (List<DownloadIndexRecord>) -> List<DownloadIndexRecord>,
    ): Boolean = runCatching {
        val before = readRecords(context)
        val after = transform(before)
        if (after != before) writeRecords(context, after)
    }.isSuccess

    @Synchronized
    fun write(
        context: Context,
        records: List<DownloadIndexRecord>,
    ) {
        runCatching { writeRecords(context, records) }
    }

    private fun writeRecords(context: Context, records: List<DownloadIndexRecord>) {
        val arr = JSONArray()
        records.forEach { record ->
            arr.put(
                JSONObject().apply {
                    put("chapterId", record.chapterId)
                    put("chapterName", record.chapterName)
                    put("sourceId", record.sourceId)
                    put("seriesId", record.seriesId)
                    put("title", record.title)
                    put("cover", record.cover)
                },
            )
        }
        writeAtomic(file(context), arr.toString().toByteArray(Charsets.UTF_8))
    }

    // The reviewed writer uses the same monitor and AtomicFile writer as queue updates.
    // Do not openRead() here: it can rename/delete AtomicFile sidecars during preview.
    @Synchronized
    fun reviewedTransaction(context: Context, operation: (File) -> Unit) = operation(file(context))

    fun writeAtomic(target: File, bytes: ByteArray) {
        val atomic = AtomicFile(target)
        val output = atomic.startWrite()
        try {
            output.write(bytes)
            atomic.finishWrite(output)
        } catch (error: Exception) {
            atomic.failWrite(output)
            throw error
        }
    }

}

/** Recovery adds evidence; an unreadable or missing folder is not a deletion. */
internal fun mergeRecoveredDownloadRecords(
    stored: List<DownloadIndexRecord>,
    recovered: List<DownloadIndexRecord>,
): List<DownloadIndexRecord> {
    val merged = linkedMapOf<String, DownloadIndexRecord>()
    stored.forEach { record ->
        val previous = merged[record.chapterId]
        if (previous == null || previous.sourceId.isBlank() || previous.seriesId.isBlank()) {
            merged[record.chapterId] = record
        }
    }
    recovered.forEach { record ->
        val previous = merged[record.chapterId]
        if (record.chapterId.isNotBlank() && record.sourceId.isNotBlank() &&
            record.seriesId.isNotBlank() &&
            (previous == null || previous.sourceId.isBlank() || previous.seriesId.isBlank())
        ) {
            merged[record.chapterId] = record
        }
    }
    return merged.values.toList()
}

/** Report unknown availability without presenting unverified rows as playable. */
internal fun unverifiedDownloadRecordCount(
    records: List<DownloadIndexRecord>,
    verified: List<DownloadedSeries>,
): Int {
    val ids = verified.flatMap { series -> series.chapters.map { it.chapterId } }.toSet()
    return records.asSequence()
        .filter { it.chapterId.isNotBlank() && it.sourceId.isNotBlank() && it.seriesId.isNotBlank() }
        .map { it.chapterId }
        .distinct()
        .count { it !in ids }
}
