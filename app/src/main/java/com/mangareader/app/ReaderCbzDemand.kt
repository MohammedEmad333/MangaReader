package com.mangareader.app

import java.io.File
import java.io.IOException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.update

/** Viewport plus two forward pages and one behind it. Never walk the rest of the archive. */
internal fun cbzPageWindow(pageCount: Int, current: Int, visible: List<Int>): List<Int> {
    if (pageCount <= 0) return emptyList()
    val center = current.coerceIn(0, pageCount - 1)
    return (listOf(center) + visible + listOf(center + 1, center + 2, center - 1))
        .filter { it in 0 until pageCount }.distinct()
}

/** Owned by a single reader open. Replacing the viewport cancels an obsolete copy. */
internal class ReaderCbzDemand(private val startAt: Int) {
    private data class Request(val current: Int, val visible: List<Int>, val retries: Set<Int> = emptySet())
    private val request = MutableStateFlow(Request(startAt, emptyList()))

    fun current(page: Int) = request.update { it.copy(current = page) }
    fun visible(pages: List<Int>) = request.update { it.copy(visible = pages) }
    fun retry(page: Int) = request.update { it.copy(retries = it.retries + page) }

    suspend fun load(
        pageCount: Int,
        readPage: suspend (Int) -> File,
        onUpdate: (List<File?>, Set<Int>) -> Unit,
    ) {
        val files = MutableList<File?>(pageCount) { null }
        val failures = mutableSetOf<Int>()
        suspend fun loadPage(page: Int) {
            try {
                files[page] = readPage(page)
            } catch (error: SavedChapterOpenException) {
                // A revoked permission or changed binding affects the whole session.
                throw error
            } catch (_: IOException) {
                failures += page
            }
            onUpdate(files.toList(), failures.toSet())
        }

        // At first open, prioritize the exact resume page before the UI can request neighbors.
        loadPage(startAt.coerceIn(files.indices))
        request.collectLatest { desired ->
            val retries = desired.retries.filter { it in files.indices }
            val wanted = (retries + cbzPageWindow(files.size, desired.current, desired.visible)).distinct()
            for (page in wanted) {
                val forced = page in retries
                if (!forced && (files[page] != null || page in failures)) continue
                if (forced) {
                    files[page] = null
                    failures.remove(page)
                    onUpdate(files.toList(), failures.toSet())
                }
                loadPage(page)
                if (forced) request.update { it.copy(retries = it.retries - page) }
            }
        }
    }
}
