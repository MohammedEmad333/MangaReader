package com.mangareader.app

import java.io.File

/** For a saved CBZ return its unopened page index instead of extracting the chapter. */
internal suspend fun streamChapterPages(
    source: Source,
    chapter: Chapter,
    resumeAt: Int,
    onPartial: suspend (List<File?>) -> Unit,
): SavedCbzReader? = when (source) {
    is SavedDownloadsSource -> when (val saved = source.openReaderChapter(chapter)) {
        is SavedReaderChapter.Cbz -> saved.reader
        is SavedReaderChapter.Files -> null.also { onPartial(saved.pages) }
    }
    is TachiyomiSourceAdapter -> source.streamReaderPages(chapter, resumeAt, onPartial)
    else -> null.also {
        source.loadPagesProgressively(chapter, persist = false, startAt = resumeAt, onUpdate = onPartial)
    }
}
