package com.mangareader.app

import android.content.Context
import android.net.Uri
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.ExistingPeriodicWorkPolicy
import androidx.work.ListenableWorker
import androidx.work.PeriodicWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.TimeUnit

/**
 * Backup and restore.
 *
 * **What a backup is here: the app's user settings and library state from SharedPreferences.** That reads
 * like laziness and isn't. This app has no database — [Library], [Categories],
 * [History], [ReadState], [SourceManager], [ExtensionRepos], [SourcePrefs] and
 * [ReaderPrefs] are all JSON strings or scalars in one store called
 * `manga_reader`, and each installed extension's own settings are in a
 * `source_<id>` store written by [SourceSettings]. Copying those files copies
 * the library, the categories, the read flags, every resume position, the
 * reader settings, the theme, the pinned sources, the hidden languages, the
 * repo list and the per-source logins, with no per-model serialiser to write
 * and — more to the point — no per-model serialiser to forget to update the
 * next time a field is added. Mihon needs a schema because it has a database
 * with foreign keys; this doesn't.
 *
 * The cost is that a backup is only portable to this app, and that the format
 * has to survive a pref key being renamed. [VERSION] is here for the second
 * one. Restore drops anything it doesn't recognise rather than failing.
 *
 * **Files on disk are encrypted** ([BackupEnvelope]): manual backups with a
 * user password (portable), automatic ones with a Keystore key that belongs to
 * this installation ([BackupDeviceKey]). Older unencrypted backups still
 * restore, behind a warning.
 *
 * **Downloaded chapters are not in it.** They're page images under `filesDir`,
 * measured in gigabytes, and a backup that big isn't a backup. What is included
 * is the chapter *lists*, so a restored library opens offline; the pages come
 * back by downloading them again.
 */
internal object Backup {

    /** Bumped when the payload shape changes, not when a pref key is added. */
    private const val VERSION = 1

    private const val APP_PREFS = "manga_reader"

    /**
     * Device-local and worker-owned preferences deliberately left out of the payload.
     *
     * The storage path is tied to one phone or SD card. Backup timestamps and
     * the last-attempt outcome describe this installation's own worker history,
     * not portable app settings. Restore keeps the current device's values.
     */
    private const val KEY_FREQUENCY = "backup_frequency_hours"
    private const val KEY_LAST = "backup_last_at"
    private const val KEY_ATTEMPT = "backup_last_attempt_at"
    private const val KEY_OUTCOME = "backup_last_attempt_succeeded"
    private const val KEY_FAILURE = "backup_last_failure"

    /** How many automatic backups are kept in the folder before the oldest go. */
    private const val KEEP = 5

    private const val WORK_NAME = "auto_backup"

    private fun withoutDeviceLocalPreferences(store: String, entries: JSONObject): JSONObject {
        if (store != APP_PREFS) return entries
        return JSONObject(entries.toString()).apply {
            backupLocalOnlyPreferenceKeys.forEach { remove(it) }
        }
    }

    // ---------- settings ----------

    /**
     * Where automatic backups land: a `backups` folder beside the chapters,
     * inside whatever [StorageLocation] resolves to.
     *
     * This used to be its own SAF tree with its own picker, which meant two
     * "storage location" settings that could disagree. One folder holding both
     * is what the user was asking for and one less thing to keep in sync — and
     * with the location now a real path, a backup is an ordinary file write
     * rather than a document-provider transaction.
     */
    fun backupsDir(context: Context): File =
        File(StorageLocation.base(context), StorageLocation.BACKUPS)

    fun frequency(context: Context): BackupFrequency =
        BackupFrequency.from(prefs(context).getInt(KEY_FREQUENCY, 0))

    fun setFrequency(context: Context, value: BackupFrequency) {
        prefs(context).edit().putInt(KEY_FREQUENCY, value.hours).apply()
        schedule(context, value)
    }

    /** Epoch millis of the last successful automatic backup, or 0. */
    fun lastBackupAt(context: Context): Long = prefs(context).getLong(KEY_LAST, 0L)

    fun lastAttemptAt(context: Context): Long = prefs(context).getLong(KEY_ATTEMPT, 0L)

