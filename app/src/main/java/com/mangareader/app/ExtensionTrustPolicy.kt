package com.mangareader.app

import java.io.File
import java.io.IOException
import java.security.MessageDigest

/**
 * Trust rules for extension packages, kept free of Android so every branch is
 * covered by JVM tests.
 *
 * Extensions are loaded with a PathClassLoader into this app's process and run
 * with all of its permissions and data, so *who signed the APK* is the thing
 * that matters. HTTPS only says the bytes came from the server named in a repo
 * index; it says nothing about who built them.
 *
 * The model (close to Mihon's):
 * - A package is trusted for the set of signing-certificate SHA-256
 *   fingerprints it was first trusted with: explicitly by the user, by being
 *   installed through Yomu, or — once, on upgrading to this version — by
 *   already being installed (so existing setups keep working).
 * - A repository that publishes `meta.signingKeyFingerprint` in its repo.json
 *   vouches for that key; an APK from it signed by anything else is refused.
 *   The fingerprint is pinned the first time it is seen (trust on first use),
 *   so a repo.json that later changes key is flagged, not silently followed.
 * - An APK hash is checked when the index provides one (`sha256`). Most
 *   Tachiyomi/Mihon/Aniyomi indexes do not, so the certificate is the primary
 *   check and the hash is computed and recorded either way.
 */
internal object ExtensionTrustPolicy {

    sealed interface LoadDecision {
        data object Trusted : LoadDecision
        /** First load after upgrading: record and allow, so existing installs keep working. */
        data object TrustOnMigration : LoadDecision
        data class Untrusted(val signers: Set<String>) : LoadDecision
        data class SignerChanged(val expected: Set<String>, val actual: Set<String>) : LoadDecision
        data object Unsigned : LoadDecision
    }

    fun decideLoad(signers: Set<String>, trusted: Set<String>?, migrated: Boolean): LoadDecision = when {
        signers.isEmpty() -> LoadDecision.Unsigned
        trusted.isNullOrEmpty() && !migrated -> LoadDecision.TrustOnMigration
        trusted.isNullOrEmpty() -> LoadDecision.Untrusted(signers)
        signers.any { it in trusted } -> LoadDecision.Trusted
        else -> LoadDecision.SignerChanged(trusted, signers)
    }

    /** Something only the user can decide; installation stops until they approve it. */
    enum class Approval { UNVERIFIED_REPOSITORY, SIGNER_CHANGED }

    sealed interface InstallDecision {
        data object Allowed : InstallDecision
        data class NeedsApproval(val approval: Approval, val message: String) : InstallDecision
        data class Refused(val message: String) : InstallDecision
    }

    fun decideInstall(
        packageName: String,
        apkSha256: String,
        expectedSha256: String?,
        apkSigners: Set<String>,
        repoSigner: String?,
        repoSignerChanged: Boolean,
        knownSigners: Set<String>,
        approvals: Set<Approval>,
        /** Signers of the copy currently installed, empty when not installed. */
        installedSigners: Set<String> = emptySet(),
    ): InstallDecision {
        if (expectedSha256 != null && !expectedSha256.equals(apkSha256, ignoreCase = true)) {
            return InstallDecision.Refused(
                "The downloaded APK does not match the checksum published by its repository. It was not installed.",
            )
        }
        if (apkSigners.isEmpty()) {
            return InstallDecision.Refused("The APK's signature could not be verified. It was not installed.")
        }
        if (repoSignerChanged) {
            return InstallDecision.Refused(
                "This repository now declares a different signing key than when it was first used. " +
                    "Remove and re-add the repository only if you trust the change.",
            )
        }
        if (repoSigner != null && repoSigner !in apkSigners) {
            return InstallDecision.Refused(
                "$packageName is not signed by the key its repository declares. It was not installed.",
            )
        }
        if (installedSigners.isNotEmpty() && apkSigners.none { it in installedSigners }) {
            return InstallDecision.Refused(
                "$packageName is installed with a different signing key, so Android will not accept this " +
                    "APK as an update. Uninstall the current version first only if you trust the new key.",
            )
        }
        if (knownSigners.isNotEmpty() && apkSigners.none { it in knownSigners } &&
            Approval.SIGNER_CHANGED !in approvals
        ) {
            return InstallDecision.NeedsApproval(
                Approval.SIGNER_CHANGED,
                "$packageName is signed by a different key than the copy you trusted before " +
                    "(${short(knownSigners)} → ${short(apkSigners)}). That can mean a new maintainer — " +
                    "or a tampered APK. Install only if you expected this.",
            )
        }
        if (repoSigner == null && Approval.UNVERIFIED_REPOSITORY !in approvals) {
            return InstallDecision.NeedsApproval(
                Approval.UNVERIFIED_REPOSITORY,
                "This repository does not publish a signing key, so Yomu cannot check who built $packageName " +
                    "(signed by ${short(apkSigners)}). Extensions run inside Yomu with access to its data. " +
                    "Install only if you trust this repository.",
            )
        }
        return InstallDecision.Allowed
    }

    /**
     * Normalises a fingerprint as repos publish it ("AB:CD:…" or "abcd…") to
     * lowercase hex, or null if it is not a SHA-256 fingerprint.
     */
    fun normalizeFingerprint(raw: String?): String? {
        val hex = raw?.replace(":", "")?.replace(" ", "")?.trim()?.lowercase() ?: return null
        return hex.takeIf { it.length == 64 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }
    }

    fun sha256Hex(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    fun sha256Hex(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val n = input.read(buffer)
                if (n < 0) break
                digest.update(buffer, 0, n)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    fun short(fingerprints: Set<String>): String =
        fingerprints.sorted().joinToString(", ") { it.take(16).chunked(2).joinToString(":") }
}

/** Raised by the installer when the user must confirm before continuing. */
internal class ExtensionInstallApprovalRequired(
    val approval: ExtensionTrustPolicy.Approval,
    message: String,
) : IOException(message)

/** Load failure for a package whose signer is not (or no longer) trusted. Not a crash, never loaded. */
internal class ExtensionUntrustedException(
    val packageName: String,
    val signers: Set<String>,
    message: String,
) : SecurityException(message)
