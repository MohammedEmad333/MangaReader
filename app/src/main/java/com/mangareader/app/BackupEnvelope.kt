package com.mangareader.app

import okio.ByteString.Companion.decodeBase64
import okio.ByteString.Companion.toByteString
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.CharBuffer
import java.nio.charset.CodingErrorAction
import java.security.GeneralSecurityException
import java.security.SecureRandom
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.Mac
import javax.crypto.SecretKey
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** How a backup file is protected. Legacy and hand-made backups are [NONE]. */
internal enum class BackupProtection { NONE, PASSWORD, DEVICE }

/** Base for every envelope failure. Messages are written for the user and never include file contents. */
internal open class BackupEnvelopeException(message: String) : Exception(message)
internal class BackupPasswordRequiredException :
    BackupEnvelopeException("This backup is password-protected. Enter its password to continue.")
internal class BackupDecryptionException : BackupEnvelopeException(
    "The password is wrong, or the backup file was modified or damaged.",
)
internal class BackupDeviceKeyUnavailableException : BackupEnvelopeException(
    "This automatic backup was encrypted by a previous installation of Yomu on this or another " +
        "device, and its key no longer exists. It cannot be restored here.",
)
internal class BackupEnvelopeFormatException(detail: String) : BackupEnvelopeException(detail)

/**
 * Versioned, authenticated encryption for Yomu backups.
 *
 * File format — a small JSON object, so it is still recognisable as a Yomu
 * backup and survives tools that expect text:
 *
 * ```
 * {
 *   "yomuEncryptedBackup": 1,
 *   "protection": "password" | "device",
 *   "cipher": "AES-256-GCM",
 *   "kdf": { "name": "PBKDF2-HMAC-SHA256", "iterations": N, "salt": b64 },  // password only
 *   "nonce": b64,          // 12 random bytes, unique per file
 *   "ciphertext": b64      // includes the 128-bit GCM tag
 * }
 * ```
 *
 * Every header field is bound into the GCM additional authenticated data, so
 * changing the iteration count, salt, protection mode or nonce makes the tag
 * check fail exactly like changing the ciphertext does. GCM verifies the tag
 * before any plaintext is returned: a modified file yields nothing, not a
 * partially decrypted payload.
 *
 * - **password**: key = PBKDF2-HMAC-SHA256(UTF-8 password, 16-byte random salt,
 *   [DEFAULT_ITERATIONS]). Portable to any device with the password.
 * - **device**: key = an AES-256 key held in Android Keystore on this
 *   installation. No password, but not restorable after the app is
 *   uninstalled or on another device.
 */
internal object BackupEnvelope {
    const val FORMAT_VERSION = 1
    private const val MARKER = "yomuEncryptedBackup"
    private const val CIPHER = "AES-256-GCM"
    private const val KDF = "PBKDF2-HMAC-SHA256"

    /** OWASP's 2023 recommendation for PBKDF2-HMAC-SHA256. Stored per file, so it can be raised later. */
    const val DEFAULT_ITERATIONS = 600_000
    /** Files claiming fewer are rejected as weak/forged; more is refused to bound work on a hostile file. */
    const val MIN_ITERATIONS = 100_000
    const val MAX_ITERATIONS = 10_000_000
    const val MIN_PASSWORD_LENGTH = 8

    private const val SALT_BYTES = 16
    private const val NONCE_BYTES = 12
    private const val TAG_BITS = 128
    private const val KEY_BYTES = 32

    fun protectionOf(bytes: ByteArray): BackupProtection {
        val root = parseEnvelope(bytes) ?: return BackupProtection.NONE
        return when (root.optString("protection")) {
            "password" -> BackupProtection.PASSWORD
            "device" -> BackupProtection.DEVICE
            else -> throw BackupEnvelopeFormatException("This encrypted backup uses an unknown protection mode.")
        }
    }

    fun encryptWithPassword(
        plaintext: ByteArray,
        password: CharArray,
        iterations: Int = DEFAULT_ITERATIONS,
        random: SecureRandom = SecureRandom(),
    ): ByteArray {
        require(password.size >= MIN_PASSWORD_LENGTH) { "Use a password of at least $MIN_PASSWORD_LENGTH characters." }
        require(iterations in MIN_ITERATIONS..MAX_ITERATIONS)
        val salt = ByteArray(SALT_BYTES).also(random::nextBytes)
        val key = deriveKey(password, salt, iterations)
        try {
            return seal("password", plaintext, SecretKeySpec(key, "AES"), random) { header ->
                header.put("kdf", JSONObject().put("name", KDF).put("iterations", iterations).put("salt", b64(salt)))
            }
        } finally {
            key.fill(0)
        }
    }

    fun encryptWithKey(plaintext: ByteArray, key: SecretKey, random: SecureRandom = SecureRandom()): ByteArray =
        seal("device", plaintext, key, random) {}

