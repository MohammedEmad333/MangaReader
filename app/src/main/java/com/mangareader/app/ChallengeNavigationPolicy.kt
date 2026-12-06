package com.mangareader.app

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
        return Decision.Allow
    }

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
        return isSameHostOrSubdomain(expectedHost, host)
    }
}
