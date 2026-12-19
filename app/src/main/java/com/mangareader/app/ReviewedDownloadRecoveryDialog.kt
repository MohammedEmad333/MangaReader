package com.mangareader.app

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.InputStream
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.coroutineContext

internal fun readRecoveryInput(input: InputStream, limit: Int): ByteArray {
    val output = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val count = input.read(buffer)
        if (count < 0) return output.toByteArray()
        if (output.size() + count > limit) throw RecoveryStop("The chosen recovery file exceeds the supported size.")
        output.write(buffer, 0, count)
    }
}

private fun localDocument(uri: Uri): Uri {
    if (uri.scheme != "content" || uri.authority !in setOf(
            "com.android.externalstorage.documents", "com.android.providers.downloads.documents", "com.android.providers.media.documents",
        )
    ) throw RecoveryStop("Select a file on this phone or removable storage, not a cloud service.")
    return uri
}

private fun recoveryDocument(action: String, mime: String, name: String? = null) = Intent(action).apply {
    type = mime
    addCategory(Intent.CATEGORY_OPENABLE)
    putExtra(Intent.EXTRA_LOCAL_ONLY, true)
    if (name != null) putExtra(Intent.EXTRA_TITLE, name)
}

private fun verifyRecoveryPage(row: ReviewedDownloadRow): Bitmap {
    // This is not the standard reader: no progress, history, cache, network, or download retry.
    val folder = File(row.path)
    if (readChapterMarker(folder).second != row.chapterId || !inspectOfflineChapter(folder).isComplete) {
        throw RecoveryStop("The reviewed chapter is no longer complete.")
    }
    val page = folder.listFiles()?.singleOrNull { it.name.substringBefore('.').toIntOrNull() == 0 && isStoredChapterPage(it) }
        ?: throw RecoveryStop("The first saved page cannot be read.")
    if (page.canonicalPath != page.absolutePath) throw RecoveryStop("The saved page is not a plain file.")
    val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(page.path, bounds)
    var scale = 1
    while (bounds.outWidth / scale > 1024 || bounds.outHeight / scale > 2048) scale *= 2
    return BitmapFactory.decodeFile(page.path, BitmapFactory.Options().apply { inSampleSize = scale })
        ?: throw RecoveryStop("The saved page could not be decoded in the offline preview.")
}

