package com.mangareader.app

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.content.pm.PackageManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.net.HttpURLConnection
import java.net.URL
import org.json.JSONObject

data class Extension(
    val name: String,
    val pkgName: String,
    val versionName: String,
    val apkUrl: String,
    val isInstalled: Boolean = false,
    /** Display label, already mapped from the index's language code. */
    val lang: String = "",
    /** From the index's "nsfw" field; drives the 18+ badge. */
    val isNsfw: Boolean = false,
    /** True when this is an Aniyomi anime extension. */
    val isAnime: Boolean = false,
    /** versionName of the APK actually on the device, null when not installed. */
    val installedVersion: String? = null,
    /** Lowercase hex SHA-256 of the APK, when the index publishes one. */
    val sha256: String? = null,
    /** The repository URL the user added that listed this entry. */
    val repoUrl: String = "",
    /** Signing-key fingerprint the repository vouches for (repo.json), if any. */
    val repoSigner: String? = null,
    /** True when the repository's declared key differs from the one pinned on first use. */
    val repoSignerChanged: Boolean = false,
) {
    /** Installed, but the repo index carries a different (newer) version. */
    val hasUpdate: Boolean
        get() = isInstalled &&
            installedVersion != null &&
            compareVersions(versionName, installedVersion) > 0
}

/**
 * Compares dotted version strings numerically: "1.4.9" is older than "1.4.10",
 * which a plain string comparison gets backwards. Non-numeric parts compare as 0,
 * so a malformed version degrades to "equal" rather than claiming a false update.
 */
internal fun compareVersions(a: String, b: String): Int {
    val left = a.split('.')
    val right = b.split('.')
    for (i in 0 until maxOf(left.size, right.size)) {
        val l = left.getOrNull(i)?.trim()?.toIntOrNull() ?: 0
        val r = right.getOrNull(i)?.trim()?.toIntOrNull() ?: 0
        if (l != r) return l.compareTo(r)
    }
    return 0
}

object ExtensionManager {
    /**
     * How long a downloaded repo index is reused before being re-fetched.
     * Matches the `maxAge` `Requests.kt` puts on ordinary GETs, so the two
     * caches agree about how stale a catalogue is allowed to be.
     */
    private const val INDEX_TTL_MS = 10 * 60 * 1000L

    private class CachedIndex(val json: String, val fetchedAt: Long)

    @Volatile
    private var indexCache: Map<String, CachedIndex> = emptyMap()

    /** Drops the cached indexes, so the next fetch goes to the network. */
    fun invalidateIndexCache() {
        indexCache = emptyMap()
    }

    /**
     * 1. FETCH: Reads the JSON lists from your saved repository URLs.
     *
     * **The download is cached; the parse is not.** `available` in
     * `BrowseScreen` is composable-local state, so leaving the Extensions tab
     * drops it and returning re-runs this — which meant re-downloading the full
     * Keiyoushi `index.json`, well over a thousand entries, on every single
     * visit. That is the "why does it load whenever I open the extensions tab"
     * report. Note this path uses a bare [HttpURLConnection] rather than the
     * shared OkHttp client, so it does not get the 10-minute response cache the
     * rest of the app has; the cache below is that cache, by hand.
     *
     * Re-parsing every time is deliberate and is what makes caching safe here.
     * [Extension.isInstalled] and [Extension.installedVersion] are resolved
     * against the [PackageManager] inside [parseIndex], so a cached *parse*
     * would keep claiming an extension is installed after it was removed.
     * Caching the raw text and re-parsing keeps install state exact while still
     * removing the network round trip, and parsing a few thousand entries is
     * milliseconds against a multi-megabyte download.
     *
     * @param force skips the cache — for an explicit user-initiated refresh.
     *   Install and uninstall do **not** need it: those change install state,
     *   which the re-parse already picks up.
     */
    suspend fun fetchAvailable(
        context: Context,
        force: Boolean = false
    ): List<Extension> = withContext(Dispatchers.IO) {
        val repos = ExtensionRepos.list(context)
        val available = mutableListOf<Extension>()
        val pm = context.packageManager
        val now = System.currentTimeMillis()
        val cache = HashMap(indexCache)

        for (repoUrl in repos) {
            try {
                val cached = cache[repoUrl]
                val fresh = !force &&
                    cached != null &&
                    now - cached.fetchedAt < INDEX_TTL_MS

                val jsonStr = if (fresh) {
                    cached!!.json
                } else {
                    val downloaded = downloadText(repoUrl)
                    cache[repoUrl] = CachedIndex(downloaded, now)
                    downloaded
                }

                val (resolvedUrl, resolvedJson) = resolveExtensionIndex(repoUrl, jsonStr)
                val signer = repoSigner(context, repoUrl, resolvedUrl, cache, now, force)
                available += ExtensionIndexParser.parse(context, resolvedJson, resolvedUrl, pm)
                    .map { it.withRepo(repoUrl, signer) }
            } catch (e: Exception) {
                // A repo that fails now keeps whatever it last served, so one
                // unreachable repo doesn't empty the screen of the others.
                e.printStackTrace()
                cache[repoUrl]?.let { stale ->
                    runCatching {
                        val signer = ExtensionRepoSigner(pinnedSignerFor(repoUrl), changed = false)
                        available += ExtensionIndexParser.parse(context, stale.json, repoUrl, pm)
                            .map { it.withRepo(repoUrl, signer) }
                    }
                }
            }
        }

        indexCache = cache
        // Resolve duplicate package IDs before view filters, so a repository
        // cannot hide an adult-content flag or a newer available version.
        selectLatestExtensions(available)
    }

