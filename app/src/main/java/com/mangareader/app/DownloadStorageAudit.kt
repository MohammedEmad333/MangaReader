package com.mangareader.app

import android.content.Context
import java.io.File

internal enum class DownloadAuditKind(val label: String) {
    INDEXED_COMPLETE("Indexed and complete"),
    COMPLETE_UNLINKED("Complete, no verified index binding"),
    INCOMPLETE("Incomplete or invalid"),
    CONFLICT("Duplicate or conflicting identity"),
    OTHER("Other files"),
    UNREADABLE("Unreadable or skipped"),
}

internal data class DownloadAuditRoot(val directory: File, val legacy: Boolean = false)
internal data class DownloadAuditBinding(val chapterId: String, val storedId: String, val directory: File)
internal data class DownloadAuditFolder(
    val path: String,
    val kind: DownloadAuditKind,
    val bytes: Long,
    val files: Int,
    val detail: String,
)
internal data class DownloadAuditRootResult(
    val path: String,
    val accessible: Boolean,
    val bytes: Long = 0,
    val files: Int = 0,
    val alreadyIncluded: Boolean = false,
)

internal data class DownloadStorageAudit(
    val roots: List<DownloadAuditRootResult>,
    val folders: List<DownloadAuditFolder>,
    val unmatchedRecords: Int,
    val selectedUnavailable: Boolean,
    val indexReadable: Boolean = true,
    val bindingsAvailable: Boolean = true,
) {
    val totalBytes: Long get() = folders.sumOf { it.bytes }
    val totalFiles: Int get() = folders.sumOf { it.files }
    fun bytes(kind: DownloadAuditKind): Long = folders.filter { it.kind == kind }.sumOf { it.bytes }
    fun count(kind: DownloadAuditKind): Int = folders.count { it.kind == kind }
}

private data class AuditMeasure(val bytes: Long = 0, val files: Int = 0, val skipped: Int = 0) {
    operator fun plus(other: AuditMeasure) = AuditMeasure(
        bytes + other.bytes, files + other.files, skipped + other.skipped,
    )
}

private data class ChapterObservation(
    val directory: File,
    val measure: AuditMeasure,
    val markerId: String?,
    val markerUnreadable: Boolean,
    val integrity: OfflineChapterIntegrity?,
)

/**
 * On-demand disk inventory, not a repair operation. Count observed regular
 * files exactly once and separate physical storage from index identity.
 * Do not follow symlinks or traverse unbounded directory trees. Missing or
 * unreadable roots and partial measurements are explicitly reported.
 */
