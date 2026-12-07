package com.mangareader.app

import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

class BackupEnvelopeTest {
    // The minimum allowed count keeps the suite fast; production uses DEFAULT_ITERATIONS.
    private val fast = BackupEnvelope.MIN_ITERATIONS
    private val password = "correct horse battery".toCharArray()

    private fun legacyBackup(secret: String = "hunter2"): ByteArray = JSONObject()
        .put("version", 1).put("app", "0.339").put("createdAt", 1L)
        .put(
            "stores",
            JSONObject()
                .put("manga_reader", JSONObject().put("theme", JSONObject().put("t", "s").put("v", "dark")))
                .put("source_42", JSONObject().put("password", JSONObject().put("t", "s").put("v", secret))),
        ).toString().toByteArray()

    private fun aesKey(): SecretKey = KeyGenerator.getInstance("AES").apply { init(256) }.generateKey()

    private inline fun <reified T : Throwable> expect(block: () -> Unit) {
        try {
            block()
            fail("expected ${T::class.java.simpleName}")
        } catch (e: Throwable) {
            if (e !is T) throw AssertionError("expected ${T::class.java.simpleName}, got $e", e)
        }
    }

    private fun mutate(envelope: ByteArray, edit: (JSONObject) -> Unit): ByteArray =
        JSONObject(String(envelope)).also(edit).toString().toByteArray()

    // ---------- PBKDF2 ----------

    @Test fun pbkdf2MatchesPublishedSha256Vectors() {
        // RFC 7914 §11 / widely published PBKDF2-HMAC-SHA256 vectors.
        fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
        assertEquals(
            "120fb6cffcf8b32c43e7225256c4f837a86548c92ccc35480805987cb70be17b",
            hex(BackupEnvelope.deriveKey("password".toCharArray(), "salt".toByteArray(), 1)),
        )
        assertEquals(
            "c5e478d59288c841aa530db6845c4c8d962893a001ce4e11a4963873aa98134a",
            hex(BackupEnvelope.deriveKey("password".toCharArray(), "salt".toByteArray(), 4096)),
        )
        assertEquals(
            "55ac046e56e3089fec1691c22544b605f94185216dde0465e68b9d57c20dacbc49ca9cccf179b645991664b39d77ef317c71b845b1e30bd509112041d3a19783",
            hex(BackupEnvelope.deriveKey("passwd".toCharArray(), "salt".toByteArray(), 1, length = 64)),
        )
    }

    @Test fun pbkdf2AgreesWithJcaForNonAsciiPasswords() {
        val pw = "pässwörd-كلمة-🔐".toCharArray()
        val salt = ByteArray(16) { it.toByte() }
        val jca = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256")
            .generateSecret(PBEKeySpec(pw, salt, 1000, 256)).encoded
        assertArrayEquals(jca, BackupEnvelope.deriveKey(pw, salt, 1000))
    }

    // ---------- password envelopes ----------

    @Test fun passwordRoundTripRestoresExactPlaintext() {
        val plain = legacyBackup()
        val sealed = BackupEnvelope.encryptWithPassword(plain, password, iterations = fast)
        assertEquals(BackupProtection.PASSWORD, BackupEnvelope.protectionOf(sealed))
        assertArrayEquals(plain, BackupEnvelope.open(sealed, password) { null })
    }

    @Test fun ciphertextDoesNotContainSecretsOrStoreNames() {
        val sealed = String(BackupEnvelope.encryptWithPassword(legacyBackup("hunter2"), password, iterations = fast))
        assertFalse(sealed.contains("hunter2"))
        assertFalse(sealed.contains("source_42"))
        assertFalse(sealed.contains("manga_reader"))
    }

    @Test fun saltAndNonceAreUniquePerBackup() {
        val a = JSONObject(String(BackupEnvelope.encryptWithPassword(legacyBackup(), password, iterations = fast)))
        val b = JSONObject(String(BackupEnvelope.encryptWithPassword(legacyBackup(), password, iterations = fast)))
        assertNotEquals(a.getJSONObject("kdf").getString("salt"), b.getJSONObject("kdf").getString("salt"))
        assertNotEquals(a.getString("nonce"), b.getString("nonce"))
        assertNotEquals(a.getString("ciphertext"), b.getString("ciphertext"))
    }

    @Test fun storesTheIterationCountSoItCanBeRaisedLater() {
        val sealed = JSONObject(String(BackupEnvelope.encryptWithPassword(legacyBackup(), password, iterations = 123_456)))
        assertEquals(123_456, sealed.getJSONObject("kdf").getInt("iterations"))
        assertEquals(600_000, BackupEnvelope.DEFAULT_ITERATIONS)
    }

    @Test fun wrongPasswordIsRejected() {
        val sealed = BackupEnvelope.encryptWithPassword(legacyBackup(), password, iterations = fast)
        expect<BackupDecryptionException> { BackupEnvelope.open(sealed, "wrong password!".toCharArray()) { null } }
    }

