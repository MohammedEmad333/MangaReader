package com.mangareader.app

import android.content.Context
import eu.kanade.tachiyomi.network.NetworkHelper
import okhttp3.Request
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File

/**
 * Persists one cover per downloaded series for offline use.
 *
 * Covers deliberately live under filesDir rather than inside the readable
 * <Source>/<Series> download tree. A cover file inside that tree would make a
 * series directory look non-empty after its last chapter is deleted, preventing
 * the existing empty-folder cleanup from removing it.
 */
internal object DownloadCovers {

    private fun dir(context: Context): File =
        File(context.applicationContext.filesDir, "download_covers")

    private fun fileFor(context: Context, sourceId: String, seriesId: String): File =
        File(dir(context), downloadCoverCacheKey(sourceId, seriesId) + ".cover")

    /** Read-only lookup for old index rows that no longer carry the cover path. */
    fun cached(context: Context, sourceId: String, seriesId: String): File? =
        if (sourceId.isBlank() || seriesId.isBlank()) null
        else fileFor(context, sourceId, seriesId).takeIf { it.isFile && it.length() > 0L }

    /**
     * Ensures the series cover exists locally and returns the local absolute path.
     * Falls back to the original value when the cover cannot be saved; cover
     * failure must never turn a successful chapter download into a failed one.
     */
    fun ensure(context: Context, item: DownloadItem): String {
        if (item.cover.isBlank() || item.sourceId.isBlank() || item.seriesId.isBlank()) {
            return item.cover
        }

        val target = fileFor(context, item.sourceId, item.seriesId)
        if (target.isFile && target.length() > 0L) return target.absolutePath
        target.parentFile?.mkdirs()

        val source = File(item.cover)
        val saved = if (source.isFile) {
            runCatching {
                source.copyTo(target, overwrite = true)
                target.length() > 0L
            }.getOrDefault(false)
        } else {
            download(context, item.cover, target)
        }

        return if (saved) target.absolutePath else item.cover
    }

    fun delete(context: Context, sourceId: String, seriesId: String) {
        if (sourceId.isBlank() || seriesId.isBlank()) return
        // Keep old series-only covers: older download-index rows may still
        // reference them, including rows belonging to another source.
        runCatching { fileFor(context, sourceId, seriesId).delete() }
    }

    fun clear(context: Context) {
        runCatching { dir(context).deleteRecursively() }
    }

    private fun download(context: Context, url: String, target: File): Boolean {
        if (!url.startsWith("http://") && !url.startsWith("https://")) return false

        return runCatching {
            val client = Injekt.get<NetworkHelper>().client
                .newBuilder()
                .addInterceptor(CoverHeaders.interceptor(context.applicationContext))
                .build()
            val request = Request.Builder().url(url).get().build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) return@use false
                val body = response.body ?: return@use false
                val part = File(target.parentFile, target.name + ".part")
                runCatching { part.delete() }
                body.byteStream().use { input ->
                    part.outputStream().buffered().use { output -> input.copyTo(output) }
                }
                if (part.length() <= 0L) {
                    part.delete()
                    false
                } else {
                    if (target.exists()) target.delete()
                    if (!part.renameTo(target)) {
                        part.copyTo(target, overwrite = true)
                        part.delete()
                    }
                    target.isFile && target.length() > 0L
                }
            }
        }.getOrDefault(false)
    }
}