    /**
     * Aniyomi stores may point at a second-generation store or keep the actual
     * extension list in extensionListUrl. Legacy repo.json descriptors point
     * back to index.min.json. Resolve those indirections before handing the JSON
     * to the common parser.
     */
    private fun resolveExtensionIndex(url: String, json: String, depth: Int = 0): Pair<String, String> {
        if (depth >= 4 || json.trimStart().startsWith("[")) return url to json

        val root = runCatching { JSONObject(json) }.getOrNull() ?: return url to json

        root.optString("index_v2")
            .takeIf { it.isNotBlank() }
            ?.let { next ->
                val resolved = URL(URL(url), next).toString()
                return resolveExtensionIndex(resolved, downloadText(resolved), depth + 1)
            }

        root.optString("extensionListUrl")
            .takeIf { it.isNotBlank() }
            ?.let { listUrl ->
                val resolved = URL(URL(url), listUrl).toString()
                return resolved to downloadText(resolved)
            }

        if (root.has("extensionList") || root.has("extensions")) {
            return url to json
        }

        if (root.has("meta") && url.substringBefore('?').endsWith("/repo.json")) {
            val legacy = url.substringBefore('?').removeSuffix("/repo.json") + "/index.min.json"
            return legacy to downloadText(legacy)
        }

        return url to json
    }

    private class ExtensionRepoSigner(val fingerprint: String?, val changed: Boolean)

    private fun Extension.withRepo(repoUrl: String, signer: ExtensionRepoSigner) = copy(
        repoUrl = repoUrl,
        repoSigner = signer.fingerprint,
        repoSignerChanged = signer.changed,
    )

    /**
     * The key a repository vouches for. Built-in pins win over anything the
     * network says; otherwise `meta.signingKeyFingerprint` from the repo.json
     * beside the index, pinned on first use. Any failure means "no declared
     * key", which the installer turns into an explicit confirmation — never
     * into silent trust.
     */
    private fun repoSigner(
        context: Context,
        repoUrl: String,
        resolvedIndexUrl: String,
        cache: MutableMap<String, CachedIndex>,
        now: Long,
        force: Boolean,
    ): ExtensionRepoSigner {
        val declared = runCatching {
            val metaUrl = repoMetadataUrl(repoUrl, resolvedIndexUrl) ?: return@runCatching null
            val cacheKey = "meta:$metaUrl"
            val cached = cache[cacheKey]
            val json = if (!force && cached != null && now - cached.fetchedAt < INDEX_TTL_MS) {
                cached.json
            } else {
                downloadText(metaUrl).also { cache[cacheKey] = CachedIndex(it, now) }
            }
            ExtensionTrustPolicy.normalizeFingerprint(
                JSONObject(json).optJSONObject("meta")?.optString("signingKeyFingerprint"),
            )
        }.getOrNull()

        BuiltInExtensionRepos.pinnedSigner(repoUrl)?.let { pinned ->
            return ExtensionRepoSigner(pinned, changed = declared != null && declared != pinned)
        }
        if (declared == null) return ExtensionRepoSigner(null, changed = false)
        val changed = ExtensionTrust.pinRepoSigner(context, repoUrl, declared)
        return ExtensionRepoSigner(declared, changed)
    }

    private fun pinnedSignerFor(repoUrl: String): String? = BuiltInExtensionRepos.pinnedSigner(repoUrl)

    private fun downloadText(url: String): String {
        val conn = URL(url).openConnection() as HttpURLConnection
        return try {
            conn.connectTimeout = 15_000
            conn.readTimeout = 30_000
            conn.inputStream.use { input ->
                ExtensionIndexDownloadPolicy.readUtf8(input, conn.contentLengthLong)
            }
        } finally {
            conn.disconnect()
        }
    }

    /**
     * The intent that asks the system to uninstall a package.
     *
     * Returned rather than started, because the caller launches it through an
     * `ActivityResultLauncher`: that keeps the system dialog inside this app's
     * task and gives a callback when it closes. The first version of this
     * called `startActivity` with `FLAG_ACTIVITY_NEW_TASK` and got neither —
     * the dialog went somewhere else and the app learned nothing, which is a
     * poor way to find out that the request was being refused for want of
     * `REQUEST_DELETE_PACKAGES` in the manifest.
     *
     * The system still shows its own confirmation. This app has no business
     * removing a package without one.
     */
    fun uninstallIntent(pkgName: String): Intent =
        Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkgName"))

    /** Whether [pkgName] is installed right now. Used to check an uninstall took. */
    fun isInstalled(context: Context, pkgName: String): Boolean =
        installedInfo(context.packageManager, pkgName) != null

    private fun installedInfo(pm: PackageManager, pkg: String) = try {
        pm.getPackageInfo(pkg, 0)
    } catch (e: PackageManager.NameNotFoundException) {
        null
    }

    /**
     * 2. INSTALL: Downloads the APK and opens Android's package installer.
     */
    internal suspend fun install(
        context: Context,
        ext: Extension,
        approvals: Set<ExtensionTrustPolicy.Approval> = emptySet(),
    ): Boolean = ExtensionInstaller.install(context, ext, approvals)

    /**
     * 3. RUN: Finds installed extensions and loads their Source classes dynamically.
     */
    fun loadInstalledSources(context: Context): List<Source> =
        ExtensionSourceLoader.load(context)

}

/** repo.json lives beside the index in Tachiyomi/Mihon/Aniyomi repositories. */
internal fun repoMetadataUrl(repoUrl: String, resolvedIndexUrl: String): String? {
    val base = repoUrl.substringBefore('?')
    if (base.endsWith("/repo.json")) return base
    val index = resolvedIndexUrl.substringBefore('?')
    val slash = index.lastIndexOf('/')
    if (slash < 0 || !index.startsWith("https://", ignoreCase = true)) return null
    return index.substring(0, slash + 1) + "repo.json"
}

