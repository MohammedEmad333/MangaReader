package com.mangareader.app

import android.graphics.BitmapFactory
import androidx.exifinterface.media.ExifInterface
import com.radzivon.bartoshyk.avif.coder.HeifCoder
import java.io.File
import kotlin.math.roundToInt

internal data class ReaderStripPageBounds(val width: Int, val height: Int) {
    init { require(width > 0 && height > 0) }

    fun heightAtWidth(widthPx: Int): Int = (widthPx.toDouble() * height / width).roundToInt()
}

internal data class ReaderStripPageSlot(
    val revision: ReaderImageFileRevision,
    val bounds: ReaderStripPageBounds?,
)

/** Scan only file metadata and headers. Keep at most one cached revision per live slot. */
internal fun readerStripPageSlots(
    pages: List<File?>,
    retryGenerations: Map<Int, Int>,
    previous: List<ReaderStripPageSlot?>,
    priorityWindow: IntRange? = null,
    readBounds: (File) -> ReaderStripPageBounds? = ::readReaderStripBounds,
): List<ReaderStripPageSlot?> = pages.mapIndexed { index, file ->
    val cached = previous.getOrNull(index)
    if (priorityWindow != null && index !in priorityWindow) {
        return@mapIndexed cached?.takeIf { it.revision.file == file }
    }
    val revision = readerImageFileRevision(file, retryGenerations[index] ?: 0) ?: return@mapIndexed null
    if (cached?.revision == revision) return@mapIndexed cached
    val bounds = if (revision.length > 0) readBounds(revision.file) else null
    // If inspection raced a replacement, keep a safe slot and try this new
    // revision again on the next scan rather than caching the old dimensions.
    ReaderStripPageSlot(revision, bounds.takeIf {
        readerImageFileRevision(file, revision.retryGeneration) == revision
    })
}

/** Anchor a late resize to the same part of the first visible page; never spill into its neighbor. */
internal fun readerStripResizedOffset(offset: Int, oldHeight: Int, newHeight: Int): Int {
    if (oldHeight <= 0 || newHeight <= 0) return 0
    return (offset.toDouble() * newHeight / oldHeight).roundToInt().coerceIn(0, newHeight - 1)
}

private const val MAX_AVIF_HEADER_BYTES = 256 * 1024

/** Runs on IO. No bitmap is allocated or retained. */
internal fun readReaderStripBounds(file: File): ReaderStripPageBounds? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    runCatching { BitmapFactory.decodeFile(file.absolutePath, options) }
    if (options.outWidth > 0 && options.outHeight > 0) {
        // Match Coil's axis swap for EXIF-oriented still images. Fit remains the
        // safe content scale if a platform decoder sees different orientation.
        val rotation = when (options.outMimeType) {
            "image/jpeg", "image/webp", "image/heif", "image/heic" ->
                runCatching { ExifInterface(file.absolutePath).rotationDegrees }.getOrDefault(0)
            else -> 0
        }
        return if (rotation == 90 || rotation == 270) {
            ReaderStripPageBounds(options.outHeight, options.outWidth)
        } else {
            ReaderStripPageBounds(options.outWidth, options.outHeight)
        }
    }
    // On older Android releases the existing native AVIF decoder can display
    // images that BitmapFactory cannot inspect. Only pass it a bounded prefix;
    // if the container needs more data, the caller keeps a fixed Fit slot.
    return runCatching {
        file.inputStream().buffered().use { input ->
            input.mark(512)
            val header = input.readPagePrefix()
            if (!isAvifHeader(header)) return null
            input.reset()
            val bytes = ByteArray(file.length().coerceAtMost(MAX_AVIF_HEADER_BYTES.toLong()).toInt())
            var length = 0
            while (length < bytes.size) {
                val read = input.read(bytes, length, bytes.size - length)
                if (read <= 0) break
                length += read
            }
            val size = HeifCoder().getSize(if (length == bytes.size) bytes else bytes.copyOf(length))
            if (size != null && size.width > 0 && size.height > 0) ReaderStripPageBounds(size.width, size.height)
            else null
        }
    }.getOrNull()
}
