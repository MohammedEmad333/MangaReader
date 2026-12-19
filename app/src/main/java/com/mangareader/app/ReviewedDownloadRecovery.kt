package com.mangareader.app

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.os.StatFs
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.UUID

internal class RecoveryStop(message: String) : IllegalStateException(message)

private fun requireRecovery(condition: Boolean, message: String) {
    if (!condition) throw RecoveryStop(message)
}

private const val DOWNLOAD_INDEX = "downloads_index.json"
private const val PATH_INDEX = "download_paths.json"
private const val ALIASES = "download_id_aliases.json"
private const val JOURNAL_DIR = "reviewed-download-recovery"

// Android may expose its own private storage through a platform-managed alias.
// Normalize the trusted app directory, not any index file or journal beneath it.
private fun recoveryFilesDir(context: Context): File = context.applicationContext.filesDir.canonicalFile
private fun recoveryJournalDirectory(context: Context) = File(recoveryFilesDir(context), JOURNAL_DIR)

internal fun reviewedRecoveryHasPendingJournal(context: Context): Boolean {
    val dir = recoveryJournalDirectory(context)
    // Interrupted journal writes are also a reason to keep automatic reconciliation paused.
    return dir.isDirectory && dir.listFiles()?.let { files ->
        files.any { it.name.endsWith(".json.new") || it.name.endsWith(".json.bak") ||
            it.name.endsWith(".json") && !File(dir, "${it.name}.verified").isFile }
    } != false
}

/** Never reconcile a live AtomicFile as a side effect of inspecting it. */
internal fun settledRecoveryFile(file: File): ByteArray {
    requireRecovery(file.isFile && file.canonicalPath == file.absolutePath &&
        !File(file.path + ".bak").exists() && !File(file.path + ".new").exists(),
        "An index or recovery journal is missing, unreadable, or has an interrupted write.")
    requireRecovery(file.length() in 1..(16L * 1024 * 1024), "An index or journal size is outside the supported range.")
    return file.readBytes()
}

/** Fresh report for the dedicated entry. Use settled index bytes, never a storage write probe. */
internal fun generateReviewedDownloadDryRun(context: Context, checkpoint: () -> Unit): DownloadRecoveryDryRunReport {
    val app = context.applicationContext
    val dir = recoveryFilesDir(app)
    val indexFile = File(dir, DOWNLOAD_INDEX)
    val pathFile = File(dir, PATH_INDEX)
    val beforeIndex = settledRecoveryFile(indexFile)
    val beforePaths = settledRecoveryFile(pathFile)
    val audit = scanStoredDownloadStorage(app, reviewed = true, checkpoint = checkpoint)
    requireRecovery(audit.indexReadable && audit.bindingsAvailable && !audit.selectedUnavailable &&
        audit.folders.none { it.kind == DownloadAuditKind.UNREADABLE },
        "The saved indexes or storage could not be fully read. No recovery was applied.")
    val report = buildDownloadRecoveryDryRun(app, audit)
    requireRecovery(settledRecoveryFile(indexFile).contentEquals(beforeIndex) &&
        settledRecoveryFile(pathFile).contentEquals(beforePaths), "An index changed while generating the report.")
    return report
}

internal data class RecoveryDiskState(
    val index: ByteArray,
    val paths: ByteArray,
    val storage: List<String>,
    val files: Map<String, String>,
    val records: Map<Int, DownloadIndexRecord>,
    val indexed: Set<Int>,
) {
    fun verifyUnchanged(other: RecoveryDiskState, expectedIndex: ByteArray = index) {
        requireRecovery(other.index.contentEquals(expectedIndex), "The download index changed. Stop and check the journal.")
        requireRecovery(other.paths.contentEquals(paths) && other.storage == storage,
            "The path index, aliases, or storage roots changed.")
        requireRecovery(other.files == files, "A reviewed or excluded folder changed.")
        requireRecovery(other.records.keys == records.keys && records.all { (n, record) ->
            val current = other.records[n]
            current?.chapterId == record.chapterId && current.sourceId == record.sourceId && current.seriesId == record.seriesId
        }, "The reviewed ownership changed.")
    }
}

