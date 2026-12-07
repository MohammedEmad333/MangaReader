package com.mangareader.app

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real Android Keystore, ContentResolver and SharedPreferences on the emulator.
 * Uses its own marker key and cache files; restores the marker afterwards.
 */
@RunWith(AndroidJUnit4::class)
class BackupEncryptionDeviceTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val prefs get() = context.getSharedPreferences("manga_reader", Context.MODE_PRIVATE)
    private val marker = "test_encryption_marker"

    private fun withMarker(block: () -> Unit) {
        val before = prefs.getString(marker, null)
        try {
            block()
        } finally {
            val editor = prefs.edit()
            if (before == null) editor.remove(marker) else editor.putString(marker, before)
            editor.commit()
        }
    }

    @Test fun passwordBackupRoundTripAndWrongPasswordLeavesDataUntouched() = withMarker {
        val file = File(context.cacheDir, "encrypted-device-backup.json")
        val uri = Uri.fromFile(file)
        try {
            assertTrue(prefs.edit().putString(marker, "secret-before-backup").commit())
            Backup.writeTo(context, uri, "device test password".toCharArray()).getOrThrow()

            val onDisk = file.readText()
            assertFalse("backup must not contain plaintext values", onDisk.contains("secret-before-backup"))
            assertFalse(onDisk.contains("manga_reader"))
            assertEquals(BackupProtection.PASSWORD, Backup.protectionOf(context, uri).getOrThrow())

            assertTrue(prefs.edit().putString(marker, "changed-after-backup").commit())

            val noPassword = Backup.previewFrom(context, uri)
            assertTrue(noPassword.exceptionOrNull() is BackupPasswordRequiredException)
            val wrong = Backup.restoreFrom(context, uri, password = "not the password".toCharArray())
            assertTrue(wrong.exceptionOrNull() is BackupDecryptionException)
            assertEquals("changed-after-backup", prefs.getString(marker, null))

            val preview = Backup.previewFrom(context, uri, "device test password".toCharArray()).getOrThrow()
            assertEquals(BackupProtection.PASSWORD, preview.report.protection)
            Backup.restoreFrom(
                context, uri,
                expectedFingerprint = preview.report.fingerprint,
                password = "device test password".toCharArray(),
            ).getOrThrow()
            assertEquals("secret-before-backup", prefs.getString(marker, null))
        } finally {
            file.delete()
        }
    }

    @Test fun tamperedEncryptedBackupIsRejectedWithoutChanges() = withMarker {
        val file = File(context.cacheDir, "tampered-device-backup.json")
        val uri = Uri.fromFile(file)
        try {
            assertTrue(prefs.edit().putString(marker, "original").commit())
            Backup.writeTo(context, uri, "device test password".toCharArray()).getOrThrow()
            val text = file.readText()
            val at = text.indexOf("\"ciphertext\":\"") + 20
            val flipped = if (text[at] == 'A') 'B' else 'A'
            file.writeText(text.substring(0, at) + flipped + text.substring(at + 1))
            assertTrue(prefs.edit().putString(marker, "local").commit())

            val result = Backup.restoreFrom(context, uri, password = "device test password".toCharArray())
            assertTrue(result.isFailure)
            assertEquals("local", prefs.getString(marker, null))
        } finally {
            file.delete()
        }
    }

    @Test fun automaticBackupIsEncryptedWithTheKeystoreKey() = withMarker {
        assertTrue(prefs.edit().putString(marker, "auto-backup-value").commit())
        assertTrue(Backup.runAutomatic(context))
        val newest = Backup.backupsDir(context).listFiles()!!
            .filter { it.name.startsWith("yomu_") && it.name.endsWith(".json") }
            .maxBy { it.name }
        val bytes = newest.readBytes()
        assertFalse(String(bytes).contains("auto-backup-value"))
        assertEquals(BackupProtection.DEVICE, BackupEnvelope.protectionOf(bytes))
        val opened = Backup.openAutomaticArchive(bytes)
        assertEquals(BackupProtection.DEVICE, opened.report.protection)
        assertTrue(BackupDeviceKey.existing() != null)
        val audit = auditAutomaticBackupArchives(Backup.backupsDir(context), open = Backup::openAutomaticArchive)
        assertEquals(newest.name, audit.newestVerified?.fileName)
    }

    @Test fun legacyUnencryptedBackupStillRestoresAndIsFlagged() = withMarker {
        val file = File(context.cacheDir, "legacy-device-backup.json")
        try {
            file.writeText(
                """{"version":1,"app":"0.300","stores":{"manga_reader":{"$marker":{"t":"s","v":"legacy"}}}}""",
            )
            val uri = Uri.fromFile(file)
            val preview = Backup.previewFrom(context, uri).getOrThrow()
            assertEquals(BackupProtection.NONE, preview.report.protection)
            assertEquals(1, Backup.restoreFrom(context, uri, preview.report.fingerprint).getOrThrow())
            assertEquals("legacy", prefs.getString(marker, null))
        } finally {
            file.delete()
        }
    }

    @Test fun systemCloudBackupIsDisabled() {
        val flags = context.applicationInfo.flags
        assertEquals(0, flags and ApplicationInfo.FLAG_ALLOW_BACKUP)
    }
}
