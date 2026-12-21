package com.mangareader.app

import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

internal const val DOWNLOAD_CBZ = "chapter.cbz"
internal const val DOWNLOAD_CBZ_STAGING = ".cbz-pages"
internal const val DOWNLOAD_COMPLETE_MARKER = ".complete"
private const val CBZ_ARCHIVE_TEMP = ".chapter.cbz.tmp"
private const val STAGED_PAGE_COUNT = ".page-count"
private const val CBZ_MARKER_PREFIX = "cbz:"
private const val MAX_PAGES = 2000
private const val MAX_PAGE_BYTES = 128L * 1024 * 1024
private const val MAX_CHAPTER_BYTES = 2L * 1024 * 1024 * 1024
private val cbzPageName = Regex("([0-9]{4})\\.(jpg|png|webp|gif|avif|heic|heif|bmp)")

internal class DownloadedCbzException(message: String, cause: IOException? = null) : IOException(message, cause)

internal fun isCbzCompletionMarker(value: String?) = value?.startsWith(CBZ_MARKER_PREFIX) == true
internal fun cbzPageCount(marker: String?) = marker?.takeIf(::isCbzCompletionMarker)
    ?.removePrefix(CBZ_MARKER_PREFIX)?.toIntOrNull()?.takeIf { it in 1..MAX_PAGES }

/** A user can change the preference without changing existing folders or queued jobs. */
internal fun shouldStageCbz(children: Set<String>, preferCbz: Boolean): Boolean = when {
    DOWNLOAD_COMPLETE_MARKER in children -> false
    DOWNLOAD_CBZ_STAGING in children -> children.all {
        it in setOf(DOWNLOAD_CBZ_STAGING, DOWNLOAD_CBZ, CBZ_ARCHIVE_TEMP, ".chapterid", ".complete.tmp", ".chapterid.tmp")
    }
    else -> preferCbz && children.all { it == ".chapterid" }
}

/** Keep staged pages and their format across retries, restarts and preference changes. */
internal fun prepareCbzStaging(directory: File, chapterId: String, count: Int, preferCbz: Boolean): File? {
    if (!preferCbz && !File(directory, DOWNLOAD_CBZ_STAGING).exists()) return null
    val children = if (!directory.exists()) emptySet() else directory.list()?.toSet()
        ?: throw DownloadedCbzException("Could not inspect the chapter folder")
    if (!shouldStageCbz(children, preferCbz)) {
        if (DOWNLOAD_CBZ_STAGING in children) {
            throw DownloadedCbzException("The CBZ staging folder needs manual review")
        }
        return null  // A page-folder chapter: keep the old download and repair path.
    }
    val staging = File(directory.canonicalFile, DOWNLOAD_CBZ_STAGING)
    if (staging.canonicalFile != staging || (!staging.mkdirs() && !staging.isDirectory)) {
        throw DownloadedCbzException("Could not open the CBZ staging folder")
    }
    val identity = File(directory, ".chapterid")
    if (!identity.exists()) writeDownloadMarker(identity, chapterId)
    else if (!archiveIsPlain(identity) || identity.readText().trim() != chapterId) {
        throw DownloadedCbzException("The CBZ staging folder belongs to a different chapter")
    }
    val recordedCount = File(staging, STAGED_PAGE_COUNT)
    if (!recordedCount.exists()) writeDownloadMarker(recordedCount, count.toString())
    else if (!archiveIsPlain(recordedCount) || recordedCount.readText().trim().toIntOrNull() != count) {
        throw DownloadedCbzException("The source page count changed. Delete the incomplete CBZ before downloading again")
    }
    return staging
}

