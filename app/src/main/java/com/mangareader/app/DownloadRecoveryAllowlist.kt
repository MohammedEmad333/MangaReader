package com.mangareader.app

import org.json.JSONArray
import org.json.JSONObject
import org.json.JSONTokener
import java.security.MessageDigest

internal data class ReviewedDownloadRow(
    val number: Int,
    val path: String,
    val relativePath: String,
    val chapterId: String,
    val sourceId: String,
    val seriesId: String,
)

internal data class ReviewedDownloadReport(
    val sha256: String,
    val approved: List<ReviewedDownloadRow>,
    val excludedPaths: Set<String>,
)

internal fun ByteArray.recoverySha256(): String =
    MessageDigest.getInstance("SHA-256").digest(this).joinToString("") { "%02x".format(it) }

/** The report is an allowlist, not evidence of current ownership or file integrity. */
internal fun parseReviewedDownloadReport(bytes: ByteArray, expectedSha: String): ReviewedDownloadReport {
    fun valid(condition: Boolean) = require(condition) { "The reviewed report is incomplete or has an unsupported format." }
    val hash = bytes.recoverySha256()
    require(hash.equals(expectedSha.trim(), ignoreCase = true)) { "The report SHA-256 does not match the reviewed copy." }
    val text = bytes.decodeToString(throwOnInvalidSequence = true)
    val lines = text.lineSequence().toList()
    valid(lines.firstOrNull() == "Yomu download recovery dry-run")
    val start = lines.indexOf("Detailed folder analysis")
    valid(start > 0)
    val end = lines.indexOf("A proposed match is diagnostic evidence only. This report does not apply recovery.")
    valid(end > start)
    val summary = lines.take(start)
    fun count(label: String): Int {
        val value = summary.singleOrNull { it.startsWith("$label: ") }?.substringAfter(": ")?.toIntOrNull()
        valid(value != null && value >= 0)
        return requireNotNull(value)
    }
    val approved = mutableListOf<ReviewedDownloadRow>()
    val excluded = mutableSetOf<String>()
    val paths = mutableSetOf<String>()
    val headers = Regex("([1-9][0-9]*)\\. (.+)")
    val dispositions = DownloadRecoveryDisposition.values().map { it.label }.toSet()
    val entries = lines.subList(start + 1, end).filter { it.isNotBlank() }
    var cursor = 0
    var number = 0
    while (cursor < entries.size) {
        val header = headers.matchEntire(entries[cursor++]) ?: error("Invalid report row header.")
        val disposition = header.groupValues[2]
        valid(header.groupValues[1].toIntOrNull() == ++number && disposition in dispositions)
        val fields = mutableMapOf<String, String>()
        while (cursor < entries.size && entries[cursor].startsWith("   ")) {
            val line = entries[cursor++].removePrefix("   ")
            valid(": " in line)
            val key = line.substringBefore(": ")
            valid(fields.put(key, line.substringAfter(": ")) == null)
        }
        fun field(key: String): String = fields[key]?.takeIf { value -> value.isNotBlank() && value.none { it.code < 32 } }
            ?: error("The reviewed report is missing a required field.")
        val path = field("Path")
        valid(path.startsWith('/') && paths.add(path))
        if (disposition != DownloadRecoveryDisposition.EXACT_MARKER_MATCH.label) {
            valid(disposition != DownloadRecoveryDisposition.EXACT_PATH_INDEX_MATCH.label &&
                disposition != DownloadRecoveryDisposition.UNIQUE_PATH_MATCH.label)
            excluded += path
            continue
        }
        val relative = field("Relative path")
        val chapter = field("Candidate chapter ID")
        valid(isSafeStoredChapterPath(relative) && path.endsWith("/$relative") && field("Marker ID") == chapter)
        approved += ReviewedDownloadRow(number, path, relative, chapter, field("Candidate source ID"), field("Candidate series ID"))
    }
    valid(number == count("Complete unlinked folders analyzed"))
    valid(approved.isNotEmpty() && approved.size == count("Potentially recoverable by exact evidence"))
    valid(excluded.size == count("Needs review / ambiguous"))
    valid(approved.map { it.chapterId }.toSet().size == approved.size &&
        approved.map { it.relativePath }.toSet().size == approved.size)
    return ReviewedDownloadReport(hash, approved, excluded)
}