internal fun inspectReviewedRecoveryDisk(
    context: Context,
    report: ReviewedDownloadReport,
    checkpoint: () -> Unit,
): RecoveryDiskState {
    val app = context.applicationContext
    val filesDir = recoveryFilesDir(app)
    val indexFile = File(filesDir, DOWNLOAD_INDEX)
    val pathFile = File(filesDir, PATH_INDEX)
    val aliasesFile = File(filesDir, ALIASES)
    val indexBytes = settledRecoveryFile(indexFile)
    val rawPaths = settledRecoveryFile(pathFile)
    fun readAliases() = if (aliasesFile.exists()) settledRecoveryFile(aliasesFile) else ByteArray(0)
    requireRecovery(!File(aliasesFile.path + ".new").exists() && !File(aliasesFile.path + ".bak").exists(),
        "The alias index has an interrupted write.")
    val aliasBytes = readAliases()
    val aliasJson = if (aliasBytes.isEmpty()) JSONObject() else JSONObject(aliasBytes.decodeToString(throwOnInvalidSequence = true))
    val aliases = aliasJson.keys().asSequence().associateWith { aliasJson.getString(it) }
    val persisted = recoveryIndexRows(indexBytes)
    val persistedById = persisted.associateBy { it.getString("chapterId") }
    val pathIndex = readDownloadPathIndexReadOnly(app)
    requireRecovery(pathIndex.readable && !pathIndex.loadedFromBackup, "The primary path index could not be read.")
    val inMemory = DownloadPaths.snapshotForAudit()
    requireRecovery(inMemory == null || inMemory == pathIndex.chapters,
        "The app's live chapter mapping does not match the saved path index. No recovery was applied.")
    val selected = StorageLocation.chosen(app)
    val selectedBase = selected?.let(StorageLocation::appFolderIn)
    val resolvedBase = StorageLocation.peekResolvedBase(app)
    val active = when {
        resolvedBase == app.filesDir -> filesDir
        resolvedBase != null -> resolvedBase
        else -> selectedBase?.takeIf { StorageLocation.hasAccess(app) && it.isDirectory && it.canRead() && it.canWrite() }
            ?: throw RecoveryStop("The active download storage cannot be verified without performing a write probe.")
    }
    requireRecovery(selectedBase == null || (selectedBase == active && selectedBase.canRead() && selectedBase.canWrite()),
        "The selected download storage is unavailable.")
    val activeRoot = File(active, StorageLocation.DOWNLOADS)
    val modern = listOfNotNull(active, selectedBase, filesDir).map { File(it, StorageLocation.DOWNLOADS) }.distinct()
    val legacy = listOfNotNull(active, selected, filesDir, selectedBase).map { File(it, StorageLocation.CHAPTERS) }.distinct()
    val roots = (modern.map { DownloadAuditRoot(it) } + legacy.map { DownloadAuditRoot(it, legacy = true) })
        .distinctBy { it.directory.absolutePath }
    requireRecovery(roots.all { root ->
        val dir = root.directory
        dir.canonicalPath == dir.absolutePath && if (dir.exists()) dir.isDirectory && dir.canRead()
        else dir.parentFile?.let { it.isDirectory && it.canRead() && it.list() != null } == true
    }, "A known download root is inaccessible or not a plain directory.")
    fun storedId(id: String): String {
        var current = id
        val seen = mutableSetOf<String>()
        while (seen.add(current)) current = aliases[current] ?: return current
        throw RecoveryStop("The alias index contains a cycle.")
    }
    val resolved = resolveDownloadPathIndexCandidates(pathIndex)
    val library = Library.list(app)
    val supplemental = resolveSupplementalDownloadPathIndexCandidates(pathIndex, resolved, SourceNames.all(app), library)
    val candidates = (resolved.candidates + supplemental.values).groupBy { it.chapterId }
    val bound = persisted.mapNotNull { row ->
        val id = row.getString("chapterId")
        if (row.optString("sourceId").isBlank() || row.optString("seriesId").isBlank()) return@mapNotNull null
        val stored = storedId(id)
        DownloadAuditBinding(id, stored, resolveDownloadDirectory(activeRoot, modern, legacy, stored, id, pathIndex.chapters[stored]))
    }
    val audit = auditDownloadStorage(roots, bound, checkpoint = checkpoint)
    requireRecovery(audit.folders.none { it.kind == DownloadAuditKind.UNREADABLE } &&
        audit.roots.all { it.accessible || !File(it.path).exists() }, "The inventory could not inspect every available folder.")
    val folderRows = audit.folders.associateBy { it.path }
    val approvedIds = report.approved.map { it.chapterId }.toSet()
    val markers = inspectReviewedMarkers(roots, approvedIds, checkpoint)
    val otherIds = pathIndex.chapters.entries.groupBy({ it.value }, { it.key })
    val indexed = linkedSetOf<Int>()
    val records = linkedMapOf<Int, DownloadIndexRecord>()
    for (row in report.approved) {
        checkpoint()
        val folder = File(row.path)
        val matching = candidates[row.chapterId]?.singleOrNull()
        requireRecovery(matching?.sourceId == row.sourceId && matching.seriesId == row.seriesId,
            "Current ownership differs from the reviewed report at row #${row.number}.")
        requireRecovery(pathIndex.chapters[row.chapterId] == row.relativePath &&
            otherIds[row.relativePath] == listOf(row.chapterId) && markers[row.chapterId] == 1 &&
            storedId(row.chapterId) == row.chapterId && aliases.keys.none { storedId(it) == row.chapterId },
            "A path, alias, or duplicate marker conflicts at row #${row.number}.")
        requireRecovery(folder.canonicalPath == folder.absolutePath &&
            modern.map { File(it, row.relativePath) }.filter(File::exists).singleOrNull() == folder &&
            (legacy + modern).none { File(it, offlineKey(row.chapterId)).exists() } &&
            resolveDownloadDirectory(activeRoot, modern, legacy, row.chapterId, row.chapterId, row.relativePath) == folder &&
            readChapterMarker(folder).second == row.chapterId,
            "The app no longer resolves row #${row.number} to the reviewed folder.")
        val observed = folderRows[row.path]
        requireRecovery(observed?.kind == DownloadAuditKind.COMPLETE_UNLINKED ||
            observed?.kind == DownloadAuditKind.INDEXED_COMPLETE, "Row #${row.number} is no longer verifiably complete.")
        if (observed?.kind == DownloadAuditKind.INDEXED_COMPLETE) indexed += row.number
        val evidence = checkNotNull(matching)
        val libraryEntry = library.singleOrNull { it.sourceId == row.sourceId && it.seriesId == row.seriesId }
        val markerChapter = readChapterCacheReadOnly(app, row.sourceId, row.seriesId,
            legacyCacheAllowed = false).singleOrNull { it.id == row.chapterId }
        val old = persistedById[row.chapterId]
        val owned = old != null && old.optString("sourceId").isNotBlank() && old.optString("seriesId").isNotBlank()
        records[row.number] = DownloadIndexRecord(
            row.chapterId, if (owned) old!!.optString("chapterName") else
                markerChapter?.name?.takeIf(String::isNotBlank) ?: evidence.chapterNames.singleOrNull() ?: folder.name,
            row.sourceId, row.seriesId, if (owned) old!!.optString("title") else
                libraryEntry?.title?.takeIf(String::isNotBlank) ?: evidence.seriesTitles.singleOrNull() ?: folder.parentFile!!.name,
            // Never fetch or rewrite a cover. A populated local index cover is retained.
            "",
        )
    }
    val paths = report.approved.map { it.path } + report.excludedPaths
    val hashes = paths.associateWith { path ->
        checkpoint()
        requireRecovery(folderRows[path]?.kind in setOf(DownloadAuditKind.COMPLETE_UNLINKED,
            DownloadAuditKind.INDEXED_COMPLETE, DownloadAuditKind.CONFLICT), "A reviewed or excluded folder is missing or unreadable.")
        recoveryFolderDigest(File(path), checkpoint)
    }
    val storage = roots.map { "${it.directory.absolutePath}:${it.directory.isDirectory}" } +
        listOf(active.absolutePath, selected?.absolutePath.orEmpty(), aliasBytes.recoverySha256())
    requireRecovery(settledRecoveryFile(indexFile).contentEquals(indexBytes) &&
        settledRecoveryFile(pathFile).contentEquals(rawPaths) && readAliases().contentEquals(aliasBytes),
        "An index changed during the read-only scan.")
    return RecoveryDiskState(indexBytes, rawPaths, storage, hashes, records, indexed)
}