internal fun auditDownloadStorage(
    roots: List<DownloadAuditRoot>,
    bindings: List<DownloadAuditBinding>,
    selectedUnavailable: Boolean = false,
    indexReadable: Boolean = true,
    bindingsAvailable: Boolean = true,
    checkpoint: () -> Unit = {},
): DownloadStorageAudit {
    val observations = mutableListOf<ChapterObservation>()
    val other = mutableListOf<DownloadAuditFolder>()
    val rootResults = mutableListOf<DownloadAuditRootResult>()
    val visited = mutableSetOf<String>()
    val canonicalRoots = roots.mapNotNull { root ->
        runCatching { root.copy(directory = root.directory.canonicalFile) }.getOrElse {
            rootResults += DownloadAuditRootResult(root.directory.absolutePath, false)
            null
        }
    }.distinctBy { it.directory.path }.sortedBy { it.directory.path.length }

    fun plain(file: File): Boolean = runCatching {
        file.canonicalPath == file.absolutePath
    }.getOrDefault(false)

    fun measure(file: File, depth: Int): AuditMeasure {
        checkpoint()
        if (depth > 16 || !plain(file)) return AuditMeasure(skipped = 1)
        if (file.isFile) return AuditMeasure(file.length(), 1)
        if (!file.isDirectory || !visited.add(file.absolutePath)) return AuditMeasure(skipped = 1)
        val children = file.listFiles() ?: return AuditMeasure(skipped = 1)
        return children.fold(AuditMeasure()) { acc, child -> acc + measure(child, depth + 1) }
    }

    fun recordOther(path: String, amount: AuditMeasure) {
        if (amount.files == 0 && amount.skipped == 0) return
        other += DownloadAuditFolder(
            path,
            if (amount.skipped > 0) DownloadAuditKind.UNREADABLE else DownloadAuditKind.OTHER,
            amount.bytes, amount.files,
            if (amount.skipped > 0) "${amount.skipped} paths could not be counted" else "Outside chapter layout",
        )
    }

    fun walk(root: DownloadAuditRoot, directory: File, depth: Int) {
        checkpoint()
        if (!plain(directory) || !visited.add(directory.absolutePath)) {
            recordOther(directory.path, AuditMeasure(skipped = 1))
            return
        }
        val children = directory.listFiles()
        if (children == null) {
            recordOther(directory.path, AuditMeasure(skipped = 1))
            return
        }
        var outside = AuditMeasure()
        for (child in children) {
            if (!plain(child)) {
                outside += AuditMeasure(skipped = 1)
                continue
            }
            if (!child.isDirectory) {
                outside += measure(child, depth + 1)
                continue
            }
            val hashed = depth == 0 && child.name.matches(Regex("[0-9a-f]{32}"))
            val chapter = hashed || (!root.legacy && depth == 2)
            if (chapter) {
                val amount = measure(child, 0)
                val marker = File(child, ".chapterid")
                val markerId = if (marker.isFile && plain(marker)) {
                    runCatching { marker.readText().trim().takeIf { it.isNotBlank() } }.getOrNull()
                } else null
                observations += ChapterObservation(
                    child, amount, markerId,
                    marker.exists() && markerId == null,
                    if (amount.skipped == 0) {
                        val entries = child.listFiles()
                        entries?.let { files ->
                            try {
                                inspectOfflineChapterEntries(child, files, ::isUsableReaderPage,
                                    checkpoint = checkpoint, verifyArchiveContent = true)
                            } catch (_: java.io.IOException) {
                                null
                            } catch (_: SecurityException) {
                                null
                            }
                        }
                    } else null,
                )
            } else if (root.legacy) {
                recordOther(child.path, measure(child, 0))
            } else {
                walk(root, child, depth + 1)
            }
        }
        recordOther(directory.path, outside)
    }

    for (root in canonicalRoots) {
        val directory = root.directory
        val readable = directory.isDirectory && directory.listFiles() != null
        val included = directory.path in visited
        val beforeObservations = observations.size
        val beforeOther = other.size
        if (readable && !included) walk(root, directory, 0)
        val chapterRows = observations.subList(beforeObservations, observations.size)
        val otherRows = other.subList(beforeOther, other.size)
        rootResults += DownloadAuditRootResult(
            path = directory.path,
            accessible = readable,
            bytes = chapterRows.sumOf { it.measure.bytes } + otherRows.sumOf { it.bytes },
            files = chapterRows.sumOf { it.measure.files } + otherRows.sumOf { it.files },
            alreadyIncluded = included,
        )
    }

    val trustedBindings = if (indexReadable && bindingsAvailable) bindings else emptyList()
    val byPath = trustedBindings.groupBy {
        runCatching { it.directory.canonicalPath }.getOrDefault(it.directory.absolutePath)
    }
    val byMarker = observations.mapNotNull { it.markerId }.groupingBy { it }.eachCount()
    val knownIds = trustedBindings.flatMap { listOf(it.chapterId, it.storedId) }.toSet()
    val verifiedRecords = mutableSetOf<String>()
    val folders = observations.map { observation ->
        val owners = byPath[observation.directory.path].orEmpty().distinctBy { it.chapterId }
        val owner = owners.singleOrNull()
        val marker = observation.markerId
        val report = observation.integrity
        val matches = owner != null &&
            (marker == null || marker == owner.chapterId || marker == owner.storedId)
        val repeatedElsewhere = marker != null &&
            ((byMarker[marker] ?: 0) > 1 || marker in knownIds)
        val (kind, detail) = when {
            report == null -> DownloadAuditKind.UNREADABLE to
                "${observation.measure.skipped} paths could not be counted"
            observation.markerUnreadable || owners.size > 1 || (owner != null && !matches) ->
                DownloadAuditKind.CONFLICT to "Index or chapter marker is ambiguous"
            report.isComplete && matches -> {
                verifiedRecords += owner!!.chapterId
                DownloadAuditKind.INDEXED_COMPLETE to if (report.isCbz) "${report.availablePages} verified pages in CBZ"
                    else "${report.availablePages} verified pages"
            }
            owner == null && repeatedElsewhere ->
                DownloadAuditKind.CONFLICT to "Chapter identity also exists at another location or in the index"
            !report.isComplete -> DownloadAuditKind.INCOMPLETE to
                if (report.isCbz) "CBZ is missing or damaged; download the chapter again"
                else if (report.expectedPages == null) "No usable completion marker"
                else "${report.missingIndices.size} missing · ${report.invalidIndices.size} invalid pages"
            else -> DownloadAuditKind.COMPLETE_UNLINKED to
                "${report.availablePages} verified pages; no unambiguous index binding"
        }
        DownloadAuditFolder(
            observation.directory.path, kind, observation.measure.bytes, observation.measure.files, detail,
        )
    }
    return DownloadStorageAudit(
        rootResults,
        (folders + other).sortedWith(compareBy<DownloadAuditFolder> {
            it.kind == DownloadAuditKind.INDEXED_COMPLETE
        }.thenByDescending { it.bytes }.thenBy { it.path }),
        trustedBindings.map { it.chapterId }.distinct().count { it !in verifiedRecords },
        selectedUnavailable,
        indexReadable,
        bindingsAvailable,
    )
}

