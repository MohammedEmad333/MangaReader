package com.mangareader.app

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import java.io.File
import java.io.IOException
import java.io.InputStream
import eu.kanade.tachiyomi.source.model.Page as TachiPage

/*
 * Pure building blocks of TachiyomiPageLoader's page transfer: the retry loop
 * with its one-shot stale-URL refresh, page-list identity checks, and safe
 * publication of a downloaded file. Plain JVM, so each runs in unit tests
 * against fakes; the loader supplies the source-specific parts.
 *
 * See docs/adr/0015-bounded-reader-page-cache-and-chapter-preload.md.
 */

/**
 * Statuses after which a page's image URL may simply have gone stale: an
 * expired signature or token (S3/CloudFront/Bunny/Akamai answer 403; some
 * CDNs 410). Not proof of it — a 403 is also hotlink protection or a
 * Cloudflare block — so the loader only ever tries one refresh per page and
 * then reports the original error. 401 is authentication, which a new URL
 * cannot fix; 400 is the CDN refusing the request shape, which this loader
 * deliberately never retries; 404 means the image is gone.
 */
internal fun isStaleImageUrlStatus(code: Int): Boolean = code == 403 || code == 410

/**
 * Fetch with bounded retries, and at most one [refresh] of stale page
 * information.
 *
 * Without a refresh this is exactly the loader's long-standing policy: up to
 * [maxAttempts] tries, retrying only [isTransient] errors, giving up early on
 * [isDeadHost]. A failure that [canRefresh] accepts first gets one call to
 * [refresh]; if that produced new page information the fetch is tried again
 * without spending a transient attempt, otherwise the original error is
 * reported. A refresh is never repeated, so the worst case is
 * `maxAttempts + 1` fetches, never a loop.
 *
 * [isDeadHost] is called once per counted failure, as before: it keeps
 * per-host failure counts.
 */
