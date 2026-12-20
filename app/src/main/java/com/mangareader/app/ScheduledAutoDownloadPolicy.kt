package com.mangareader.app

import org.json.JSONArray
import org.json.JSONObject

/** Persisted alongside the download queue, never inferred from the reader cache. */
internal data class AutoDownloadCheckpoint(val token: String, val seen: Set<Chapter>) {
    fun toJson() = JSONObject().apply {
        put("token", token)
        put("seen", JSONArray().apply {
            seen.forEach { put(JSONArray().put(it.id).put(it.name)) }
        })
    }

    companion object {
        fun fromJson(json: JSONObject): AutoDownloadCheckpoint? {
            val token = json.optString("token").takeIf { it.isNotBlank() } ?: return null
            val seen = json.optJSONArray("seen") ?: return null
            val chapters = (0 until seen.length()).mapNotNull {
                val pair = seen.optJSONArray(it) ?: return@mapNotNull null
                val id = pair.optString(0).takeIf(String::isNotBlank) ?: return@mapNotNull null
                Chapter(id, pair.optString(1))
            }.toSet()
            return chapters.takeIf { it.isNotEmpty() }?.let { AutoDownloadCheckpoint(token, it) }
        }
    }
}

internal data class AutoDownloadDiscovery(
    val checkpoint: AutoDownloadCheckpoint,
    val candidates: List<Chapter>,
)

/** Keep observed identities, including those that vanished from a later listing. */
internal fun planAutoDownloadDiscovery(
    previous: AutoDownloadCheckpoint?,
    token: String,
    chapters: List<Chapter>,
    limit: Int,
): AutoDownloadDiscovery? {
    val fresh = chapters.filter { it.id.isNotBlank() }
    if (fresh.isEmpty()) return null
    val prior = previous?.takeIf { it.token == token }?.seen.orEmpty()
    val found = ChapterUpdateDetector.newlyAvailable(prior.toList(), fresh)
    return AutoDownloadDiscovery(
        checkpoint = AutoDownloadCheckpoint(token, prior + fresh.map { Chapter(it.id, it.name) }),
        // Match the source ordering used by the existing refresh auto-download cap.
        candidates = if (limit > 0) found.takeLast(limit) else found,
    )
}

internal fun DownloadItem.isScheduledAutoDownload() = scheduledToken.isNotEmpty()