@Composable
internal fun ReviewedDownloadRecoveryDialog(onClose: () -> Unit) {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var ready by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var stopped by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }
    var sha by remember { mutableStateOf("") }
    var pilotNumber by remember { mutableStateOf("") }
    var writer by remember { mutableStateOf<ReviewedDownloadRecovery?>(null) }
    var state by remember { mutableStateOf<RecoveryDiskState?>(null) }
    var preview by remember { mutableStateOf<RecoveryPreview?>(null) }
    var journal by remember { mutableStateOf<RecoveryJournal?>(null) }
    var settingsChecked by remember { mutableStateOf(false) }
    var exportChecked by remember { mutableStateOf(false) }
    var password by remember { mutableStateOf("") }
    var previewPage by remember { mutableStateOf<Bitmap?>(null) }
    var verifiedPilot by remember { mutableStateOf(false) }
    var finished by remember { mutableStateOf(false) }
    var restartedChecked by remember { mutableStateOf(false) }
    var sampledSourceIds by remember { mutableStateOf(emptySet<String>()) }
    var sourceSample by remember { mutableStateOf<Pair<String, Bitmap>?>(null) }
    var backupSha by remember { mutableStateOf("") }
    var freshDryRun by remember { mutableStateOf<DownloadRecoveryDryRunReport?>(null) }
    var savedDryRunSha by remember { mutableStateOf("") }
    val queueIdle = reviewedRecoveryQueueIsIdle(DownloadQueue.paused, DownloadQueue.activeId, DownloadQueue.items.isNotEmpty())

    LaunchedEffect(Unit) {
        var maintenance = false
        try {
            withContext(Dispatchers.IO + NonCancellable) {
                DownloadIndex.beginReviewedRecovery()
                maintenance = true
            }
            ready = true
            awaitCancellation()
        } finally {
            if (maintenance) withContext(Dispatchers.IO + NonCancellable) { DownloadIndex.endReviewedRecovery() }
        }
    }

    fun <T> runStep(stopOnFailure: Boolean = false, work: (CoroutineContext) -> T, done: (T) -> Unit) {
        if (busy) return
        busy = true
        message = "Checking local files…"
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { work(coroutineContext) }
                message = ""
                done(result)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                stopped = stopped || stopOnFailure
                message = if (failure is RecoveryStop || failure is BackupEnvelopeException) failure.message.orEmpty()
                else "Recovery stopped. Check the report, storage and private journal before continuing."
            } finally {
                busy = false
            }
        }
    }

    val saveDryRun = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        val fresh = freshDryRun
        if (result.resultCode == Activity.RESULT_OK && uri != null && fresh != null) {
            runStep(work = {
                val target = localDocument(uri)
                val bytes = fresh.toPlainText().encodeToByteArray()
                context.contentResolver.openOutputStream(target, "wt")?.use { it.write(bytes) }
                    ?: throw RecoveryStop("The dry-run TXT could not be saved.")
                val readBack = context.contentResolver.openInputStream(target)?.use { readRecoveryInput(it, bytes.size) }
                if (readBack == null || !readBack.contentEquals(bytes)) throw RecoveryStop("The dry-run TXT did not read back correctly.")
                bytes.recoverySha256()
            }, done = { savedDryRunSha = it })
        }
    }

    val importReport = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        if (result.resultCode == Activity.RESULT_OK && uri != null && queueIdle) {
            val trustedSha = sha
            runStep(work = {
                val bytes = context.contentResolver.openInputStream(localDocument(uri))?.use { readRecoveryInput(it, 4 * 1024 * 1024) }
                    ?: throw RecoveryStop("The report could not be opened.")
                val report = try { parseReviewedDownloadReport(bytes, trustedSha) }
                catch (_: Exception) { throw RecoveryStop("The file does not match the reviewed SHA-256 or supported exact-marker report format.") }
                ReviewedDownloadRecovery(context, report)
            }, done = { writer = it })
        }
    }
    val export = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val uri = result.data?.data
        val recovery = writer
        val baseline = state
        val pass = password.toCharArray()
        password = ""
        if (result.resultCode == Activity.RESULT_OK && uri != null && recovery != null && baseline != null) {
            runStep(work = { job ->
                try {
                    val target = localDocument(uri)
                    val fresh = recovery.preflight { job.ensureActive() }
                    baseline.verifyUnchanged(fresh)
                    val data = recovery.exportPayload(fresh, pass)
                    context.contentResolver.openOutputStream(target, "wt")?.use { it.write(data) }
                        ?: throw RecoveryStop("The encrypted document could not be written.")
                    val readBack = context.contentResolver.openInputStream(target)?.use { readRecoveryInput(it, data.size) }
                    if (readBack == null || !readBack.contentEquals(data)) throw RecoveryStop("The exported backup did not read back correctly.")
                    data.recoverySha256()
                } finally {
                    pass.fill('\u0000')
                }
            }, done = { backupSha = it })
        } else pass.fill('\u0000')
    }

    val recovery = writer
    val report = recovery?.report
    val baseline = state
    val pilot = report?.approved?.singleOrNull { it.number == pilotNumber.toIntOrNull() }
    val pending = preview
    val prior = journal
    val enabled = ready && !busy && !stopped && queueIdle
    val pilotWasWritten = pilot != null && prior != null && !prior.undo && prior.numbers == listOf(pilot.number) &&
        baseline?.index?.contentEquals(prior.after) == true
    val batchWasWritten = report != null && prior != null && !prior.undo && prior.numbers.size > 1 &&
        baseline?.index?.contentEquals(prior.after) == true && baseline.indexed.size == report.approved.size
    val unexplainedJournal = baseline != null && prior != null &&
        !baseline.index.contentEquals(prior.before) && !baseline.index.contentEquals(prior.after)

    AlertDialog(
        onDismissRequest = { if (!busy) onClose() },
        title = { Text("Reviewed download recovery") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 440.dp).verticalScroll(rememberScrollState())) {
                if (!ready) Text("Waiting for the ordinary Downloads refresh to finish…")
                if (ready) Text("Maintenance on. Ordinary Downloads refresh is paused.")
                if (!queueIdle) {
                    Text("Pause the download queue and wait until it is idle before continuing.")
                    if (!DownloadQueue.paused) TextButton(enabled = ready && !busy, onClick = {
                        DownloadService.start(context, DownloadService.ACTION_PAUSE)
                    }) { Text("Pause download queue") }
                }
                if (message.isNotEmpty()) Text(message)
                if (report == null) {
                    TextButton(enabled = enabled, onClick = {
                        freshDryRun = null
                        savedDryRunSha = ""
                        runStep(work = { job -> generateReviewedDownloadDryRun(context) { job.ensureActive() } },
                            done = { freshDryRun = it })
                    }) { Text("Generate fresh recovery dry-run") }
                    freshDryRun?.let { fresh ->
                        Text("${fresh.entries.size} complete unlinked folders · ${fresh.proposedCount} proposed · ${fresh.reviewCount} need review")
                        TextButton(enabled = enabled, onClick = {
                            saveDryRun.launch(recoveryDocument(Intent.ACTION_CREATE_DOCUMENT, "text/plain",
                                "Yomu-recovery-dry-run-${System.currentTimeMillis()}.txt"))
                        }) { Text("Save fresh dry-run TXT") }
                    }
                    if (savedDryRunSha.isNotEmpty()) SelectionContainer {
                        Text("Saved dry-run SHA-256: $savedDryRunSha")
                    }
                    Text("Enter the reviewed report's SHA-256 from your plan. Use the original TXT saved on this device.")
                    OutlinedTextField(sha, { sha = it.take(64) }, label = { Text("Reviewed SHA-256") }, singleLine = true)
                    TextButton(enabled = enabled && sha.matches(Regex("[0-9a-fA-F]{64}")), onClick = {
                        importReport.launch(recoveryDocument(Intent.ACTION_OPEN_DOCUMENT, "*/*"))
                    }) { Text("Choose original dry-run TXT") }
                } else {
                    Text("${report.approved.size} exact approved rows · ${report.excludedPaths.size} excluded folders")
                    if (baseline == null || stopped) TextButton(enabled = ready && !busy && queueIdle, onClick = {
                        runStep(work = { job -> recovery.preflight { job.ensureActive() }.let { it to recovery.latestJournal(it) } }, done = {
                            state = it.first
                            journal = it.second
                            stopped = false
                            preview = null
                            verifiedPilot = false
                            previewPage = null
                            exportChecked = false
                            backupSha = ""
                        })
                    }) { Text("Check current files and recovery journal (read only)") }
                    if (baseline != null) {
                        SelectionContainer {
                            Text("Live index: ${baseline.index.recoverySha256()}\nPath index: ${baseline.paths.recoverySha256()}")
                        }
                        Text("${baseline.indexed.size} approved rows currently indexed and complete.")
                        if (prior != null) Text(when {
                            unexplainedJournal -> "The index changed after the last recovery journal. Do not apply more rows. An undo can only reverse unchanged journaled rows."
                            baseline.index.contentEquals(prior.after) -> "The latest journal matches the live index."
                            else -> "The latest journal's write did not land or has been undone."
                        })
                        if (batchWasWritten || finished) {
                            Text("All approved rows verified in the original folders. Reopen recovery after restarting to verify again without legacy rescan.")
                            if (batchWasWritten && !finished) {
                                val sampleRows = report.approved.distinctBy { it.sourceId }
                                Text("Spot-check a saved page from each of the ${sampleRows.size} sources before ending maintenance.")
                                sampleRows.forEach { row ->
                                    val previewed = row.sourceId in sampledSourceIds
                                    TextButton(enabled = enabled, onClick = {
                                        runStep(work = { verifyRecoveryPage(row) }, done = {
                                            sourceSample = row.sourceId to it
                                            sampledSourceIds = sampledSourceIds + row.sourceId
                                        })
                                    }) { Text("${if (previewed) "Checked" else "Open offline"}: ${row.relativePath.substringBefore('/')}") }
                                }
                                sourceSample?.let { (source, page) ->
                                    Image(page.asImageBitmap(), "Saved page for $source", Modifier.fillMaxWidth().heightIn(max = 200.dp))
                                }
                                Checkbox(restartedChecked, { restartedChecked = it }, enabled = !busy)
                                Text("I restarted Yomu, rechecked the index, and approved returning to normal Downloads refresh.")
                                TextButton(enabled = enabled && restartedChecked && sampledSourceIds.size == sampleRows.size, onClick = {
                                    runStep(stopOnFailure = true, work = { job -> recovery.markVerified(baseline) { job.ensureActive() } },
                                        done = { message = "Verified. Close this screen to return to normal Downloads refresh." })
                                }) { Text("Accept verified recovery and end maintenance") }
                            }
                        }
                        if (!stopped && !unexplainedJournal && !batchWasWritten && !finished) {
                            OutlinedTextField(pilotNumber, { pilotNumber = it.filter(Char::isDigit).take(6); preview = null; verifiedPilot = false; previewPage = null },
                                label = { Text("Approved pilot row number") }, singleLine = true)
                            pilot?.let { Text("Pilot #${it.number}: ${it.relativePath}") }
                            Checkbox(settingsChecked, { settingsChecked = it }, enabled = !busy)
                            Text("I created and verified a fresh password-protected Yomu settings backup and kept it separately.")
                            if (backupSha.isEmpty()) {
                                OutlinedTextField(password, { password = it }, label = { Text("Index backup password") },
                                    singleLine = true, visualTransformation = PasswordVisualTransformation())
                                TextButton(enabled = enabled && settingsChecked && password.length >= BackupEnvelope.MIN_PASSWORD_LENGTH, onClick = {
                                    export.launch(recoveryDocument(Intent.ACTION_CREATE_DOCUMENT, "application/json",
                                        "Yomu-download-index-backup-${System.currentTimeMillis()}.json"))
                                }) { Text("Create and verify encrypted copy of both indexes") }
                            } else {
                                SelectionContainer { Text("Verified export SHA-256: $backupSha") }
                                Checkbox(exportChecked, { exportChecked = it }, enabled = !busy)
                                Text("I kept the verified export outside the app and have reviewed the checks above.")
                            }
                            val approvalReady = enabled && settingsChecked && exportChecked && pilot != null
                            if (pilotWasWritten) {
                                TextButton(enabled = enabled, onClick = {
                                    runStep(work = { verifyRecoveryPage(pilot) }, done = { previewPage = it })
                                }) { Text("Open saved pilot page offline (read only)") }
                                previewPage?.let {
                                    Image(it.asImageBitmap(), "Verified offline pilot page", Modifier.fillMaxWidth().heightIn(max = 200.dp))
                                    Checkbox(verifiedPilot, { verifiedPilot = it }, enabled = !busy)
                                    Text("I checked the saved page and have separate approval to proceed with the remaining rows.")
                                }
                            }
                            if (pending == null && pilot != null) {
                                TextButton(enabled = approvalReady && (!pilotWasWritten || verifiedPilot), onClick = {
                                    val rows = if (pilotWasWritten) report.approved.map { it.number }.filterNot { it == pilot.number }
                                        else listOf(pilot.number)
                                    runStep(work = { previewReviewedDownloadWrite(baseline, rows) }, done = { preview = it })
                                }) { Text(if (pilotWasWritten) "Preview remaining rows" else "Preview one-row pilot") }
                            }
                            if (pending != null) {
                                val changed = pending.patch.edits.map { it.id }.toSet()
                                SelectionContainer {
                                    Column {
                                        Text("Before ${pending.checkpoint.index.recoverySha256()}\nAfter ${pending.patch.bytes.recoverySha256()}")
                                        Text("${changed.size} to link; ${pending.patch.alreadyLinked} already linked. No other records will change.")
                                        report.approved.filter { it.number in pending.numbers }.forEach { row ->
                                            val record = pending.checkpoint.records.getValue(row.number)
                                            val edit = pending.patch.edits.singleOrNull { it.id == row.chapterId }
                                            Text("#${row.number} · ${row.relativePath}")
                                            Text(if (edit == null) "Already linked" else
                                                "${if (edit.before == null) "Add record" else "Fill blank ownership"}: " +
                                                    "${record.title} · ${record.chapterName} · ${record.sourceId} · ${record.seriesId}")
                                        }
                                    }
                                }
                                TextButton(enabled = approvalReady && (pending.numbers.size == 1 && !pilotWasWritten || verifiedPilot), onClick = {
                                    runStep(stopOnFailure = true, work = { job ->
                                        recovery.apply(pending, pilot!!.number, backupSha) { job.ensureActive() }.let { it to recovery.latestJournal(it) }
                                    }, done = {
                                        state = it.first
                                        journal = it.second
                                        preview = null
                                        finished = pending.numbers.size > 1
                                        exportChecked = false
                                        backupSha = ""
                                        message = "Verified ${pending.patch.edits.size} linked, ${pending.patch.alreadyLinked} already linked; 0 skipped, 0 failed."
                                    })
                                }) { Text(if (pilotWasWritten) "Confirm remaining write" else "Confirm pilot write only") }
                            }
                        }
                        if (prior != null && ((prior.undo && baseline.index.contentEquals(prior.after)) ||
                                !prior.undo && baseline.index.contentEquals(prior.before) && pilot?.number?.let { it in prior.numbers } == true)) {
                            TextButton(enabled = enabled, onClick = {
                                runStep(stopOnFailure = true, work = { job -> recovery.markVerified(baseline) { job.ensureActive() } },
                                    done = { message = "Verified. Close to resume ordinary refresh." })
                            }) { Text("Confirm end maintenance without applying more rows") }
                        }
                        if (prior != null && !prior.undo && prior.edits.isNotEmpty() && !baseline.index.contentEquals(prior.before)) {
                            Text("Undo is a separate write. It uses the verified before-copy or reverses only unchanged rows from the last journal.")
                            TextButton(enabled = enabled, onClick = {
                                runStep(stopOnFailure = true, work = { job ->
                                    recovery.undo(prior) { job.ensureActive() }
                                    recovery.preflight { job.ensureActive() }.let { it to recovery.latestJournal(it) }
                                }, done = {
                                    state = it.first
                                    journal = it.second
                                    preview = null
                                    finished = false
                                    message = "Undo verified. Saved pages and markers are unchanged."
                                })
                            }) { Text("Confirm undo of last recovery write") }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = onClose) { Text("Close") } },
    )
}
