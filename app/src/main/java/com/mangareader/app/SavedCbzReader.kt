package com.mangareader.app

import android.content.Context
import java.io.File
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

internal sealed interface SavedReaderChapter {
    data class Files(val pages: List<File>) : SavedReaderChapter
    data class Cbz(val reader: SavedCbzReader) : SavedReaderChapter
}

/** The reader's chapter lease protects this cache until the screen closes. */
internal class SavedCbzReader private constructor(
    private val index: DownloadedCbzIndex,
    private val cache: File,
    private val verifyBinding: () -> Unit,
) {
    val pageCount: Int get() = index.pageCount

    suspend fun page(pageIndex: Int): File = withContext(Dispatchers.IO) {
        val job = coroutineContext
        // A seek/retry can overlap cancellation from the previous chapter load.
        // Keep a short independent lease until the temporary file is gone.
        val lease = ReaderPageCache.acquire(cache.name)
        try {
            job.ensureActive()
            verifyBinding()
            index.materializePage(pageIndex, File(cache, "cbz"), { job.ensureActive() }, verifyBinding)
                .also { ReaderPageCache.touch(cache) }
        } catch (_: SecurityException) {
            throw SavedChapterOpenException(STORAGE_UNAVAILABLE)
        } finally {
            lease.close()
        }
    }

    suspend fun verifyCompletion(): Boolean = withContext(Dispatchers.IO) {
        val job = coroutineContext
        try {
            verifyBinding()
            index.verifyAllPages { job.ensureActive() }
            verifyBinding()
            true
        } catch (_: IOException) {
            false
        } catch (_: SecurityException) {
            false
        }
    }

    companion object {
        fun open(
            context: Context,
            chapterId: String,
            directory: File,
            marker: String?,
            verifyChapter: () -> Unit,
        ): SavedCbzReader {
            val count = cbzPageCount(marker) ?: throw SavedChapterOpenException(SAVED_CHAPTER_DAMAGED)
            fun verifyBinding() {
                verifyChapter()
                val completion = File(directory, DOWNLOAD_COMPLETE_MARKER)
                if (!completion.isFile || completion.canonicalFile != completion.absoluteFile ||
                    readDownloadCompletionMarker(directory) != marker
                ) throw SavedChapterOpenException(SAVED_CHAPTER_DAMAGED)
            }
            try {
                verifyBinding()
                return SavedCbzReader(DownloadedCbzIndex.open(File(directory, DOWNLOAD_CBZ), count),
                    Downloads.cacheDirFor(context, chapterId), ::verifyBinding)
            } catch (error: SavedChapterOpenException) {
                throw error
            } catch (_: SecurityException) {
                throw SavedChapterOpenException(STORAGE_UNAVAILABLE)
            } catch (_: IOException) {
                throw SavedChapterOpenException(SAVED_CHAPTER_DAMAGED)
            }
        }
    }
}