internal suspend fun <T> fetchWithBoundedRecovery(
    maxAttempts: Int,
    fetch: suspend () -> T,
    isTransient: (Exception) -> Boolean,
    isDeadHost: (Exception) -> Boolean,
    canRefresh: (Exception) -> Boolean,
    refresh: suspend () -> Boolean,
    beforeRetry: suspend (attempt: Int) -> Unit,
    giveUp: (Exception) -> Exception,
): T {
    var attempt = 0
    var refreshed = false
    while (true) {
        try {
            return fetch()
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            if (!refreshed && canRefresh(error)) {
                refreshed = true
                val renewed = try {
                    refresh()
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (_: Exception) {
                    false
                }
                if (renewed) continue
                throw giveUp(error)
            }
            attempt++
            val deadHost = isDeadHost(error)
            if (attempt >= maxAttempts || !isTransient(error) || deadHost) throw giveUp(error)
            beforeRetry(attempt)
        }
    }
}

/**
 * The part of an image URL that names the image rather than the grant to
 * fetch it: the last path segment. Query strings (signatures, expiries) and
 * hosts (CDN nodes, MangaDex@Home servers) rotate; file names do not.
 */
internal fun imageIdentity(imageUrl: String?): String? {
    val url = imageUrl?.takeIf { it.isNotBlank() }?.toHttpUrlOrNull() ?: return null
    return url.pathSegments.lastOrNull { it.isNotEmpty() }
}

/**
 * Whether [fresh] lists the same pages, in the same order, as [old], so a
 * page of [fresh] may replace the page of [old] at the same index.
 *
 * Proven by page URLs when every page has a distinct one, otherwise by
 * distinct image file names. When neither identifies the pages — a changed
 * count, duplicated names, pages that name nothing — the answer is no: a
 * misaligned page would show the wrong image under the right number, which
 * is worse than the error the reader shows instead.
 */
internal fun pageListsAlign(old: List<TachiPage?>, fresh: List<TachiPage?>): Boolean {
    if (old.isEmpty() || old.size != fresh.size) return false
    if (old.any { it == null } || fresh.any { it == null }) return false
    val oldPages = old.map { it!! }
    val freshPages = fresh.map { it!! }
    val urls = oldPages.map { it.url }
    if (urls.all { it.isNotBlank() } && urls.toSet().size == urls.size) {
        return freshPages.map { it.url } == urls
    }
    val oldIds = oldPages.map { imageIdentity(it.imageUrl) }
    if (oldIds.any { it == null } || oldIds.toSet().size != oldIds.size) return false
    return freshPages.map { imageIdentity(it.imageUrl) } == oldIds
}

/**
 * One transfer per destination file at a time, process-wide.
 *
 * The reader and the next-chapter preloader can ask for the same page (the
 * reader opened the chapter while its preload was still fetching). Each
 * writes through its own temporary file, so they could not tear the image,
 * but both would download it. Serializing them lets the second find the
 * first one's finished file and skip the request. Entries are removed when
 * their last user leaves, so the map holds only pages being transferred.
 */
internal class KeyedMutex {
    private class Entry(val mutex: Mutex = Mutex(), var users: Int = 0)

    private val entries = HashMap<String, Entry>()

    suspend fun <T> withLock(key: String, block: suspend () -> T): T {
        val entry = synchronized(entries) {
            entries.getOrPut(key) { Entry() }.also { it.users++ }
        }
        try {
            entry.mutex.lock()
            try {
                return block()
            } finally {
                entry.mutex.unlock()
            }
        } finally {
            synchronized(entries) {
                if (--entry.users == 0) entries.remove(key)
            }
        }
    }

    /** Destinations currently locked or awaited; for tests. */
    val activeKeys: Int get() = synchronized(entries) { entries.size }
}

/** A page file already on disk that is a real image, not a failed transfer. */
internal fun isValidPublishedPage(target: File): Boolean {
    if (!target.isFile) return false
    val length = target.length()
    if (length <= 0L) return false
    return try {
        target.inputStream().use { input ->
            val prefix = input.readPagePrefix()
            !isObviouslyInvalidPage(prefix) && !isTruncatedKnownImage(prefix, length)
        }
    } catch (_: IOException) {
        false
    }
}

/**
 * Write [input] to [target] so that [target] is only ever absent or a
 * complete, validated image.
 *
 * The bytes go to a unique temporary file in the same folder (so the rename
 * is atomic), are validated, then renamed over [target]. [input] is always
 * closed, even when the temporary file cannot be created (folder removed by
 * "clear page cache", storage full). The temporary file is always removed:
 * on success it was renamed, on failure or cancellation it is deleted.
 * [checkActive] runs between chunks and throws to abandon a cancelled
 * transfer promptly instead of finishing a download nobody wants.
 *
 * If the rename fails but a valid [target] exists (another writer, e.g. in a
 * second process, published it first) that file is the result. An existing
 * valid [target] is never deleted here.
 */
internal fun publishPageAtomically(
    dir: File,
    index: Int,
    target: File,
    input: InputStream,
    checkActive: () -> Unit = {},
): File {
    val partial = input.use {
        // Throws when the folder is gone or storage is full; `use` still
        // closes the response body.
        dir.mkdirs()
        val created = File.createTempFile("%04d.".format(index), ".part", dir)
        try {
            created.outputStream().use { output ->
                val buffer = ByteArray(COPY_BUFFER_BYTES)
                while (true) {
                    checkActive()
                    val read = input.read(buffer)
                    if (read < 0) break
                    output.write(buffer, 0, read)
                }
            }
            created
        } catch (error: Throwable) {
            created.delete()
            throw error
        }
    }
    try {
        val length = partial.length()
        val invalid = partial.inputStream().use { stream ->
            val prefix = stream.readPagePrefix()
            isObviouslyInvalidPage(prefix) || isTruncatedKnownImage(prefix, length)
        }
        if (invalid) {
            throw IOException("The source returned an HTML/JSON response instead of a chapter image")
        }
        checkActive()
        if (!partial.renameTo(target)) {
            if (isValidPublishedPage(target)) return target
            throw IOException("Could not save the downloaded chapter page")
        }
        return target
    } finally {
        // Renamed: no-op. Otherwise interrupted, invalid or cancelled: never
        // leave a stale temporary image behind for a later retry to trip on.
        partial.delete()
    }
}

private const val COPY_BUFFER_BYTES = 16 * 1024

private val partialName = Regex("[0-9]{4}(\\.[0-9]+)?\\.part")

/**
 * Temporary page files nobody is writing any more: left by a killed process
 * or a crash. A live transfer rewrites its file continuously, so one
 * untouched for [staleAfterMs] is abandoned. Only this loader's own
 * temporary names match; nothing else in the folder is considered.
 */
internal fun abandonedPartials(dir: File, nowMs: Long, staleAfterMs: Long): List<File> =
    dir.listFiles().orEmpty().filter { file ->
        file.isFile && partialName.matches(file.name) && nowMs - file.lastModified() > staleAfterMs
    }