/** Never use a name from a ZIP header as a path on disk. */
private fun checkedEntries(zip: ZipFile, count: Int, archiveBytes: Long): List<ZipEntry> {
    if (count !in 1..MAX_PAGES || zip.size() != count) damagedCbz()
    val ordered = arrayOfNulls<ZipEntry>(count)
    var bytes = 0L
    val entries = zip.entries()
    while (entries.hasMoreElements()) {
        val entry = entries.nextElement()
        val index = cbzPageName.matchEntire(entry.name)?.groupValues?.get(1)?.toIntOrNull()
            ?: damagedCbz()
        if (index !in ordered.indices || ordered[index] != null || entry.isDirectory ||
            entry.method != ZipEntry.STORED || entry.size !in 1..MAX_PAGE_BYTES ||
            entry.compressedSize != entry.size || entry.crc < 0L
        ) damagedCbz()
        bytes += entry.size
        if (bytes > MAX_CHAPTER_BYTES || bytes > archiveBytes) damagedCbz()
        ordered[index] = entry
    }
    return ordered.map { it ?: damagedCbz() }
}

private fun damagedCbz(): Nothing = throw DownloadedCbzException("The saved CBZ is incomplete or damaged")

private fun archiveIsPlain(archive: File): Boolean = archive.isFile &&
    archive.canonicalFile.parentFile == archive.parentFile?.canonicalFile &&
    archive.canonicalFile.name == archive.name

/** Index checks open only the central directory. Manual audit checks every payload. */
internal fun inspectDownloadedCbz(
    archive: File,
    count: Int,
    verifyContent: Boolean,
    checkpoint: () -> Unit = {},
): Boolean = try {
    checkpoint()
    if (!archiveIsPlain(archive)) false else ZipFile(archive).use { zip ->
        val entries = checkedEntries(zip, count, archive.length())
        if (verifyContent) entries.forEach { checkPage(zip, it, null, checkpoint) }
        true
    }
} catch (_: IOException) {
    false
} catch (_: SecurityException) {
    false
}

private fun copyBounded(
    input: InputStream,
    output: OutputStream?,
    limit: Long,
    crc: CRC32,
    checkpoint: () -> Unit,
): Long {
    val buffer = ByteArray(DEFAULT_BUFFER_SIZE)
    var readBytes = 0L
    while (true) {
        checkpoint()
        val read = input.read(buffer)
        if (read < 0) break
        readBytes += read
        if (readBytes > limit) damagedCbz()
        crc.update(buffer, 0, read)
        output?.write(buffer, 0, read)
    }
    return readBytes
}

private fun checkPage(zip: ZipFile, entry: ZipEntry, output: OutputStream?, checkpoint: () -> Unit) {
    zip.getInputStream(entry).buffered().use { input ->
        input.mark(256)
        val prefix = input.readPagePrefix()
        if (detectedCbzExtension(prefix) != entry.name.substringAfterLast('.') ||
            isTruncatedKnownImage(prefix, entry.size)
        ) damagedCbz()
        input.reset()
        val crc = CRC32()
        if (copyBounded(input, output, entry.size, crc, checkpoint) != entry.size || crc.value != entry.crc) {
            damagedCbz()
        }
    }
}

private fun detectedCbzExtension(prefix: ByteArray): String? {
    fun begins(vararg bytes: Int): Boolean = prefix.size >= bytes.size &&
        bytes.indices.all { prefix[it].toInt() and 0xff == bytes[it] }
    fun token(offset: Int, text: String): Boolean = prefix.size >= offset + text.length &&
        text.indices.all { prefix[offset + it] == text[it].code.toByte() }
    return when {
        begins(0xff, 0xd8, 0xff) -> "jpg"
        begins(0x89, 0x50, 0x4e, 0x47, 0x0d, 0x0a, 0x1a, 0x0a) -> "png"
        token(0, "GIF87a") || token(0, "GIF89a") -> "gif"
        token(0, "RIFF") && token(8, "WEBP") -> "webp"
        token(0, "BM") -> "bmp"
        token(4, "ftyp") -> {
            val boxSize = (0..3).fold(0L) { size, i -> (size shl 8) or (prefix[i].toLong() and 0xff) }
            val brands = listOf(8) + (16..(minOf(prefix.size.toLong(), boxSize).toInt() - 4) step 4)
            when {
                brands.any { token(it, "avif") || token(it, "avis") } -> "avif"
                brands.any { token(it, "heic") || token(it, "heix") || token(it, "hevc") || token(it, "hevx") } -> "heic"
                brands.any { token(it, "mif1") || token(it, "msf1") } -> "heif"
                else -> null
            }
        }
        else -> null
    }
}

