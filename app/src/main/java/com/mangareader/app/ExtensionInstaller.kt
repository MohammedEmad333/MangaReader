package com.mangareader.app

import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection

internal object ExtensionInstaller {
    /**
     * Download and validate one APK, but do not launch Android's installer.
     * The batch updater uses this to await the system installer after each APK.
     */
    suspend fun prepare(
        context: Context,
        ext: Extension,
        /** Decisions the user has already confirmed for this install. */
        approvals: Set<ExtensionTrustPolicy.Approval> = emptySet(),
    ): Result<Intent> =
        withContext(Dispatchers.IO) {
            var apkFile: File? = null
            try {
                ExtensionApkDownloadPolicy.requirePackageName(ext.pkgName)
                val tempDir = File(context.cacheDir, "extension-apks")
                if (!tempDir.isDirectory && !tempDir.mkdirs()) {
                    throw IOException("Cannot create extension download directory")
                }
                ExtensionApkCacheRetention.cleanup(tempDir)
                val destination = File.createTempFile("extension-", ".apk", tempDir)
                apkFile = destination

                val connection = openDownloadConnection(ext.apkUrl)
                try {
                    if (connection.responseCode != HttpURLConnection.HTTP_OK) {
                        throw IOException("Server returned HTTP ${connection.responseCode}")
                    }
                    ExtensionApkDownloadPolicy.validateContentLength(connection.contentLengthLong)
                    connection.inputStream.use { input ->
                        destination.outputStream().use { output ->
                            ExtensionApkDownloadPolicy.copyWithLimit(input, output)
                        }
                    }
                } finally {
                    connection.disconnect()
                }

                ExtensionApkDownloadPolicy.validateZipHeader(destination)
                @Suppress("DEPRECATION")
                val archiveInfo = context.packageManager.getPackageArchiveInfo(
                    destination.absolutePath,
                    PackageManager.GET_META_DATA,
                ) ?: throw IOException("Downloaded file is not a valid Android APK")
                ExtensionApkDownloadPolicy.requireMatchingPackage(ext.pkgName, archiveInfo.packageName)

                // Who built it, not just where it came from. HTTPS alone only
                // proves the bytes came from the server the index named.
                val pm = context.packageManager
                val apkSigners = ExtensionTrust.archiveSigners(pm, destination.absolutePath)
                val installed = ExtensionTrust.installedSigners(pm, ext.pkgName)
                val known = ExtensionTrust.trustedSigners(context, ext.pkgName) + installed
                val verdict = ExtensionTrustPolicy.decideInstall(
                    packageName = ext.pkgName,
                    apkSha256 = ExtensionTrustPolicy.sha256Hex(destination),
                    expectedSha256 = ext.sha256,
                    apkSigners = apkSigners,
                    repoSigner = ext.repoSigner,
                    repoSignerChanged = ext.repoSignerChanged,
                    knownSigners = known,
                    approvals = approvals,
                    installedSigners = installed,
                )
                when (verdict) {
                    is ExtensionTrustPolicy.InstallDecision.Refused -> throw IOException(verdict.message)
                    is ExtensionTrustPolicy.InstallDecision.NeedsApproval ->
                        throw ExtensionInstallApprovalRequired(verdict.approval, verdict.message)
                    ExtensionTrustPolicy.InstallDecision.Allowed -> Unit
                }
                // The user chose to install this exact key, so it may load.
                // Android's installer still refuses an update whose key differs
                // from the installed package.
                if (ExtensionTrustPolicy.Approval.SIGNER_CHANGED in approvals) {
                    ExtensionTrust.replace(context, ext.pkgName, apkSigners)
                } else {
                    ExtensionTrust.trust(context, ext.pkgName, apkSigners)
                }

                val apkUri = FileProvider.getUriForFile(
                    context,
                    "${context.packageName}.fileprovider",
                    destination,
                )
                Result.success(Intent(Intent.ACTION_VIEW).apply {
                    setDataAndType(apkUri, "application/vnd.android.package-archive")
                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                })
            } catch (e: Exception) {
                apkFile?.delete()
                Result.failure(e)
            }
        }

    /**
     * Single-extension installation. Throws [ExtensionInstallApprovalRequired]
     * when the user must confirm something first; the caller asks and retries
     * with the approval added.
     */
    suspend fun install(
        context: Context,
        ext: Extension,
        approvals: Set<ExtensionTrustPolicy.Approval> = emptySet(),
    ): Boolean {
        val prepared = prepare(context, ext, approvals)
        prepared.exceptionOrNull()?.let { if (it is ExtensionInstallApprovalRequired) throw it }
        return try {
            val intent = prepared.getOrThrow()
            withContext(Dispatchers.Main) { context.startActivity(intent) }
            true
        } catch (e: Exception) {
            withContext(Dispatchers.Main) {
                android.widget.Toast.makeText(
                    context,
                    "Install Error: ${e.localizedMessage ?: e.message}",
                    android.widget.Toast.LENGTH_LONG,
                ).show()
            }
            android.util.Log.w("ExtensionInstaller", "Install of ${ext.pkgName} failed", e)
            false
        }
    }

    private fun openDownloadConnection(initialUrl: String): HttpURLConnection {
        var currentUrl = ExtensionApkDownloadPolicy.secureUrl(initialUrl)
        var redirectsFollowed = 0

        while (true) {
            val connection = currentUrl.openConnection() as HttpURLConnection
            try {
                connection.connectTimeout = 15_000
                connection.readTimeout = 30_000
                connection.setRequestProperty(
                    "User-Agent",
                    "Mozilla/5.0 (Windows NT 10.0; Win64; x64)",
                )
                connection.instanceFollowRedirects = false
                val status = connection.responseCode
                val redirected = status == 301 || status == 302 || status == 303 ||
                    status == 307 || status == 308
                if (!redirected) return connection

                currentUrl = ExtensionApkDownloadPolicy.redirectUrl(
                    currentUrl,
                    connection.getHeaderField("Location"),
                    redirectsFollowed,
                )
                redirectsFollowed++
            } catch (e: Exception) {
                connection.disconnect()
                throw e
            }
            connection.disconnect()
        }
    }
}