    @Test fun missingPasswordIsReportedAsRequired() {
        val sealed = BackupEnvelope.encryptWithPassword(legacyBackup(), password, iterations = fast)
        expect<BackupPasswordRequiredException> { BackupEnvelope.open(sealed, null) { null } }
    }

    @Test fun shortPasswordsAreRefusedWhenCreating() {
        expect<IllegalArgumentException> {
            BackupEnvelope.encryptWithPassword(legacyBackup(), "short".toCharArray(), iterations = fast)
        }
    }

    @Test fun tamperedCiphertextIsRejected() {
        val sealed = BackupEnvelope.encryptWithPassword(legacyBackup(), password, iterations = fast)
        val tampered = mutate(sealed) { root ->
            val bytes = root.getString("ciphertext").decodeBase64()!!.toByteArray()
            bytes[bytes.size / 2] = (bytes[bytes.size / 2].toInt() xor 1).toByte()
            root.put("ciphertext", bytes.toByteString().base64())
        }
        expect<BackupDecryptionException> { BackupEnvelope.open(tampered, password) { null } }
    }

    @Test fun everyAuthenticatedHeaderFieldDetectsTampering() {
        val sealed = BackupEnvelope.encryptWithPassword(legacyBackup(), password, iterations = fast)
        val other = JSONObject(String(BackupEnvelope.encryptWithPassword(legacyBackup(), password, iterations = fast)))
        val edits: List<(JSONObject) -> Unit> = listOf(
            { it.put("nonce", other.getString("nonce")) },
            { it.getJSONObject("kdf").put("salt", other.getJSONObject("kdf").getString("salt")) },
            { it.getJSONObject("kdf").put("iterations", fast + 1) },
        )
        edits.forEach { edit ->
            expect<BackupDecryptionException> { BackupEnvelope.open(mutate(sealed, edit), password) { null } }
        }
    }

    @Test fun downgradedOrHostileKdfSettingsAreRefusedBeforeDerivation() {
        val sealed = BackupEnvelope.encryptWithPassword(legacyBackup(), password, iterations = fast)
        listOf(1, BackupEnvelope.MIN_ITERATIONS - 1, Int.MAX_VALUE).forEach { n ->
            expect<BackupEnvelopeFormatException> {
                BackupEnvelope.open(mutate(sealed) { it.getJSONObject("kdf").put("iterations", n) }, password) { null }
            }
        }
    }

    @Test fun truncatedOrDamagedEnvelopesAreRejected() {
        val sealed = BackupEnvelope.encryptWithPassword(legacyBackup(), password, iterations = fast)
        expect<BackupEnvelopeFormatException> { BackupEnvelope.open(sealed.copyOf(sealed.size / 2), password) { null } }
        expect<BackupEnvelopeException> { BackupEnvelope.open(mutate(sealed) { it.put("ciphertext", "AAAA") }, password) { null } }
        expect<BackupEnvelopeFormatException> { BackupEnvelope.open(mutate(sealed) { it.put("nonce", "!!!") }, password) { null } }
        expect<BackupEnvelopeFormatException> { BackupEnvelope.open(mutate(sealed) { it.remove("kdf") }, password) { null } }
    }

    @Test fun newerOrUnknownFormatsAreRefused() {
        val sealed = BackupEnvelope.encryptWithPassword(legacyBackup(), password, iterations = fast)
        expect<BackupEnvelopeFormatException> { BackupEnvelope.open(mutate(sealed) { it.put("yomuEncryptedBackup", 2) }, password) { null } }
        expect<BackupEnvelopeFormatException> { BackupEnvelope.open(mutate(sealed) { it.put("cipher", "AES-128-CBC") }, password) { null } }
        expect<BackupEnvelopeFormatException> { BackupEnvelope.protectionOf(mutate(sealed) { it.put("protection", "magic") }) }
    }

    // ---------- device-key envelopes ----------

    @Test fun deviceKeyRoundTrip() {
        val key = aesKey()
        val sealed = BackupEnvelope.encryptWithKey(legacyBackup(), key)
        assertEquals(BackupProtection.DEVICE, BackupEnvelope.protectionOf(sealed))
        assertArrayEquals(legacyBackup(), BackupEnvelope.open(sealed, null) { key })
    }

    @Test fun deviceBackupFromAnotherInstallationCannotBeOpened() {
        val sealed = BackupEnvelope.encryptWithKey(legacyBackup(), aesKey())
        expect<BackupDeviceKeyUnavailableException> { BackupEnvelope.open(sealed, null) { null } }
        expect<BackupDecryptionException> { BackupEnvelope.open(sealed, null) { aesKey() } }
    }

