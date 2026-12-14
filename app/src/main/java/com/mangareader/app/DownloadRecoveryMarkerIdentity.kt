package com.mangareader.app

import java.net.URI

/**
 * Identity encoded by TachiyomiModelMapper.toChapter():
 * "<numeric CatalogueSource.id>:<SChapter.url>".
 *
 * The numeric prefix is not trusted by itself. Callers must corroborate it
 * against persisted SourceNames and the stored source folder before using it
 * to fill a missing path-index source owner.
 */
internal data class TachiyomiChapterMarkerIdentity(
    val numericSourceId: String,
    val sourceId: String,
    val chapterUrl: String,
)

internal fun hasNumericTachiyomiMarkerPrefix(chapterId: String): Boolean {
    val separator = chapterId.indexOf(':')
    if (separator <= 0) return false
    val prefix = chapterId.substring(0, separator)
    val digits = if (prefix.startsWith("-") || prefix.startsWith("+")) {
        prefix.substring(1)
    } else {
        prefix
    }
    return digits.isNotEmpty() && digits.all { it in '0'..'9' }
}

/**
 * Parse only the exact source-id prefix emitted by TachiyomiModelMapper.
 * Invalid numeric-prefixed values are not allowed to fall back to folder-name
 * guessing; callers can distinguish them with [hasNumericTachiyomiMarkerPrefix].
 */
internal fun parseTachiyomiChapterMarkerIdentity(
    chapterId: String,
): TachiyomiChapterMarkerIdentity? {
    if (chapterId.length > 8192) return null
    val separator = chapterId.indexOf(':')
    if (separator <= 0 || separator == chapterId.lastIndex) return null
    val numericSourceId = chapterId.substring(0, separator)
    val parsedSourceId = numericSourceId.toLongOrNull() ?: return null
    // Long.toString() is the exact representation emitted by string
    // interpolation of CatalogueSource.id, including negative IDs.
    if (parsedSourceId.toString() != numericSourceId) return null

    val chapterUrl = chapterId.substring(separator + 1)
    if (chapterUrl.isBlank() || chapterUrl.any { it.code < 32 || it.code == 127 }) return null
    if (parseTachiyomiResourceUrl(chapterUrl) == null) return null

    return TachiyomiChapterMarkerIdentity(
        numericSourceId = numericSourceId,
        sourceId = "tachi:$numericSourceId",
        chapterUrl = chapterUrl,
    )
}

internal enum class TachiyomiSeriesUrlRelation {
    EXACT_URL,
    SAME_RESOURCE_PATH,
    SERIES_PATH_ANCESTOR,
}

private data class NormalizedTachiyomiUrl(
    val origin: String?,
    val path: String,
    val query: String?,
)

private fun parseTachiyomiResourceUrl(value: String): NormalizedTachiyomiUrl? {
    if (value.isBlank() || value.length > 4096 ||
        value.any { it.code < 32 || it.code == 127 }
    ) return null

    val uri = runCatching { URI(value) }.getOrNull() ?: return null
    if (uri.isOpaque || uri.rawFragment != null || uri.rawUserInfo != null) return null

    val scheme = uri.scheme?.lowercase()
    val origin = if (scheme == null) {
        // Tachiyomi sources normally store relative paths. Reject network-path
        // references because their authority cannot be corroborated here.
        if (uri.rawAuthority != null) return null
        null
    } else {
        if (scheme != "http" && scheme != "https") return null
        val host = uri.host?.lowercase()?.takeIf { it.isNotBlank() } ?: return null
        val port = when {
            uri.port == -1 -> ""
            scheme == "http" && uri.port == 80 -> ""
            scheme == "https" && uri.port == 443 -> ""
            else -> ":" + uri.port
        }
        "$scheme://$host$port"
    }

    val rawPath = uri.rawPath?.takeIf { it.isNotBlank() }
        ?: if (origin != null) "/" else return null
    val normalizedPath = runCatching { URI(rawPath).normalize().rawPath }
        .getOrNull() ?: return null
    // Do not silently canonicalize dot segments; they are not identity evidence.
    if (normalizedPath != rawPath) return null

    val path = if (rawPath.length > 1) rawPath.trimEnd('/') else rawPath
    if (path.isBlank()) return null
    return NormalizedTachiyomiUrl(origin, path, uri.rawQuery)
}

/**
 * Relate a chapter marker URL to a source-qualified Library series ID.
 *
 * Accepted relationships are deliberately narrow:
 * - the full resource URL is identical; or
 * - both URLs have the same origin (or are both relative), and the series path
 *   is a strict path-segment ancestor of the chapter path.
 *
 * A path-prefix collision such as "/series/a" vs "/series/another" is rejected.
 * Query strings must match for an exact-path relationship; an ancestor series
 * URL must not carry a query string. This is a local comparison, never a request.
 */
internal fun tachiyomiSeriesUrlRelation(
    chapterIdentity: TachiyomiChapterMarkerIdentity,
    seriesId: String,
): TachiyomiSeriesUrlRelation? {
    val seriesIdentity = parseTachiyomiChapterMarkerIdentity(seriesId) ?: return null
    if (seriesIdentity.numericSourceId != chapterIdentity.numericSourceId) return null

    val chapterUrl = parseTachiyomiResourceUrl(chapterIdentity.chapterUrl) ?: return null
    val seriesUrl = parseTachiyomiResourceUrl(seriesIdentity.chapterUrl) ?: return null
    if (chapterUrl.origin != seriesUrl.origin) return null

    if (chapterUrl.path == seriesUrl.path) {
        return when {
            chapterUrl.query == seriesUrl.query -> TachiyomiSeriesUrlRelation.EXACT_URL
            seriesUrl.query == null -> TachiyomiSeriesUrlRelation.SAME_RESOURCE_PATH
            else -> null
        }
    }

    if (seriesUrl.query != null) return null
    val seriesPath = seriesUrl.path.trimEnd('/')
    if (seriesPath.isBlank() || seriesPath == "/") return null
    return if (chapterUrl.path.startsWith("$seriesPath/")) {
        TachiyomiSeriesUrlRelation.SERIES_PATH_ANCESTOR
    } else {
        null
    }
}
