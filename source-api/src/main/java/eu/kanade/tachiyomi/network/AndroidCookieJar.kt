package eu.kanade.tachiyomi.network

import android.webkit.CookieManager
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl

/**
 * OkHttp cookie jar backed by the WebView cookie store, so cookies earned in a
 * WebView (Cloudflare clearance, logins) are visible to OkHttp and vice versa.
 *
 * The public surface — [get], [remove] and [removeAll] — matches Mihon's
 * AndroidCookieJar because extensions call it through `network.cookieJar`.
 */
class AndroidCookieJar internal constructor(
    private val store: CookieStore,
) : CookieJar {

    constructor() : this(WebViewCookieStore)

    /** The three CookieManager calls this jar needs, so the logic is JVM-testable. */
    internal interface CookieStore {
        fun getCookie(url: String): String?
        fun setCookie(url: String, value: String)
        fun flush()
        fun removeAllCookies()
    }

    private object WebViewCookieStore : CookieStore {
        private val manager: CookieManager get() = CookieManager.getInstance()
        override fun getCookie(url: String): String? = manager.getCookie(url)
        override fun setCookie(url: String, value: String) = manager.setCookie(url, value)
        override fun flush() = manager.flush()
        override fun removeAllCookies() = manager.removeAllCookies(null)
    }

    override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
        val urlString = url.toString()

        cookies.forEach { store.setCookie(urlString, it.toString()) }
    }

    override fun loadForRequest(url: HttpUrl): List<Cookie> {
        return get(url)
    }

    fun get(url: HttpUrl): List<Cookie> {
        val cookies = store.getCookie(url.toString())

        return if (!cookies.isNullOrEmpty()) {
            cookies.split(";").mapNotNull { Cookie.parse(url, it.trim()) }
        } else {
            emptyList()
        }
    }

    /**
     * Expires cookies visible to [url] and returns how many distinct names were
     * expired.
     *
     * `CookieManager.getCookie()` returns `"a=1; b=2"`: every name after the
     * first carries a leading space. The previous implementation compared the
     * untrimmed name, so `cf_clearance` was only ever removed when it happened
     * to be the first cookie — a rejected Cloudflare clearance then survived,
     * and the challenge flow kept retrying the same stale cookie.
     *
     * The header does not say which Domain/Path a cookie was set with, and a
     * Set-Cookie only replaces a cookie with the same (name, domain, path). So
     * each name is expired as a host-only cookie and as a domain cookie for the
     * host and every parent up to the registrable domain, always at Path=/ and
     * at the URL's own path. Only cookies whose name exactly matches one of
     * [cookieNames] are touched.
     */
    fun remove(url: HttpUrl, cookieNames: List<String>? = null, maxAge: Int = -1): Int {
        val urlString = url.toString()
        val header = store.getCookie(urlString) ?: return 0

        val names = cookieNamesIn(header).let { present ->
            if (cookieNames != null) present.filter { it in cookieNames } else present
        }
        if (names.isEmpty()) return 0

        names.forEach { name ->
            expiryDirectives(url, name, maxAge).forEach { store.setCookie(urlString, it) }
        }
        store.flush()
        return names.size
    }

    fun removeAll() {
        store.removeAllCookies()
    }

    internal companion object {
        /** Distinct, trimmed cookie names from a `Cookie:`-style header, in order. */
        fun cookieNamesIn(header: String): List<String> =
            header.split(";")
                .map { it.substringBefore("=").trim() }
                .filter { it.isNotEmpty() }
                .distinct()

        /**
         * Set-Cookie strings that expire [name] for every (domain, path) pair it
         * could have been stored under for [url]. Max-Age <= 0 expires a cookie
         * immediately; a positive value is passed through unchanged for callers
         * that use this to shorten a cookie's lifetime.
         */
        fun expiryDirectives(
            url: HttpUrl,
            name: String,
            maxAge: Int,
            registrableDomain: (HttpUrl) -> String? = ::registrableDomainOf,
        ): List<String> {
            val host = url.host
            val paths = linkedSetOf("/", defaultPath(url))
            val domains = buildList {
                val top = registrableDomain(url)
                if (top != null && !isIpAddress(host)) {
                    var candidate = host
                    while (true) {
                        add(candidate)
                        if (candidate == top) break
                        val dot = candidate.indexOf('.')
                        if (dot < 0) break
                        candidate = candidate.substring(dot + 1)
                    }
                }
            }
            return buildList {
                paths.forEach { path ->
                    // Host-only cookie (set without a Domain attribute).
                    add("$name=; Max-Age=$maxAge; Path=$path")
                    domains.forEach { domain ->
                        add("$name=; Max-Age=$maxAge; Path=$path; Domain=$domain")
                    }
                }
            }
        }

        /**
         * The registrable domain ("eTLD+1") of [url], from OkHttp's public
         * suffix list. If that list cannot be loaded, fall back to the last two
         * labels: an expiry directive for a public suffix such as `co.uk` is
         * simply ignored by CookieManager, so over-reaching is harmless, while
         * throwing here would leave the cookie in place.
         */
        internal fun registrableDomainOf(url: HttpUrl): String? =
            runCatching { url.topPrivateDomain() }.getOrElse {
                url.host.split('.').takeLast(2).takeIf { it.size == 2 }?.joinToString(".")
            }

        /** RFC 6265 §5.1.4 default-path for a URL. */
        private fun defaultPath(url: HttpUrl): String {
            val path = url.encodedPath
            val lastSlash = path.lastIndexOf('/')
            return if (lastSlash <= 0) "/" else path.substring(0, lastSlash)
        }

        private fun isIpAddress(host: String): Boolean =
            host.contains(':') || host.all { it.isDigit() || it == '.' }
    }
}