    @Test fun protectionModeCannotBeSwitchedToBypassTheKey() {
        val key = aesKey()
        val sealed = BackupEnvelope.encryptWithKey(legacyBackup(), key)
        // Relabelling a device backup as password-protected must not decrypt.
        val relabelled = mutate(sealed) {
            it.put("protection", "password")
            it.put("kdf", JSONObject().put("name", "PBKDF2-HMAC-SHA256").put("iterations", fast).put("salt", "AAAAAAAAAAAAAAAAAAAAAA=="))
        }
        expect<BackupDecryptionException> { BackupEnvelope.open(relabelled, password) { key } }
    }

    // ---------- legacy compatibility and full validation ----------

    @Test fun legacyPlainBackupsPassThroughAndAreFlaggedUnprotected() {
        val legacy = legacyBackup()
        assertEquals(BackupProtection.NONE, BackupEnvelope.protectionOf(legacy))
        assertArrayEquals(legacy, BackupEnvelope.open(legacy, null) { null })
        val report = BackupVerification.open(legacy).report
        assertEquals(BackupProtection.NONE, report.protection)
        assertEquals(2, report.settingCount)
    }

    @Test fun verificationOpensEncryptedBackupsAndKeepsTheirProtection() {
        val sealed = BackupEnvelope.encryptWithPassword(legacyBackup(), password, iterations = fast)
        val opened = BackupVerification.open(sealed, password)
        assertEquals(BackupProtection.PASSWORD, opened.report.protection)
        assertTrue(opened.stores.containsKey("source_42"))
        // Same plaintext, same fingerprint, regardless of how the file was protected.
        assertEquals(BackupVerification.validate(legacyBackup()).report.fingerprint, opened.report.fingerprint)
    }

    @Test fun encryptedNonBackupContentFailsValidation() {
        val sealed = BackupEnvelope.encryptWithPassword("{\"not\":\"a backup\"}".toByteArray(), password, iterations = fast)
        expect<IllegalArgumentException> { BackupVerification.open(sealed, password) }
    }

    @Test fun automaticWriterVerifiesEncryptedFilesAndKeepsOldOnesOnFailure() {
        val dir = Files.createTempDirectory("yomu-enc").toFile()
        try {
            val key = aesKey()
            val sealed = BackupEnvelope.encryptWithKey(legacyBackup(), key)
            assertTrue(
                AutomaticBackupFileWriter.writeVerified(
                    dir, sealed, 1_000L, decode = { BackupEnvelope.open(it, null) { key } },
                ),
            )
            val written = dir.listFiles()!!.single { it.name.endsWith(".json") }
            assertFalse(written.readText().contains("hunter2"))

            // A wrong key (e.g. a rotated Keystore entry) must fail and must not prune.
            assertFalse(
                AutomaticBackupFileWriter.writeVerified(
                    dir, sealed, 2_000L, decode = { BackupEnvelope.open(it, null) { aesKey() } },
                ),
            )
            assertEquals(listOf(written.name), dir.listFiles()!!.filter { it.name.endsWith(".json") }.map(File::getName))

            val audit = auditAutomaticBackupArchives(dir, open = { BackupVerification.open(it, null) { key } })
            assertEquals(1, audit.verified)
            val locked = auditAutomaticBackupArchives(dir, open = { BackupVerification.open(it, null) { null } })
            assertEquals(1, locked.invalid)
            assertTrue(locked.entries.single().reason!!.contains("previous installation"))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test fun passwordProblemsAreExplained() {
        assertEquals(null, backupPasswordProblem("long enough", "long enough"))
        assertTrue(backupPasswordProblem("short", "short")!!.contains("8"))
        assertTrue(backupPasswordProblem("long enough", "different!")!!.contains("match"))
    }

    // ---------- format detection ----------

    @Test fun writerPutsTheMarkerFirst() {
        val env = String(BackupEnvelope.encryptWithKey(legacyBackup(), aesKey()))
        assertTrue(env, env.startsWith("{\"yomuEncryptedBackup\":1,"))
    }

    @Test fun reformattedEnvelopeIsStillRecognised() {
        val key = aesKey()
        val env = BackupEnvelope.encryptWithKey(legacyBackup(), key)
        // Re-serialised with another key order and indentation, as an editor might.
        val pretty = ("\uFEFF\n  " + JSONObject(String(env)).toString(2)).toByteArray()
        assertEquals(BackupProtection.DEVICE, BackupEnvelope.protectionOf(pretty))
        assertArrayEquals(legacyBackup(), BackupEnvelope.open(pretty, null) { key })
    }

    @Test fun legacyBackupMentioningTheMarkerStaysLegacy() {
        val legacy = JSONObject(String(legacyBackup()))
            .put("note", "\"yomuEncryptedBackup\"").toString().toByteArray()
        assertEquals(BackupProtection.NONE, BackupEnvelope.protectionOf(legacy))
        assertArrayEquals(legacy, BackupEnvelope.open(legacy, null) { null })
    }
}