private fun inspectReviewedMarkers(
    roots: List<DownloadAuditRoot>,
    approvedIds: Set<String>,
    checkpoint: () -> Unit,
): Map<String, Int> {
    val markers = mutableMapOf<String, Int>()
    val visited = mutableSetOf<String>()
    fun walk(folder: File, depth: Int) {
        checkpoint()
        requireRecovery(depth <= 16 && folder.canonicalPath == folder.absolutePath,
            "A download root contains unsupported or linked directories.")
        if (!visited.add(folder.absolutePath)) return
        val children = folder.listFiles() ?: throw RecoveryStop("A directory in a known download root is unreadable.")
        if (children.any { it.name == DownloadPaths.ID_MARKER }) {
            val marker = readChapterMarker(folder).second ?: throw RecoveryStop("A chapter marker could not be verified.")
            if (marker in approvedIds) markers[marker] = markers.getOrDefault(marker, 0) + 1
        }
        children.forEach { child ->
            requireRecovery(child.canonicalPath == child.absolutePath, "A download root contains a linked path.")
            if (child.isDirectory) walk(child, depth + 1)
        }
    }
    roots.filter { it.directory.exists() }.forEach { walk(it.directory, 0) }
    return markers
}

private fun recoveryFolderDigest(folder: File, checkpoint: () -> Unit): String {
    val digest = MessageDigest.getInstance("SHA-256")
    val buffer = ByteArray(64 * 1024)
    fun walk(dir: File, prefix: String, depth: Int) {
        requireRecovery(depth <= 16 && dir.canonicalPath == dir.absolutePath, "An unsupported download directory was found.")
        val entries = dir.listFiles() ?: throw RecoveryStop("A reviewed or excluded folder could not be read.")
        for (child in entries.sortedBy { it.name }) {
            checkpoint()
            requireRecovery(child.canonicalPath == child.absolutePath, "A linked download file was found.")
            val relative = prefix + child.name
            if (child.isDirectory) {
                digest.update("d:$relative\u0000".encodeToByteArray())
                walk(child, "$relative/", depth + 1)
            } else {
                requireRecovery(child.isFile, "A download file is unreadable.")
                val length = child.length()
                val modified = child.lastModified()
                digest.update("f:$relative\u0000$length\u0000".encodeToByteArray())
                val count = child.inputStream().use { input ->
                    var total = 0L
                    while (true) {
                        checkpoint()
                        val size = input.read(buffer)
                        if (size < 0) break
                        digest.update(buffer, 0, size)
                        total += size
                    }
                    total
                }
                requireRecovery(count == length && child.lastModified() == modified,
                    "A download file changed during verification.")
            }
        }
    }
    walk(folder, "", 0)
    return digest.digest().joinToString("") { "%02x".format(it) }
}

