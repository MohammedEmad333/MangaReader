package com.mangareader.app

import android.content.Context
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.content.pm.Signature
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persistent extension trust (see [ExtensionTrustPolicy] for the rules).
 *
 * Stored in its own preferences file, deliberately **not** `manga_reader`:
 * Yomu backups carry that store, and restoring a backup must never be a way to
 * mark an attacker's signing key as trusted.
 */
internal object ExtensionTrust {
    private const val PREFS = "extension_trust"
    private const val KEY_PACKAGES = "trusted_signers_by_package"
    private const val KEY_REPOS = "repo_signers"
    private const val KEY_MIGRATED = "migrated_v1"

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    // ---------- signers ----------

    /** SHA-256 fingerprints of the certificates that sign an installed package. */
    fun installedSigners(pm: PackageManager, packageName: String): Set<String> = runCatching {
        @Suppress("DEPRECATION")
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageInfo(packageName, PackageManager.GET_SIGNATURES)
        }
        signersOf(info)
    }.getOrDefault(emptySet())

    /** SHA-256 fingerprints of the certificates that sign an APK file on disk. */
    fun archiveSigners(pm: PackageManager, apkPath: String): Set<String> = runCatching {
        @Suppress("DEPRECATION")
        val info = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNATURES)
        }
        info?.let(::signersOf).orEmpty()
    }.getOrDefault(emptySet())

    @Suppress("DEPRECATION")
    private fun signersOf(info: PackageInfo): Set<String> {
        val signatures: Array<Signature>? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo ?: return emptySet()
            // With key rotation the history lists every certificate in the
            // lineage; any of them proves continuity, the same as Android's own
            // update check.
            if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
        } else {
            info.signatures
        }
        return signatures.orEmpty().map { ExtensionTrustPolicy.sha256Hex(it.toByteArray()) }.toSet()
    }

    // ---------- package trust ----------

    fun trustedSigners(context: Context, packageName: String): Set<String> =
        readMap(context, KEY_PACKAGES)[packageName].orEmpty()

    @Synchronized
    fun trust(context: Context, packageName: String, signers: Set<String>) {
        if (signers.isEmpty()) return
        val all = readMap(context, KEY_PACKAGES).toMutableMap()
        all[packageName] = all[packageName].orEmpty() + signers
        writeMap(context, KEY_PACKAGES, all)
    }

    /** Replaces (rather than extends) a package's trusted keys, for an approved signer change. */
    @Synchronized
    fun replace(context: Context, packageName: String, signers: Set<String>) {
        if (signers.isEmpty()) return
        val all = readMap(context, KEY_PACKAGES).toMutableMap()
        all[packageName] = signers
        writeMap(context, KEY_PACKAGES, all)
    }

    fun isMigrated(context: Context): Boolean = prefs(context).getBoolean(KEY_MIGRATED, false)

    /**
     * One-time grandfathering: everything installed when this version first
     * runs is trusted with its current key, so upgrading does not switch off
     * extensions the user already chose to install.
     */
    @Synchronized
    fun migrateIfNeeded(context: Context, pm: PackageManager, packages: List<PackageInfo>) {
        if (isMigrated(context)) return
        val all = readMap(context, KEY_PACKAGES).toMutableMap()
        packages.forEach { pkg ->
            val signers = installedSigners(pm, pkg.packageName)
            if (signers.isNotEmpty() && all[pkg.packageName].isNullOrEmpty()) all[pkg.packageName] = signers
        }
        writeMap(context, KEY_PACKAGES, all)
        prefs(context).edit().putBoolean(KEY_MIGRATED, true).commit()
    }

    // ---------- repository keys (trust on first use) ----------

    /**
     * Records [fingerprint] for [repoUrl] the first time it is seen and returns
     * whether it differs from the pinned one.
     */
    @Synchronized
    fun pinRepoSigner(context: Context, repoUrl: String, fingerprint: String): Boolean {
        val all = readMap(context, KEY_REPOS).toMutableMap()
        val pinned = all[repoUrl]?.firstOrNull()
        if (pinned == null) {
            all[repoUrl] = setOf(fingerprint)
            writeMap(context, KEY_REPOS, all)
            return false
        }
        return pinned != fingerprint
    }

    fun forgetRepo(context: Context, repoUrl: String) {
        val all = readMap(context, KEY_REPOS).toMutableMap()
        if (all.remove(repoUrl) != null) writeMap(context, KEY_REPOS, all)
    }

    // ---------- storage ----------

    private fun readMap(context: Context, key: String): Map<String, Set<String>> = runCatching {
        val root = JSONObject(prefs(context).getString(key, null) ?: return emptyMap())
        root.keys().asSequence().associateWith { name ->
            val arr: JSONArray = root.getJSONArray(name)
            (0 until arr.length()).map { arr.getString(it) }.toSet()
        }
    }.getOrDefault(emptyMap())

    private fun writeMap(context: Context, key: String, map: Map<String, Set<String>>) {
        val root = JSONObject()
        map.forEach { (name, values) -> root.put(name, JSONArray(values.sorted())) }
        prefs(context).edit().putString(key, root.toString()).commit()
    }
}