    /**
     * Returns the plaintext of [bytes]. A file that is not an envelope is
     * returned unchanged (legacy, unencrypted backup); check [protectionOf]
     * first to warn about it.
     */
    fun open(bytes: ByteArray, password: CharArray?, deviceKey: () -> SecretKey?): ByteArray {
        val root = parseEnvelope(bytes) ?: return bytes
        val version = root.optInt(MARKER, -1)
        if (version > FORMAT_VERSION) throw BackupEnvelopeFormatException("That backup is from a newer version of Yomu.")
        if (version != FORMAT_VERSION) throw BackupEnvelopeFormatException("Unsupported encrypted backup format.")
        if (root.optString("cipher") != CIPHER) throw BackupEnvelopeFormatException("Unsupported backup cipher.")
        val nonce = field(root, "nonce", exactSize = NONCE_BYTES)
        val ciphertext = field(root, "ciphertext")
        if (ciphertext.size < TAG_BITS / 8) throw BackupEnvelopeFormatException("The encrypted backup is truncated.")

        return when (root.optString("protection")) {
            "password" -> {
                val pw = password ?: throw BackupPasswordRequiredException()
                val kdf = root.optJSONObject("kdf") ?: throw BackupEnvelopeFormatException("The encrypted backup has no key settings.")
                if (kdf.optString("name") != KDF) throw BackupEnvelopeFormatException("Unsupported key derivation.")
                val iterations = kdf.optInt("iterations", -1)
                if (iterations !in MIN_ITERATIONS..MAX_ITERATIONS) {
                    throw BackupEnvelopeFormatException("The encrypted backup has invalid key settings.")
                }
                val salt = field(kdf, "salt", exactSize = SALT_BYTES)
                val key = deriveKey(pw, salt, iterations)
                try {
                    unseal(root, SecretKeySpec(key, "AES"), nonce, ciphertext)
                } finally {
                    key.fill(0)
                }
            }
            "device" -> {
                val key = runCatching { deviceKey() }.getOrNull() ?: throw BackupDeviceKeyUnavailableException()
                unseal(root, key, nonce, ciphertext)
            }
            else -> throw BackupEnvelopeFormatException("This encrypted backup uses an unknown protection mode.")
        }
    }

    // ---------- internals ----------

    private inline fun seal(
        protection: String,
        plaintext: ByteArray,
        key: SecretKey,
        random: SecureRandom,
        extraHeader: (JSONObject) -> Unit,
    ): ByteArray {
        val nonce = ByteArray(NONCE_BYTES).also(random::nextBytes)
        val header = JSONObject()
            .put(MARKER, FORMAT_VERSION)
            .put("protection", protection)
            .put("cipher", CIPHER)
            .put("nonce", b64(nonce))
        extraHeader(header)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
        cipher.updateAAD(associatedData(header))
        val ciphertext = cipher.doFinal(plaintext)
        header.put("ciphertext", b64(ciphertext))
        return serialize(header).toByteArray(Charsets.UTF_8)
    }

    /**
     * JSON with the marker as the first key, whatever order the JSONObject
     * implementation keeps (Android's keeps insertion order, the JVM's does
     * not). Readers detect an envelope from the first bytes of the file, so a
     * multi-megabyte ciphertext must never come before the marker.
     */
    private fun serialize(header: JSONObject): String {
        val rest = JSONObject()
        header.keys().forEach { k -> if (k != MARKER) rest.put(k, header.get(k)) }
        val body = rest.toString()
        return buildString {
            append("{\"").append(MARKER).append("\":").append(header.getInt(MARKER))
            if (body.length > 2) append(',').append(body, 1, body.length) else append('}')
        }
    }