internal fun reviewedRecoveryQueueIsIdle(paused: Boolean, activeId: String?, hasWaitingItems: Boolean): Boolean =
    activeId == null && (paused || !hasWaitingItems)

private fun recoveryCanWrite(context: Context, bytes: Long) {
    val battery = context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
    requireRecovery(battery != null && battery.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) != 0,
        "Plug the device in before writing recovery data.")
    requireRecovery(reviewedRecoveryQueueIsIdle(DownloadQueue.paused, DownloadQueue.activeId, DownloadQueue.items.isNotEmpty()),
        "Pause the download queue and wait for the active download to finish stopping.")
    requireRecovery(StatFs(context.filesDir.path).availableBytes >= bytes * 8 + 16L * 1024 * 1024,
        "There is not enough free internal storage for the backup, journal and atomic index write.")
}

internal data class RecoveryPreview(
    val checkpoint: RecoveryDiskState,
    val numbers: List<Int>,
    val patch: DownloadRecoveryPatch,
)

internal fun previewReviewedDownloadWrite(state: RecoveryDiskState, rows: List<Int>): RecoveryPreview =
    RecoveryPreview(state, rows, planDownloadRecoveryPatch(state.index, rows.map(state.records::getValue)))

internal class ReviewedDownloadRecovery(private val context: Context, val report: ReviewedDownloadReport) {
    private val directory = recoveryJournalDirectory(context)

