package com.mangareader.app

import eu.kanade.tachiyomi.network.interceptor.CleartextCredentialInterceptor
import java.net.URI

/**
 * Which navigations the visible Cloudflare WebView may perform.
 *
 * The screen exists to earn a browser session for one source host, and its
 * cookies and User-Agent are then handed to OkHttp. So it only ever needs
 * http(s) pages on that host (or its subdomains). Anything else — another
 * site, an `intent:`/`market:` link, `file:`, `content:`, `javascript:` — is
 * either an ad, a redirect we must not trust, or an attempt to reach local
 * data, and is refused.
 *
 * Remote hosts must be HTTPS. Over plain HTTP the WebView would send the
 * site's cookies in clear, and OkHttp withholds cookies from remote HTTP hosts
 * anyway (CleartextCredentialInterceptor), so a session earned there could not
 * be used. Hosts on the user's own network keep working over HTTP.
 *
 * Sub-resources (images, scripts, the Cloudflare challenge iframe) are not
 * routed through `shouldOverrideUrlLoading` at all, so challenges served from
 * challenges.cloudflare.com keep working.
 */
internal object ChallengeNavigationPolicy {
    sealed interface Decision {
        data object Allow : Decision
        data class Block(val reason: String) : Decision
    }

    fun decide(expectedHost: String, target: String?): Decision {
        val uri = runCatching { URI(target?.trim().orEmpty()) }.getOrNull()
            ?: return Decision.Block("Blocked an invalid address.")
        val scheme = uri.scheme?.lowercase()
        if (scheme != "https" && scheme != "http") {
            return Decision.Block("Blocked a link that would leave the browser (${scheme ?: "no scheme"}:).")
        }
        val host = uri.host?.lowercase()
        if (host.isNullOrEmpty()) return Decision.Block("Blocked an address without a host.")
        if (!isSameHostOrSubdomain(expectedHost, host)) {
            return Decision.Block("Blocked navigation to $host. Only ${expectedHost.lowercase()} can be opened here.")
        }
        if (scheme == "http" && !isLocalHost(host)) {
            return Decision.Block(
                "Blocked an unencrypted (http://) page on $host. Browser sessions are only used over https.",
            )
        }
        return Decision.Allow
    }

    /** Plain HTTP is acceptable only for hosts on the user's own network. */
    fun isRemoteCleartext(url: String?): Boolean {
        val uri = runCatching { URI(url?.trim().orEmpty()) }.getOrNull() ?: return false
        val host = uri.host ?: return false
        return uri.scheme.equals("http", ignoreCase = true) && !isLocalHost(host)
    }

    private fun isLocalHost(host: String): Boolean =
        CleartextCredentialInterceptor.isLocalNetworkHost(host)

    /** Host of the page actually being shown, or null when it is not a web page. */
    fun actualHost(pageUrl: String?): String? =
        runCatching { URI(pageUrl?.trim().orEmpty()) }.getOrNull()
            ?.takeIf { it.scheme.equals("https", true) || it.scheme.equals("http", true) }
            ?.host?.lowercase()

    /**
     * The browser session may be copied to OkHttp only when the page that is
     * actually on screen belongs to the source host — never on the strength of
     * the URL the screen was opened with, since a redirect can land elsewhere.
     */
    fun maySyncSession(expectedHost: String, currentPageUrl: String?): Boolean {
        val host = actualHost(currentPageUrl) ?: return false
        if (isRemoteCleartext(currentPageUrl)) return false
        return isSameHostOrSubdomain(expectedHost, host)
    }
}