// Keep original row objects, field types, order and unknown keys. Only the existing
// writer's six string fields may be added. Existing populated values are never replaced.
internal data class DownloadRecoveryEdit(val id: String, val before: String?, val after: String)
internal data class DownloadRecoveryPatch(val bytes: ByteArray, val edits: List<DownloadRecoveryEdit>, val alreadyLinked: Int)

internal fun recoveryIndexRows(bytes: ByteArray): List<JSONObject> {
    val reader = JSONTokener(bytes.decodeToString(throwOnInvalidSequence = true))
    val array = reader.nextValue() as? JSONArray ?: error("The downloads index is not an array.")
    check(reader.nextClean() == '\u0000') { "The downloads index has trailing data." }
    return (0 until array.length()).map { array.getJSONObject(it) }.also { rows ->
        check(rows.all { it.get("chapterId") is String && it.getString("chapterId").isNotBlank() } &&
            rows.map { it.getString("chapterId") }.toSet().size == rows.size) { "The index has invalid or duplicate chapter IDs." }
    }
}

private fun encodeRecoveryRows(rows: List<JSONObject>): ByteArray = JSONArray(rows).toString().encodeToByteArray()

internal fun planDownloadRecoveryPatch(before: ByteArray, records: List<DownloadIndexRecord>): DownloadRecoveryPatch {
    val rows = recoveryIndexRows(before).associateByTo(linkedMapOf()) { it.getString("chapterId") }
    val edits = mutableListOf<DownloadRecoveryEdit>()
    check(records.map { it.chapterId }.toSet().size == records.size)
    for (record in records) {
        val id = record.chapterId
        check(id.isNotBlank() && record.sourceId.isNotBlank() && record.seriesId.isNotBlank())
        val old = rows[id]
        fun present(key: String): String = if (old == null || !old.has(key)) "" else
            (old.get(key) as? String ?: error("An approved row has an invalid existing field."))
        val fields = linkedMapOf(
            "chapterId" to id, "chapterName" to record.chapterName,
            "sourceId" to record.sourceId, "seriesId" to record.seriesId,
            "title" to record.title, "cover" to record.cover,
        )
        for ((key, expected) in fields) {
            val existing = present(key)
            check(existing.isBlank() || key == "cover" && expected.isBlank() || existing == expected) {
                "An approved row conflicts with an existing index value."
            }
        }
        if (present("sourceId").isNotBlank() && present("seriesId").isNotBlank()) continue
        val newRow = old?.let { JSONObject(it.toString()) } ?: JSONObject()
        for ((key, expected) in fields) if (present(key).isBlank()) newRow.put(key, expected)
        rows[id] = newRow
        edits += DownloadRecoveryEdit(id, old?.toString(), newRow.toString())
    }
    val after = if (edits.isEmpty()) before else encodeRecoveryRows(rows.values.toList())
    return DownloadRecoveryPatch(after, edits, records.size - edits.size)
}

/** Compare JSON values without depending on platform-specific object-key order. */
internal fun recoveryJsonEquivalent(a: Any?, b: Any?): Boolean = when {
    a is JSONObject && b is JSONObject -> {
        val keys = a.keys().asSequence().toSet()
        keys == b.keys().asSequence().toSet() && keys.all { recoveryJsonEquivalent(a.get(it), b.get(it)) }
    }
    a is JSONArray && b is JSONArray -> a.length() == b.length() &&
        (0 until a.length()).all { recoveryJsonEquivalent(a.get(it), b.get(it)) }
    else -> a == b
}

/** Later undo is compare-and-reverse; an unrelated index edit is never overwritten. */
internal fun undoDownloadRecoveryPatch(current: ByteArray, edits: List<DownloadRecoveryEdit>): ByteArray {
    val rows = recoveryIndexRows(current).associateByTo(linkedMapOf()) { it.getString("chapterId") }
    for (edit in edits.asReversed()) {
        check(recoveryJsonEquivalent(rows[edit.id], JSONObject(edit.after))) { "A recovered row has since changed. Nothing was undone." }
        if (edit.before == null) rows.remove(edit.id) else rows[edit.id] = JSONObject(edit.before)
    }
    return encodeRecoveryRows(rows.values.toList())
}