    fun preflight(checkpoint: () -> Unit): RecoveryDiskState = inspectReviewedRecoveryDisk(context, report, checkpoint)

    fun exportPayload(state: RecoveryDiskState, password: CharArray): ByteArray = try {
        recoveryCanWrite(context, state.index.size.toLong() + state.paths.size)
        recoveryIndexRows(state.index)
        JSONObject(state.paths.decodeToString(throwOnInvalidSequence = true))
        val payload = JSONObject().put("version", 1).put("reportSha256", report.sha256)
            .put(DOWNLOAD_INDEX, state.index.decodeToString(throwOnInvalidSequence = true))
            .put(PATH_INDEX, state.paths.decodeToString(throwOnInvalidSequence = true))
            .put("downloadIndexSha256", state.index.recoverySha256())
            .put("pathIndexSha256", state.paths.recoverySha256()).toString().encodeToByteArray()
        BackupEnvelope.encryptWithPassword(payload, password).also { exported ->
            requireRecovery(BackupEnvelope.open(exported, password) { null }.contentEquals(payload),
                "The encrypted backup could not be verified.")
        }
    } finally {
        password.fill('\u0000')
    }

    /** Fresh checks inside the writer lock, then a verified journal before a single atomic commit. */
    fun apply(preview: RecoveryPreview, pilot: Int, backupSha: String, checkpoint: () -> Unit): RecoveryDiskState {
        var result: RecoveryDiskState? = null
        DownloadIndex.withReviewedRecoveryLock {
            DownloadIndexStorage.reviewedTransaction(context) { index ->
                val filesDir = recoveryFilesDir(context)
                val file = File(filesDir, index.name)
                val before = preflight(checkpoint)
                requireRecovery(backupSha.matches(Regex("[a-f0-9]{64}")), "A verified backup export is required.")
                val approvedRows = report.approved.map { it.number }
                requireRecovery(pilot in approvedRows, "The planned pilot was not present in the reviewed report.")
                val prior = latestJournal(before)
                if (preview.numbers != listOf(pilot)) {
                    requireRecovery(preview.numbers == approvedRows.filterNot { it == pilot } && prior != null &&
                        !prior.undo && prior.numbers == listOf(pilot) && prior.after.contentEquals(before.index) &&
                        prior.pathSha == before.paths.recoverySha256() && prior.files == before.files && pilot in before.indexed,
                        "A verified one-row pilot is required before the remaining rows.")
                } else if (prior != null && !prior.undo && prior.after.contentEquals(before.index)) {
                    requireRecovery(prior.numbers == listOf(pilot), "A different pilot or batch was previously written. Check the journal.")
                    throw RecoveryStop("This pilot is already recorded. Verify it offline before continuing.")
                }
                preview.checkpoint.verifyUnchanged(before)
                val expected = previewReviewedDownloadWrite(before, preview.numbers)
                requireRecovery(expected.patch.bytes.contentEquals(preview.patch.bytes) && expected.patch.edits == preview.patch.edits,
                    "The write does not match the confirmed preview.")
                recoveryCanWrite(context, before.index.size.toLong() + before.paths.size + expected.patch.bytes.size)
                val journal = RecoveryJournal(
                    report.sha256, before.index, expected.patch.bytes, before.paths.recoverySha256(),
                    before.files, expected.patch.edits, preview.numbers, backupSha = backupSha,
                )
                persist(journal)
                if (expected.patch.edits.isNotEmpty()) {
                    checkpoint()
                    recoveryCanWrite(context, before.index.size.toLong() + expected.patch.bytes.size)
                    val aliasFile = File(filesDir, ALIASES)
                    val liveAliases = if (aliasFile.exists()) settledRecoveryFile(aliasFile) else ByteArray(0)
                    requireRecovery(settledRecoveryFile(file).contentEquals(before.index) &&
                        settledRecoveryFile(File(filesDir, PATH_INDEX)).contentEquals(before.paths) &&
                        liveAliases.recoverySha256() == before.storage.last(),
                        "An index changed before commit. The journal was kept; nothing was written to the live index.")
                    DownloadIndexStorage.writeAtomic(file, expected.patch.bytes)
                    requireRecovery(settledRecoveryFile(file).contentEquals(expected.patch.bytes), "Read-back differs from the confirmed write. Check the journal before proceeding.")
                }
                val after = preflight(checkpoint)
                before.verifyUnchanged(after, expected.patch.bytes)
                requireRecovery(after.indexed == before.indexed + preview.numbers, "The read-only audit did not verify all requested links.")
                result = after
            }
        }
        return checkNotNull(result)
    }

