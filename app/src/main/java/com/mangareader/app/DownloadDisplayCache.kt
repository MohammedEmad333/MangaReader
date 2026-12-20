package com.mangareader.app

import android.content.Context
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Scope display history to the configured storage and its current permission. */
internal data class DownloadStorageKey(val path: String, val allowed: Boolean) {
    companion object {
        fun current(context: Context): DownloadStorageKey {
            val selected = StorageLocation.chosen(context)
            return DownloadStorageKey(
                selected?.let(StorageLocation::appFolderIn)?.absolutePath
                    ?: context.applicationContext.filesDir.absolutePath,
                selected == null || StorageLocation.hasAccess(context),
            )
        }
    }
}

/** A disposable presentation snapshot, not the download identity index. */
internal data class DownloadDisplaySnapshot(
    val storage: DownloadStorageKey,
    val capturedAt: Long,
    val items: List<DownloadedSeries>,
)

internal object DownloadDisplaySnapshotCodec {
    const val MAX_BYTES = 16 * 1024 * 1024
    private const val VERSION = 1
    private const val MAX_AGE_MS = 24L * 60 * 60 * 1000
    private const val MAX_CHAPTERS = 100_000

    fun usable(snapshot: DownloadDisplaySnapshot, storage: DownloadStorageKey, now: Long): Boolean =
        snapshot.storage == storage && snapshot.capturedAt in 1..now &&
            now - snapshot.capturedAt <= MAX_AGE_MS

    fun encode(snapshot: DownloadDisplaySnapshot): String = JSONObject()
        .put("version", VERSION)
        .put("path", snapshot.storage.path)
        .put("allowed", snapshot.storage.allowed)
        .put("capturedAt", snapshot.capturedAt)
        .put("items", JSONArray().apply {
            snapshot.items.forEach { series ->
                put(JSONObject()
                    .put("sourceId", series.sourceId)
                    .put("seriesId", series.seriesId)
                    .put("title", series.title)
                    .put("cover", series.cover)
                    .put("sizeBytes", series.sizeBytes)
                    .put("chapters", JSONArray().apply {
                        series.chapters.forEach { chapter ->
                            put(JSONObject().apply {
                                put("id", chapter.chapterId)
                                put("name", chapter.name)
                                chapter.pageCount?.let { put("pageCount", it) }
                                chapter.sizeBytes?.let { put("sizeBytes", it) }
                            })
                        }
                    }))
            }
        }).toString()

    fun decode(raw: String, storage: DownloadStorageKey, now: Long): DownloadDisplaySnapshot? =
        runCatching {
            if (raw.length > MAX_BYTES) return null
            val root = JSONObject(raw)
            if (root.getInt("version") != VERSION) return null
            val capturedAt = root.getLong("capturedAt")
            val key = DownloadStorageKey(root.getString("path"), root.getBoolean("allowed"))
            if (!usable(DownloadDisplaySnapshot(key, capturedAt, emptyList()), storage, now)) return null
            val array = root.getJSONArray("items")
            if (array.length() > MAX_CHAPTERS) return null
            val seenIds = mutableSetOf<String>()
            val seenSeries = mutableSetOf<Pair<String, String>>()
            val items = (0 until array.length()).map { index ->
                val obj = array.getJSONObject(index)
                val source = obj.getString("sourceId")
                val series = obj.getString("seriesId")
                val size = obj.getLong("sizeBytes")
                require(source.isNotBlank() && series.isNotBlank() && size >= 0)
                require(seenSeries.add(source to series))
                val chapters = obj.getJSONArray("chapters")
                require(chapters.length() in 1..(MAX_CHAPTERS - seenIds.size))
                DownloadedSeries(
                    source, series, obj.getString("title"), obj.optString("cover"),
                    (0 until chapters.length()).map { n ->
                        val chapter = chapters.getJSONObject(n)
                        val id = chapter.getString("id")
                        require(id.isNotBlank() && seenIds.add(id))
                        DownloadedChapter(
                            id, chapter.optString("name"),
                            chapter.optInt("pageCount", -1).takeIf { it in 1..2000 },
                            chapter.optLong("sizeBytes", -1L).takeIf { it >= 0L },
                        )
                    },
                    size,
                )
            }
            DownloadDisplaySnapshot(key, capturedAt, items)
        }.getOrNull()
}

/** Disk cache in cacheDir. A missing, stale or corrupt cache is harmless. */
internal object DownloadDisplayCache {
    private val memory = MutableStateFlow<DownloadDisplaySnapshot?>(null)
    val snapshots = memory.asStateFlow()

    private fun file(context: Context) =
        AtomicFile(File(context.applicationContext.cacheDir, "download-display-v1.json"))

    fun peek(storage: DownloadStorageKey): DownloadDisplaySnapshot? =
        memory.value?.takeIf { DownloadDisplaySnapshotCodec.usable(it, storage, System.currentTimeMillis()) }

    @Synchronized
    fun read(context: Context, storage: DownloadStorageKey): DownloadDisplaySnapshot? {
        peek(storage)?.let { return it }
        val atomic = file(context)
        return runCatching {
            atomic.openRead().use { input ->
                // Bound the actual read too; a file may change after a length check.
                val bytes = input.readNBytesCompat(DownloadDisplaySnapshotCodec.MAX_BYTES + 1)
                if (bytes.size > DownloadDisplaySnapshotCodec.MAX_BYTES) return null
                DownloadDisplaySnapshotCodec.decode(
                    bytes.toString(Charsets.UTF_8), storage, System.currentTimeMillis(),
                )?.also { memory.value = it }
            }
        }.getOrNull()
    }

    @Synchronized
    fun write(context: Context, snapshot: DownloadDisplaySnapshot, revision: Long) {
        if (DownloadIndex.revision() != revision || DownloadStorageKey.current(context) != snapshot.storage) return
        runCatching {
            val bytes = DownloadDisplaySnapshotCodec.encode(snapshot).toByteArray(Charsets.UTF_8)
            if (bytes.size > DownloadDisplaySnapshotCodec.MAX_BYTES) return
            val atomic = file(context)
            val output = atomic.startWrite()
            try {
                output.write(bytes)
                DownloadIndex.checkCurrent(context, revision, snapshot.storage)
                atomic.finishWrite(output)
                memory.value = snapshot
            } catch (error: Exception) {
                atomic.failWrite(output)
                throw error
            }
        }
    }

    // InputStream.readNBytes is not available on every supported Android API.
    private fun java.io.InputStream.readNBytesCompat(max: Int): ByteArray {
        val result = java.io.ByteArrayOutputStream()
        val buffer = ByteArray(8192)
        while (result.size() < max) {
            val count = read(buffer, 0, minOf(buffer.size, max - result.size()))
            if (count <= 0) break
            result.write(buffer, 0, count)
        }
        return result.toByteArray()
    }
}