/** Write an interoperable CBZ with named images in chapter order and no recompression. */
private fun writeCbz(target: File, pages: List<File>, checkpoint: () -> Unit) {
    if (pages.size !in 1..MAX_PAGES) throw DownloadedCbzException("Invalid CBZ page count")
    var total = 0L
    FileOutputStream(target).use { file ->
        ZipOutputStream(file.buffered()).use { zip ->
            pages.forEachIndexed { index, page ->
                checkpoint()
                val size = page.length()
                total += size
                if (size !in 1..MAX_PAGE_BYTES || total > MAX_CHAPTER_BYTES) {
                    throw DownloadedCbzException("The chapter is too large to save as CBZ")
                }
                val crc = CRC32()
                val extension = page.inputStream().buffered().use { input ->
                    input.mark(256)
                    val prefix = input.readPagePrefix()
                    val type = detectedCbzExtension(prefix)?.takeUnless { isTruncatedKnownImage(prefix, size) }
                        ?: throw DownloadedCbzException("Page ${index + 1} has an unsupported CBZ image format")
                    input.reset()
                    if (copyBounded(input, null, size, crc, checkpoint) != size) damagedCbz()
                    type
                }
                val entry = ZipEntry("${index.toString().padStart(4, '0')}.$extension").apply {
                    method = ZipEntry.STORED
                    this.size = size
                    compressedSize = size
                    this.crc = crc.value
                }
                zip.putNextEntry(entry)
                page.inputStream().use { input ->
                    copyBounded(input, zip, size, CRC32(), checkpoint)
                }
                zip.closeEntry() // checks the stored size and CRC again
            }
            zip.finish()
            zip.flush()
            file.fd.sync()
        }
    }
}

internal fun writeDownloadMarker(target: File, value: String) {
    val pending = File(target.parentFile, target.name + ".tmp")
    if (pending.exists() && (!archiveIsPlain(pending) || !pending.delete())) {
        throw DownloadedCbzException("Could not clear an interrupted chapter marker")
    }
    if (!pending.createNewFile()) throw DownloadedCbzException("Could not stage the chapter marker")
    try {
        FileOutputStream(pending).use { output ->
            output.write(value.toByteArray(Charsets.UTF_8))
            output.fd.sync()
        }
        if (!pending.renameTo(target)) throw DownloadedCbzException("Could not save the chapter marker")
    } finally {
        pending.delete()
    }
}

/** A failed or cancelled build leaves its resumable staging intact and no completion marker. */
internal fun publishDownloadedCbz(directory: File, pages: List<File>, checkpoint: () -> Unit = {}) {
    val archive = File(directory, DOWNLOAD_CBZ)
    val complete = File(directory, DOWNLOAD_COMPLETE_MARKER)
    if (complete.exists() || (archive.exists() && !archiveIsPlain(archive))) {
        throw DownloadedCbzException("The download folder changed while saving the CBZ")
    }
    val staging = File(directory, DOWNLOAD_CBZ_STAGING).canonicalFile
    if (staging != File(directory.canonicalFile, DOWNLOAD_CBZ_STAGING) || pages.withIndex().any { (index, page) ->
            page.canonicalFile != File(staging, index.toString().padStart(4, '0'))
        }) throw DownloadedCbzException("The CBZ staging folder could not be verified")
    val pending = File(directory, CBZ_ARCHIVE_TEMP)
    if (pending.exists() && (!archiveIsPlain(pending) || !pending.delete())) {
        throw DownloadedCbzException("Could not clear an interrupted CBZ build")
    }
    if (!pending.createNewFile()) throw DownloadedCbzException("Could not stage the CBZ")
    try {
        writeCbz(pending, pages, checkpoint)
        if (!inspectDownloadedCbz(pending, pages.size, verifyContent = false, checkpoint = checkpoint)) damagedCbz()
        checkpoint()
        if (complete.exists() || !pending.renameTo(archive)) {
            throw DownloadedCbzException("Could not publish the CBZ")
        }
        // Do not check cancellation between the two commit operations. The
        // archive without this marker is never treated as a completed download.
        writeDownloadMarker(complete, "$CBZ_MARKER_PREFIX${pages.size}")
        // Best-effort cleanup only of files used by this build. Any leftover
        // staging is counted by the audit and ignored for reading and repair.
        pages.forEach { it.delete() }
        staging.listFiles()?.filter { it.name.endsWith(".part") && archiveIsPlain(it) }?.forEach { it.delete() }
        File(staging, STAGED_PAGE_COUNT).delete()
        staging.delete()
    } finally {
        pending.delete()
    }
}

