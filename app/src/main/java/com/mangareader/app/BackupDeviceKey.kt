package com.mangareader.app

import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import java.security.KeyStore
import javax.crypto.KeyGenerator
import javax.crypto.SecretKey

/**
 * The AES-256 key that protects automatic backups, held in Android Keystore.
 *
 * The key material never leaves the Keystore (hardware-backed where the device
 * supports it), is not included in Android backups or device transfers, and is
 * deleted when the app is uninstalled. That is what makes it safe to encrypt
 * automatic backups without asking for a password — and also why such a backup
 * cannot be restored by a reinstalled app or on another device. Portable
 * backups use a password instead; see [BackupEnvelope].
 *
 * The nonce is supplied by [BackupEnvelope] from SecureRandom, so randomized
 * encryption is not *enforced* by the Keystore; it is still always random.
 */
internal object BackupDeviceKey {
    private const val KEYSTORE = "AndroidKeyStore"
    private const val ALIAS = "yomu_automatic_backup_v1"

    /** The existing key, or null when this installation never created one. */
    fun existing(): SecretKey? = runCatching {
        val store = KeyStore.getInstance(KEYSTORE).apply { load(null) }
        store.getKey(ALIAS, null) as? SecretKey
    }.getOrNull()

    /** The key, created on first use. */
    @Synchronized
    fun getOrCreate(): SecretKey {
        existing()?.let { return it }
        val generator = KeyGenerator.getInstance(KeyProperties.KEY_ALGORITHM_AES, KEYSTORE)
        generator.init(
            KeyGenParameterSpec.Builder(ALIAS, KeyProperties.PURPOSE_ENCRYPT or KeyProperties.PURPOSE_DECRYPT)
                .setBlockModes(KeyProperties.BLOCK_MODE_GCM)
                .setEncryptionPaddings(KeyProperties.ENCRYPTION_PADDING_NONE)
                .setKeySize(256)
                .setRandomizedEncryptionRequired(false)
                .build(),
        )
        return generator.generateKey()
    }
}