internal fun scanStoredDownloadStorage(
    context: Context,
    reviewed: Boolean = false,
    checkpoint: () -> Unit = {},
): DownloadStorageAudit {
    val app = context.applicationContext
    // A corrupt identity index must not prevent an independent physical audit.
    // Do not replace it, treat it as empty, or report a fabricated unmatched count.
    val (indexReadable, index) = readDownloadIndexReadOnly(app)
    val records = index.filter {
        it.chapterId.isNotBlank() && it.sourceId.isNotBlank() && it.seriesId.isNotBlank()
    }
    val selected = StorageLocation.chosen(app)
    val internal = if (reviewed) app.filesDir.canonicalFile else app.filesDir
    val selectedBase = selected?.let(StorageLocation::appFolderIn)
    val cached = StorageLocation.peekResolvedBase(app)
    val active = if (!reviewed) cached else when {
        selectedBase == null -> internal
        selectedBase.canonicalPath == selectedBase.absolutePath && StorageLocation.hasAccess(app) &&
            selectedBase.isDirectory && selectedBase.canRead() && selectedBase.canWrite() -> selectedBase
        else -> null
    }
    val modern = listOfNotNull(active, selectedBase, internal)
        .map { File(it, StorageLocation.DOWNLOADS) }.distinctBy { it.absolutePath }
    val legacy = listOfNotNull(active, selected, internal, selectedBase)
        .map { File(it, StorageLocation.CHAPTERS) }.distinctBy { it.absolutePath }
    // Do not call pathFor(): that may load/rebuild metadata or wait for
    // legacy recovery. Unknown ownership does not prevent physical totals.
    // The dedicated entry opens before Downloads refresh has hydrated the map.
    val paths = if (reviewed) readDownloadPathIndexReadOnly(app)
        .takeIf { it.readable && !it.loadedFromBackup }?.chapters
    else DownloadPaths.snapshotForAudit()
    val available = paths != null && active != null
    val bindings = if (paths != null && active != null) records.map {
        checkpoint()
        val storedId = DownloadAliases.resolve(app, it.chapterId)
        DownloadAuditBinding(
            it.chapterId, storedId,
            resolveDownloadDirectory(
                File(active, StorageLocation.DOWNLOADS), modern, legacy,
                storedId, it.chapterId, paths[storedId],
            ),
        )
    } else emptyList()
    return auditDownloadStorage(
        modern.map { DownloadAuditRoot(it) } + legacy.map { DownloadAuditRoot(it, legacy = true) },
        bindings,
        selectedUnavailable = selectedBase != null && active != selectedBase,
        indexReadable = indexReadable,
        bindingsAvailable = available,
        checkpoint = checkpoint,
    )
}

/** Complete, line-oriented export; unlike the dialog viewport this includes every folder. */
internal fun DownloadStorageAudit.toPlainText(): String = buildString {
    appendLine("Download storage audit")
    appendLine("Total: ${formatBytes(totalBytes)} · $totalBytes bytes · $totalFiles observed files")
    appendLine()
    DownloadAuditKind.values().forEach { kind ->
        appendLine("${kind.label}: ${formatBytes(bytes(kind))} · ${bytes(kind)} bytes · ${count(kind)} folders")
    }
    appendLine()
    appendLine("Identity index readable: $indexReadable")
    appendLine("Folder bindings available: $bindingsAvailable")
    if (indexReadable && bindingsAvailable) {
        appendLine("Index records not verified: $unmatchedRecords")
    } else {
        appendLine("Index ownership: unavailable; physical folder classification does not prove ownership")
    }
    appendLine("Selected storage unavailable: $selectedUnavailable")
    appendLine()
    appendLine("Storage roots")
    roots.forEach { root ->
        val status = when {
            !root.accessible -> "not present or inaccessible"
            root.alreadyIncluded -> "already counted"
            else -> "readable"
        }
        appendLine("- $status · ${root.path} · ${formatBytes(root.bytes)} · ${root.bytes} bytes · ${root.files} files")
    }
    appendLine()
    appendLine("All observed folders and paths (${folders.size})")
    folders.forEachIndexed { index, folder ->
        appendLine("${index + 1}. ${folder.kind.label}")
        appendLine("   Size: ${formatBytes(folder.bytes)} (${folder.bytes} bytes)")
        appendLine("   Files: ${folder.files}")
        appendLine("   Path: ${folder.path}")
        appendLine("   Detail: ${folder.detail}")
    }
    appendLine()
    appendLine("This is a read-only point-in-time inventory of known roots. Files may change during the scan.")
    appendLine("No files were deleted, moved, modified or downloaded by the audit.")
}