private data class CbzPageIdentity(val name: String, val crc: Long, val size: Long)

private fun ZipEntry.pageIdentity() = CbzPageIdentity(name, crc, size)

/** An index only. Never retain an open archive or use cache bytes to validate a download. */
internal class DownloadedCbzIndex private constructor(
    private val archive: File,
    private val archiveLength: Long,
    private val modifiedAt: Long,
    private val entries: List<CbzPageIdentity>,
) {
    val pageCount: Int get() = entries.size

    private fun verifyArchive() {
        if (!archiveIsPlain(archive) || archive.length() != archiveLength || archive.lastModified() != modifiedAt) {
            damagedCbz()
        }
    }

    fun materializePage(
        index: Int,
        destination: File,
        checkpoint: () -> Unit = {},
        beforePublish: () -> Unit = {},
    ): File {
        checkpoint()
        verifyArchive()
        return ZipFile(archive).use { zip ->
            val expected = entries[index]
            val current = zip.getEntry(expected.name) ?: damagedCbz()
            if (zip.size() != pageCount || current.pageIdentity() != expected || current.isDirectory ||
                current.method != ZipEntry.STORED || current.compressedSize != current.size
            ) damagedCbz()
            materializeCbzPage(zip, current, index, destination, checkpoint) {
                verifyArchive()
                beforePublish()
            }
        }
    }

    fun verifyAllPages(checkpoint: () -> Unit = {}) {
        checkpoint()
        verifyArchive()
        ZipFile(archive).use { zip ->
            val current = checkedEntries(zip, pageCount, archiveLength)
            current.forEachIndexed { idx, page ->
                if (page.pageIdentity() != entries[idx]) damagedCbz()
                checkPage(zip, page, null, checkpoint)
            }
        }
        verifyArchive()
    }

    companion object {
        fun open(archive: File, count: Int): DownloadedCbzIndex {
            if (!archiveIsPlain(archive)) damagedCbz()
            val length = archive.length()
            val modified = archive.lastModified()
            return ZipFile(archive).use { zip ->
                DownloadedCbzIndex(archive, length, modified,
                    checkedEntries(zip, count, length).map { it.pageIdentity() }).also { it.verifyArchive() }
            }
        }
    }
}

private fun materializeCbzPage(
    zip: ZipFile,
    entry: ZipEntry,
    index: Int,
    destination: File,
    checkpoint: () -> Unit,
    beforePublish: () -> Unit = {},
): File {
    checkpoint()
    if (!destination.mkdirs() && !destination.isDirectory) {
        throw DownloadedCbzException("Could not open the reader cache")
    }
    val out = File(destination, "$index-${entry.crc}-${entry.size}.${entry.name.substringAfterLast('.')}")
    val temp = File.createTempFile("page-", ".tmp", destination)
    try {
        temp.outputStream().buffered().use { checkPage(zip, entry, it, checkpoint) }
        checkpoint()
        beforePublish()
        checkpoint()
        if (!temp.renameTo(out)) throw DownloadedCbzException("Could not save a CBZ page to the reader cache")
        return out
    } finally {
        temp.delete()
    }
}

internal fun readDownloadedCbzPages(
    archive: File,
    count: Int,
    destination: File,
    firstPageOnly: Boolean = false,
    checkpoint: () -> Unit = {},
): List<File> {
    if (!archiveIsPlain(archive)) damagedCbz()
    return ZipFile(archive).use { zip ->
        val entries = checkedEntries(zip, count, archive.length())
        (if (firstPageOnly) entries.take(1) else entries).mapIndexed { index, entry ->
            materializeCbzPage(zip, entry, index, destination, checkpoint)
        }
    }
}
