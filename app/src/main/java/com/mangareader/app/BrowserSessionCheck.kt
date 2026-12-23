package com.mangareader.app

import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.interceptor.CloudflareInterceptor
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import okhttp3.CacheControl
import okhttp3.Request
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.IOException
import java.util.concurrent.TimeUnit

internal enum class BrowserSessionResult {
    /** Yomu's own request is no longer challenged. */
    USABLE,

    /** The page opens in the WebView, but Cloudflare still challenges Yomu. */
    STILL_BLOCKED,

    /** The check itself failed (offline, timeout), so it says nothing. */
    UNKNOWN,
}

/** `cf-mitigated: challenge` is Cloudflare's own marker; a plain 403 is not one. */
internal fun browserSessionResult(code: Int, cfMitigated: String?): BrowserSessionResult =
    if ((code == 403 || code == 503) && cfMitigated.equals("challenge", ignoreCase = true)) {
        BrowserSessionResult.STILL_BLOCKED
    } else {
        BrowserSessionResult.USABLE
    }

/**
 * Asks for [url] once, the way a source would, with the WebView's cookies and
 * User-Agent. Without this, a page that loads in the WebView without a check is
 * taken for a solved challenge, and the user is sent back to the same 403.
 */
internal suspend fun checkBrowserSession(url: String, userAgent: String?): BrowserSessionResult =
    runInterruptible(Dispatchers.IO) {
        try {
            val client = Injekt.get<NetworkHelper>().client.newBuilder()
                // Only observe the answer; do not start a hidden WebView solve.
                .apply { interceptors().removeAll { it is CloudflareInterceptor } }
                .callTimeout(CHECK_TIMEOUT_SECONDS, TimeUnit.SECONDS)
                .build()
            val request = Request.Builder()
                .url(url)
                .cacheControl(CacheControl.FORCE_NETWORK)
                .apply { if (!userAgent.isNullOrBlank()) header("User-Agent", userAgent) }
                .build()
            client.newCall(request).execute().use {
                browserSessionResult(it.code, it.header("cf-mitigated"))
            }
        } catch (_: IOException) {
            BrowserSessionResult.UNKNOWN
        } catch (_: IllegalArgumentException) {
            BrowserSessionResult.UNKNOWN
        }
    }

private const val CHECK_TIMEOUT_SECONDS = 15L