    fun lastAttemptSucceeded(context: Context): Boolean =
        prefs(context).getBoolean(KEY_OUTCOME, false)

    /** Coarse category of the last failed attempt; null after a success. */
    fun lastFailure(context: Context): AutomaticBackupFailure? =
        AutomaticBackupFailure.from(prefs(context).getString(KEY_FAILURE, null))

    // ---------- scheduling ----------

    /**
     * WorkManager rather than a check on app start.
     *
     * A launch-time check would be a third of the code and would make the label
     * on the settings row false: "every 12 hours" would mean "the next time you
     * happen to open the app", which for the fortnight you don't open it means
     * no backup at all — exactly the fortnight in which losing the library
     * hurts. WorkManager persists its own schedule across reboots and app
     * updates, so nothing here has to re-arm it.
     */
    fun schedule(context: Context, value: BackupFrequency) {
        val manager = WorkManager.getInstance(context.applicationContext)
        if (value.hours <= 0) {
            manager.cancelUniqueWork(WORK_NAME)
            return
        }
        val request = PeriodicWorkRequestBuilder<AutoBackupWorker>(
            value.hours.toLong(),
            TimeUnit.HOURS
        )
            // Writing a few hundred KB shouldn't wake a phone that's nearly flat.
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).build())
            .build()
        manager.enqueueUniquePeriodicWork(
            WORK_NAME,
            ExistingPeriodicWorkPolicy.UPDATE,
            request
        )
    }

    // ---------- writing ----------

    /** The whole payload as JSON text. Small enough to hold in memory. */
    fun payload(context: Context): String {
        val stores = JSONObject()
        BackupCodec.storeNames(context, APP_PREFS).forEach { name ->
            val map = context.applicationContext
                .getSharedPreferences(name, Context.MODE_PRIVATE)
                .all
            stores.put(name, BackupCodec.encode(map, skip = if (name == APP_PREFS) backupLocalOnlyPreferenceKeys else emptySet()))
        }
        return JSONObject()
            .put("version", VERSION)
            .put("app", BuildConfig.VERSION_NAME)
            .put("createdAt", System.currentTimeMillis())
            .put("stores", stores)
            .toString()
    }

    /**
     * Manual "Create backup": writes a password-encrypted file the user picked.
     *
     * The payload includes `source_<id>` stores, which can hold source logins,
     * so it is never written unencrypted. The password is used only to derive
     * the key; it is never stored or logged. [password] is wiped afterwards.
     */
    fun writeTo(context: Context, uri: Uri, password: CharArray): Result<Unit> = runCatching {
        try {
            val plaintext = payload(context).toByteArray(Charsets.UTF_8)
            val bytes = BackupEnvelope.encryptWithPassword(plaintext, password)
            plaintext.fill(0)
            // Prove the file can be read back with the same password before
            // reporting success.
            BackupVerification.open(bytes, password)
            context.contentResolver.openOutputStream(uri, "wt")
                ?.use { it.write(bytes) }
                ?: error("Couldn't open the file for writing")
        } finally {
            password.fill('\u0000')
        }
    }

    /** Opens one automatic archive with this installation's Keystore key (legacy plain files pass through). */
    fun openAutomaticArchive(bytes: ByteArray): ValidatedYomuBackup =
        BackupVerification.open(bytes, password = null, deviceKey = BackupDeviceKey::existing)

    /** Reads only the protection mode of a picked file, so the UI knows whether to ask for a password. */
    fun protectionOf(context: Context, uri: Uri): Result<BackupProtection> = runCatching {
        val bytes = context.contentResolver.openInputStream(uri)
            ?.use { BackupVerification.readBounded(it) }
            ?: error("Couldn't open the file")
        BackupEnvelope.protectionOf(bytes)
    }

    private fun openFrom(context: Context, uri: Uri, password: CharArray?): ValidatedYomuBackup {
        val bytes = context.contentResolver.openInputStream(uri)
            ?.use { BackupVerification.readBounded(it) }
            ?: error("Couldn't open the file")
        return BackupVerification.open(bytes, password, BackupDeviceKey::existing)
    }

    /**
     * One automatic backup into the chosen folder, oldest pruned.
     *
     * Returns false rather than throwing when there's no folder set or the
     * grant has been revoked — both are states the worker should stop retrying
     * on, because no amount of retrying fixes them.
     */
    fun runAutomatic(context: Context): Boolean {
        val attemptAt = System.currentTimeMillis()
        val failure: AutomaticBackupFailure? = run {
            val folder = runCatching { backupsDir(context) }.getOrNull()
                ?: return@run AutomaticBackupFailure.STORAGE
            if (!runCatching { StorageLocation.ensureWritable(folder) }.getOrDefault(false)) {
                return@run AutomaticBackupFailure.STORAGE
            }
            // Encrypted with this installation's Keystore key: no password
            // prompt for a background job, but readable only by this install.
            val key = runCatching { BackupDeviceKey.getOrCreate() }.getOrNull()
                ?: return@run AutomaticBackupFailure.ENCRYPTION
            val plaintext = runCatching { payload(context).toByteArray(Charsets.UTF_8) }.getOrNull()
                ?: return@run AutomaticBackupFailure.DATA
            val encrypted = runCatching { BackupEnvelope.encryptWithKey(plaintext, key) }.getOrNull()
            plaintext.fill(0)
            if (encrypted == null) return@run AutomaticBackupFailure.ENCRYPTION
            val saved = runCatching {
                AutomaticBackupFileWriter.writeVerified(
                    folder = folder,
                    bytes = encrypted,
                    timestamp = attemptAt,
                    keep = KEEP,
                    decode = { BackupEnvelope.open(it, password = null, deviceKey = { key }) },
                )
            }.getOrDefault(false)
            if (saved) null else AutomaticBackupFailure.WRITE
        }
        val saved = failure == null

        // Commit the outcome so the settings screen can distinguish a missed
        // backup from an old success, and say why. Do not overwrite the
        // last-good timestamp on failure. Only a coarse category key is stored:
        // no paths, source settings or error details.
        val editor = prefs(context).edit()
            .putLong(KEY_ATTEMPT, attemptAt)
            .putBoolean(KEY_OUTCOME, saved)
        if (saved) editor.putLong(KEY_LAST, attemptAt).remove(KEY_FAILURE) else editor.putString(KEY_FAILURE, failure!!.key)
        editor.apply()
        return saved
    }

    // ---------- reading ----------

    /**
     * Replaces every store with the backup's, and returns how many keys landed.
     *
     * `commit()`, not `apply()`: the caller restarts the Activity on the next
     * line, and an `apply()` is only promised to reach disk eventually.
     * Clearing first is what makes a restore a restore — merging would leave a
     * series in the library that the backup had deleted.
     */
    fun verifyFrom(context: Context, uri: Uri, password: CharArray? = null): Result<BackupVerificationReport> = runCatching {
        openFrom(context, uri, password).report
    }

    /**
     * Read-only impact preview. Never applies, clears, or rewrites preferences.
     * Only backup-listed stores are compared; device-local and worker-owned values stay local.
     * The final restore revalidates the complete file and its fingerprint.
     */
    fun previewFrom(context: Context, uri: Uri, password: CharArray? = null): Result<BackupRestorePreview> = runCatching {
        replacementPreview(context, openFrom(context, uri, password))
    }

    fun previewRestoreModesFrom(context: Context, uri: Uri, password: CharArray? = null): Result<NativeRestoreModesPreview> = runCatching {
        val verified = openFrom(context, uri, password)
        val replacement = replacementPreview(context, verified)
        val additive = runCatching { previewNativeAdditiveRestore(context, verified.stores.getValue(APP_PREFS)) }
            .getOrNull()
        NativeRestoreModesPreview(replacement, additive)
    }

    fun addMissingFrom(
        context: Context,
        uri: Uri,
        expected: BackupVerificationReport,
        reviewed: NativeAdditiveRestorePlan,
        selection: NativeRestoreSelection,
        password: CharArray? = null,
    ): Result<NativeRestoreApplied> = runCatching {
        val verified = openFrom(context, uri, password)
        require(verified.report.fingerprint == expected.fingerprint && verified.report.protection == expected.protection) {
            "The backup file changed since verification. Review it again before adding anything."
        }
        applyNativeAdditiveRestore(context, verified.stores.getValue(APP_PREFS), reviewed, selection)
    }

    private fun replacementPreview(context: Context, verified: ValidatedYomuBackup): BackupRestorePreview {
        val localState = verified.stores.keys.associateWith { name ->
            context.applicationContext
                .getSharedPreferences(name, Context.MODE_PRIVATE).all.toMap()
        }
        val current = localState.mapValues { (name, values) ->
            BackupCodec.encode(
                values,
                skip = if (name == APP_PREFS) backupLocalOnlyPreferenceKeys else emptySet(),
            )
        }
        val impactArchive = verified.stores.mapValues { (name, entries) ->
            withoutDeviceLocalPreferences(name, entries)
        }
        return BackupRestorePreview(
            report = verified.report,
            impact = calculateBackupRestoreImpact(impactArchive, current),
            currentStateFingerprint = backupLocalStateFingerprint(localState),
        )
    }

    fun restoreFrom(
        context: Context,
        uri: Uri,
        expectedFingerprint: String? = null,
        expectedCurrentStateFingerprint: String? = null,
        password: CharArray? = null,
        /** Android device tests can simulate an interruption after a prior store commits. */
        beforeStoreCommit: (String) -> Unit = {},
    ): Result<Int> = runCatching {
        // Decrypted and fully validated before anything local is touched.
        val verified = openFrom(context, uri, password)
        if (expectedFingerprint != null) {
            require(verified.report.fingerprint == expectedFingerprint) {
                "The backup file changed since verification. Inspect it again before restoring."
            }
        }
        val accepted = verified.stores.mapValues { (name, entries) ->
            withoutDeviceLocalPreferences(name, entries)
        }

        // Capture a complete in-memory snapshot before the first destructive write.
        // If a later store fails, restore all touched stores, including the one
        // whose commit failed. This is a best-effort rollback, not a transaction
        // across Android SharedPreferences files or a power-loss guarantee.
        val original = accepted.keys.associateWith { name ->
            context.applicationContext.getSharedPreferences(name, Context.MODE_PRIVATE)
                .all.toMap()
        }
        // Device-local paths and worker-owned backup status belong to this install.
        val localDevicePreferences = original[APP_PREFS].orEmpty()
            .filterKeys { it in backupLocalOnlyPreferenceKeys }
        if (expectedCurrentStateFingerprint != null) {
            require(backupLocalStateFingerprint(original) == expectedCurrentStateFingerprint) {
                "Local settings changed since preview. Review the backup impact again before restoring."
            }
        }
        var restored = 0
        val touched = mutableListOf<String>()
        try {
            accepted.entries.sortedWith(compareBy { it.key != APP_PREFS })
                .forEach { (name, entries) ->
                val editor = context.applicationContext
                    .getSharedPreferences(name, Context.MODE_PRIVATE)
                    .edit()
                touched += name
                beforeStoreCommit(name)
                editor.clear()
                val written = BackupCodec.decodeInto(editor, entries)
                if (name == APP_PREFS) BackupCodec.writeValues(editor, localDevicePreferences)
                check(editor.commit()) { "Could not write backup settings." }
                restored += written
            }
        } catch (failure: Exception) {
            val rollbackFailures = mutableListOf<String>()
            touched.asReversed().forEach { name ->
                val reverted = runCatching {
                    val editor = context.applicationContext
                        .getSharedPreferences(name, Context.MODE_PRIVATE).edit()
                    editor.clear()
                    BackupCodec.writeValues(editor, original.getValue(name))
                    check(editor.commit()) { "Could not roll back backup settings." }
                }
                if (reverted.isFailure) rollbackFailures += name
            }
            if (rollbackFailures.isNotEmpty()) {
                error("Restore failed and some settings could not be rolled back: " +
                    rollbackFailures.joinToString(", "))
            }
            throw failure
        }

        // The frequency came out of the backup; the schedule has to be re-armed
        // to match it, or the restored setting is a label with nothing behind it.
        schedule(context, frequency(context))
        restored
    }


}