    private fun persist(journal: RecoveryJournal) {
        requireRecovery(directory.canonicalPath == directory.absolutePath &&
            (directory.isDirectory || directory.mkdirs()), "Could not open a plain private recovery journal folder.")
        val file = File(directory, "${System.currentTimeMillis()}-${UUID.randomUUID()}.json")
        val encoded = journal.encode()
        DownloadIndexStorage.writeAtomic(file, encoded)
        requireRecovery(settledRecoveryFile(file).contentEquals(encoded), "The private recovery journal could not be verified.")
    }

    private fun journals(): Sequence<Pair<File, RecoveryJournal>> = directory.listFiles().orEmpty().asSequence()
        .filter { it.name.endsWith(".json") || it.name.endsWith(".json.new") || it.name.endsWith(".json.bak") }
        .sortedByDescending { it.name }
        .map { it to RecoveryJournal.decode(settledRecoveryFile(it)) }
        .filter { (_, journal) -> journal.reportSha == report.sha256 }

    fun latestJournal(state: RecoveryDiskState): RecoveryJournal? {
        val rolledBack = mutableSetOf<String>()
        var latestUndo: RecoveryJournal? = null
        for ((_, journal) in journals()) {
            if (journal.undo && (state.index.contentEquals(journal.after) || rolledBack.isNotEmpty())) {
                rolledBack += journal.reverses
                if (latestUndo == null) latestUndo = journal
            } else if (journal.identity() !in rolledBack) {
                return journal
            }
        }
        return latestUndo
    }

    fun markVerified(state: RecoveryDiskState, checkpoint: () -> Unit) = DownloadIndex.withReviewedRecoveryLock {
        val fresh = preflight(checkpoint)
        state.verifyUnchanged(fresh)
        val journal = latestJournal(fresh) ?: throw RecoveryStop("No recovery journal was found.")
        val fullyReviewed = fresh.index.contentEquals(journal.after) &&
            (journal.undo || fresh.indexed.size == report.approved.size)
        val nothingLanded = fresh.index.contentEquals(journal.before) && !journal.undo &&
            journals().count() == 1 && journal.numbers.size == 1
        requireRecovery((fullyReviewed || nothingLanded) && journal.files == fresh.files &&
            fresh.paths.recoverySha256() == journal.pathSha,
            "The completed or reverted recovery could not be verified against its journal.")
        // Keep all journal/backup files; only add receipts to allow the ordinary refresh again.
        journals().forEach { (file, _) ->
            DownloadIndexStorage.writeAtomic(File(directory, "${file.name}.verified"), report.sha256.encodeToByteArray())
        }
    }