    private fun unseal(root: JSONObject, key: SecretKey, nonce: ByteArray, ciphertext: ByteArray): ByteArray =
        try {
            val cipher = Cipher.getInstance("AES/GCM/NoPadding")
            cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(TAG_BITS, nonce))
            cipher.updateAAD(associatedData(root))
            cipher.doFinal(ciphertext)
        } catch (_: AEADBadTagException) {
            throw BackupDecryptionException()
        } catch (_: GeneralSecurityException) {
            throw BackupDecryptionException()
        }

    /**
     * Canonical encoding of every header field except the ciphertext. Built
     * field by field (not from JSONObject.toString(), whose key order is not
     * guaranteed) so writer and reader always agree.
     */
    private fun associatedData(h: JSONObject): ByteArray {
        val kdf = h.optJSONObject("kdf")
        val parts = listOf(
            "yomu-backup-envelope",
            h.optInt(MARKER, -1).toString(),
            h.optString("protection"),
            h.optString("cipher"),
            h.optString("nonce"),
            kdf?.optString("name").orEmpty(),
            kdf?.optInt("iterations", -1)?.toString().orEmpty(),
            kdf?.optString("salt").orEmpty(),
        )
        return parts.joinToString("\u0000").toByteArray(Charsets.UTF_8)
    }

    /** An envelope root, or null when [bytes] is something else (e.g. a legacy backup). */
    private fun parseEnvelope(bytes: ByteArray): JSONObject? {
        // Cheap pre-check before any JSON parsing: a JSON object that contains
        // the quoted marker somewhere. Key order is not assumed (a file may
        // have been re-formatted); the root check below decides, so a legacy
        // backup that merely contains the word in a value stays legacy.
        if (firstNonBlankByte(bytes) != '{'.code.toByte() || !containsBytes(bytes, MARKER_BYTES)) return null
        val root = runCatching { JSONObject(String(bytes, Charsets.UTF_8).removePrefix("\uFEFF")) }.getOrNull()
            ?: throw BackupEnvelopeFormatException("The encrypted backup is damaged.")
        return root.takeIf { it.has(MARKER) }
    }

    private val MARKER_BYTES = "\"$MARKER\"".toByteArray(Charsets.UTF_8)

    /** First byte after an optional UTF-8 BOM and JSON whitespace. */
    private fun firstNonBlankByte(bytes: ByteArray): Byte? {
        val bom = bytes.size >= 3 && bytes[0] == 0xEF.toByte() && bytes[1] == 0xBB.toByte() && bytes[2] == 0xBF.toByte()
        for (i in (if (bom) 3 else 0) until bytes.size) {
            when (bytes[i].toInt().toChar()) {
                ' ', '\t', '\r', '\n' -> continue
                else -> return bytes[i]
            }
        }
        return null
    }

    private fun containsBytes(haystack: ByteArray, needle: ByteArray): Boolean {
        if (needle.isEmpty() || haystack.size < needle.size) return needle.isEmpty()
        val first = needle[0]
        outer@ for (i in 0..haystack.size - needle.size) {
            if (haystack[i] != first) continue
            for (j in 1 until needle.size) if (haystack[i + j] != needle[j]) continue@outer
            return true
        }
        return false
    }

    private fun field(obj: JSONObject, name: String, exactSize: Int? = null): ByteArray {
        val raw = obj.optString(name).takeIf { it.isNotEmpty() }
            ?: throw BackupEnvelopeFormatException("The encrypted backup is missing $name.")
        val bytes = raw.decodeBase64()?.toByteArray()
            ?: throw BackupEnvelopeFormatException("The encrypted backup is damaged.")
        if (exactSize != null && bytes.size != exactSize) throw BackupEnvelopeFormatException("The encrypted backup is damaged.")
        return bytes
    }

    private fun b64(bytes: ByteArray): String = bytes.toByteString().base64()

    /**
     * PBKDF2-HMAC-SHA256 (RFC 8018 §5.2) over the UTF-8 bytes of [password].
     *
     * Implemented on Mac("HmacSHA256") rather than SecretKeyFactory because
     * "PBKDF2WithHmacSHA256" only exists from API 26 (minSdk is 24), and
     * providers have historically disagreed on how a char[] password becomes
     * bytes. Doing it here makes the derived key identical on every device.
     */
    internal fun deriveKey(password: CharArray, salt: ByteArray, iterations: Int, length: Int = KEY_BYTES): ByteArray {
        val passwordBytes = utf8(password)
        try {
            // SecretKeySpec rejects an empty key; callers enforce a minimum length.
            require(passwordBytes.isNotEmpty()) { "Password must not be empty" }
            val mac = Mac.getInstance("HmacSHA256")
            mac.init(SecretKeySpec(passwordBytes, "HmacSHA256"))
            val hLen = mac.macLength
            val blocks = (length + hLen - 1) / hLen
            val out = ByteArray(length)
            val u = ByteArray(hLen)
            val t = ByteArray(hLen)
            for (block in 1..blocks) {
                mac.update(salt)
                mac.update(byteArrayOf((block ushr 24).toByte(), (block ushr 16).toByte(), (block ushr 8).toByte(), block.toByte()))
                mac.doFinal(u, 0)
                u.copyInto(t)
                for (i in 1 until iterations) {
                    mac.update(u)
                    mac.doFinal(u, 0)
                    for (j in 0 until hLen) t[j] = (t[j].toInt() xor u[j].toInt()).toByte()
                }
                val offset = (block - 1) * hLen
                t.copyInto(out, offset, 0, minOf(hLen, length - offset))
            }
            u.fill(0)
            t.fill(0)
            return out
        } finally {
            passwordBytes.fill(0)
        }
    }

    private fun utf8(chars: CharArray): ByteArray {
        val encoder = Charsets.UTF_8.newEncoder()
            .onMalformedInput(CodingErrorAction.REPORT)
            .onUnmappableCharacter(CodingErrorAction.REPORT)
        val buffer: ByteBuffer = encoder.encode(CharBuffer.wrap(chars))
        val bytes = ByteArray(buffer.remaining())
        buffer.get(bytes)
        if (buffer.hasArray()) buffer.array().fill(0)
        return bytes
    }
}
