package com.mangareader.app

/**
 * Next-chapter preloading for online reading.
 *
 * Opening a chapter that isn't downloaded costs a page-list request to the
 * source, then the first image, before anything is on screen. Near the end of
 * a chapter the next one is the most likely thing the reader opens, so that
 * work is done ahead of time: the page list is kept here for a short while and
 * the first [PRELOAD_PAGE_COUNT] images land in the ordinary page cache, where
 * [TachiyomiPageLoader] already treats a valid file as a hit.
 *
 * See docs/adr/0015-bounded-reader-page-cache-and-chapter-preload.md.
 */
internal const val PRELOAD_PAGE_COUNT = 3

/** How many pages from the end of a chapter the next one starts loading. */
internal const val PRELOAD_TRIGGER_PAGES = 5

/**
 * Whether the reader should start preloading the next chapter.
 *
 * Only once the current chapter has finished streaming, so the preload never
 * competes with pages the reader is waiting for, and only near its end, so
 * opening a chapter and leaving after a page costs the source nothing extra.
 */
internal fun shouldPreloadNextChapter(
    observedPage: Int,
    totalPages: Int,
    stillLoading: Boolean,
    hasNext: Boolean,
): Boolean =
    hasNext && !stillLoading && totalPages > 0 &&
        observedPage in 0 until totalPages &&
        observedPage >= totalPages - PRELOAD_TRIGGER_PAGES

/**
 * Page lists fetched ahead of time, each used at most once.
 *
 * Short-lived on purpose: many sources sign or rotate image URLs, so a page
 * list is only trusted for [ttlMs]. Bounded to [capacity] entries; a reader
 * only ever needs the next chapter's.
 */
internal class PageListMemo<T>(
    private val ttlMs: Long,
    private val capacity: Int,
    private val clock: () -> Long = System::currentTimeMillis,
) {
    private class Entry<T>(val value: T, val storedAt: Long)

    private val entries = LinkedHashMap<String, Entry<T>>()

    @Synchronized
    fun put(key: String, value: T) {
        entries.remove(key)
        entries[key] = Entry(value, clock())
        while (entries.size > capacity) {
            entries.remove(entries.keys.first())
        }
    }

    /** Removes and returns the entry for [key] if it is still fresh. */
    @Synchronized
    fun take(key: String): T? {
        val entry = entries.remove(key) ?: return null
        return entry.value.takeIf { clock() - entry.storedAt <= ttlMs }
    }

    /** Whether a fresh entry exists, without consuming it. */
    @Synchronized
    fun contains(key: String): Boolean {
        val entry = entries[key] ?: return false
        if (clock() - entry.storedAt <= ttlMs) return true
        entries.remove(key)
        return false
    }
}

internal const val PRELOADED_PAGE_LIST_TTL_MS = 15L * 60 * 1000