    fun undo(journal: RecoveryJournal, checkpoint: () -> Unit): Boolean {
        var changed = false
        DownloadIndex.withReviewedRecoveryLock {
            DownloadIndexStorage.reviewedTransaction(context) { index ->
                val filesDir = recoveryFilesDir(context)
                val file = File(filesDir, index.name)
                val before = preflight(checkpoint)
                requireRecovery(journal.reportSha == report.sha256 && before.paths.recoverySha256() == journal.pathSha &&
                    before.files == journal.files, "The path index or reviewed folder files changed. Undo stopped.")
                if (before.index.contentEquals(journal.before)) return@reviewedTransaction
                requireRecovery(!journal.undo && latestJournal(before)?.identity() == journal.identity(),
                    "Only the latest active recovery write can be undone.")
                val reverted = if (before.index.contentEquals(journal.after)) journal.before
                    else undoDownloadRecoveryPatch(before.index, journal.edits)
                recoveryCanWrite(context, before.index.size.toLong() + reverted.size)
                val reverse = journal.edits.mapNotNull { edit ->
                    // This journal records the whole rollback before/after. The rollback
                    // itself is not exposed as a forward stage or an automatic redo.
                    edit.before?.let { DownloadRecoveryEdit(edit.id, edit.after, it) }
                }
                persist(journal.copy(before = before.index, after = reverted, edits = reverse, undo = true,
                    reverses = journal.identity()))
                requireRecovery(settledRecoveryFile(file).contentEquals(before.index), "The index changed before undo.")
                DownloadIndexStorage.writeAtomic(file, reverted)
                val after = preflight(checkpoint)
                before.verifyUnchanged(after, reverted)
                changed = true
            }
        }
        return changed
    }
}

internal data class RecoveryJournal(
    val reportSha: String,
    val before: ByteArray,
    val after: ByteArray,
    val pathSha: String,
    val files: Map<String, String>,
    val edits: List<DownloadRecoveryEdit>,
    val numbers: List<Int>,
    val undo: Boolean = false,
    val backupSha: String = "",
    val reverses: String = "",
) {
    fun identity(): String = "$reportSha:${before.recoverySha256()}:${after.recoverySha256()}:${numbers.joinToString()}:$undo"

    fun encode(): ByteArray = JSONObject().apply {
        put("version", 1)
        put("reportSha", reportSha)
        put("before", before.decodeToString(throwOnInvalidSequence = true))
        put("after", after.decodeToString(throwOnInvalidSequence = true))
        put("beforeSha", before.recoverySha256())
        put("afterSha", after.recoverySha256())
        put("pathSha", pathSha)
        put("files", JSONObject(files))
        put("rows", JSONArray(numbers))
        put("undo", undo)
        put("backupSha", backupSha)
        put("reverses", reverses)
        put("edits", JSONArray(edits.map { edit ->
            JSONObject().put("id", edit.id).put("old", edit.before ?: JSONObject.NULL).put("new", edit.after)
        }))
    }.toString().encodeToByteArray()

    companion object {
        fun decode(bytes: ByteArray): RecoveryJournal {
            val json = JSONObject(bytes.decodeToString(throwOnInvalidSequence = true))
            val before = json.getString("before").encodeToByteArray()
            val after = json.getString("after").encodeToByteArray()
            requireRecovery(json.getInt("version") == 1 && json.getString("beforeSha") == before.recoverySha256() &&
                json.getString("afterSha") == after.recoverySha256(), "The recovery journal checksum failed.")
            recoveryIndexRows(before)
            recoveryIndexRows(after)
            val files = json.getJSONObject("files")
            val rows = json.getJSONArray("rows")
            val edits = json.getJSONArray("edits")
            return RecoveryJournal(json.getString("reportSha"), before, after, json.getString("pathSha"),
                files.keys().asSequence().associateWith(files::getString), (0 until edits.length()).map { n ->
                    val edit = edits.getJSONObject(n)
                    DownloadRecoveryEdit(edit.getString("id"), if (edit.isNull("old")) null else edit.getString("old"), edit.getString("new"))
                }, (0 until rows.length()).map(rows::getInt), json.getBoolean("undo"), json.getString("backupSha"), json.getString("reverses"))
        }
    }
}
