package eu.kanade.tachiyomi.network.interceptor

import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/**
 * Keeps credentials and session cookies off unencrypted connections to remote
 * hosts.
 *
 * Cleartext HTTP stays allowed in general (some sources and self-hosted
 * servers still need it), but anything sent over plain HTTP to the internet
 * can be read and replayed by anyone on the path. On such a hop:
 *
 * - `Authorization` / `Proxy-Authorization` fail the request with
 *   [CleartextCredentialException]. The user configured these on purpose, so a
 *   silent drop would look like a mysterious login failure.
 * - `Cookie` / `Cookie2` are removed and the request continues without them.
 *   A cookie may be a session identifier even without the `Secure` flag, but
 *   failing the request instead would break every HTTP site that has ever set
 *   any cookie, because OkHttp attaches cookies from the jar automatically.
 *
 * Installed as a *network* interceptor so it sees every hop, including a
 * redirect from https to http: OkHttp re-attaches jar cookies for the new URL
 * after an application interceptor has already run.
 *
 * Hosts on the local network (loopback, RFC 1918, link-local, CGNAT/Tailscale,
 * `.local`, `.lan`, `.home.arpa`, `.internal`, single-label names) are exempt,
 * because self-hosted servers such as Komga or Kavita commonly run there over
 * HTTP and the traffic never leaves the user's own network.
 *
 * Limits: this only covers the standard headers. An extension can still put a
 * password in a form body, a query string or a custom header; Yomu cannot
 * tell those apart from ordinary data. Header values are never logged or put
 * in exception messages.
 */
class CleartextCredentialInterceptor internal constructor(
    private val isLocal: (String) -> Boolean,
) : Interceptor {

    constructor() : this(::isLocalNetworkHost)

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        if (!isRemoteCleartext(request)) return chain.proceed(request)

        val blocked = blockedHeaders(request)
        if (blocked.isNotEmpty()) {
            throw CleartextCredentialException(request.url.host, blocked)
        }
        val stripped = COOKIE_HEADERS.filter { request.header(it) != null }
        if (stripped.isEmpty()) return chain.proceed(request)
        return chain.proceed(
            request.newBuilder().apply { stripped.forEach(::removeHeader) }.build(),
        )
    }

    private fun isRemoteCleartext(request: Request): Boolean =
        !request.url.isHttps && !isLocal(request.url.host)

    /** Headers that make [intercept] fail the request (values are never read). */
    internal fun blockedHeaders(request: Request): List<String> {
        if (!isRemoteCleartext(request)) return emptyList()
        return CREDENTIAL_HEADERS.filter { request.header(it) != null }
    }

    companion object {
        internal val CREDENTIAL_HEADERS = listOf("Authorization", "Proxy-Authorization")

        /** `Cookie2` is obsolete (RFC 2965) but carries the same kind of value. */
        internal val COOKIE_HEADERS = listOf("Cookie", "Cookie2")

        private val LOCAL_SUFFIXES = listOf(".localhost", ".local", ".lan", ".home.arpa", ".internal")

        /**
         * True for hosts whose traffic stays on the user's own network, which
         * are exempt from the cleartext rules. Also used by the app so the UI
         * and the challenge WebView apply the same definition.
         */
        @JvmStatic
        fun isLocalNetworkHost(rawHost: String): Boolean {
            val host = rawHost.trim().trimEnd('.').lowercase().removePrefix("[").removeSuffix("]")
            if (host.isEmpty()) return false
            if (host == "localhost" || LOCAL_SUFFIXES.any { host.endsWith(it) }) return true
            ipv4(host)?.let { return isPrivateIpv4(it) }
            if (host.contains(':')) return isPrivateIpv6(host)
            // A dotless name only resolves through local search domains.
            return !host.contains('.')
        }

        private fun ipv4(host: String): IntArray? {
            val parts = host.split('.')
            if (parts.size != 4) return null
            val octets = parts.map { part ->
                if (part.isEmpty() || part.length > 3 || !part.all(Char::isDigit)) return null
                part.toInt().takeIf { it in 0..255 } ?: return null
            }
            return octets.toIntArray()
        }

        private fun isPrivateIpv4(o: IntArray): Boolean = when {
            o[0] == 10 -> true
            o[0] == 127 -> true
            o[0] == 172 && o[1] in 16..31 -> true
            o[0] == 192 && o[1] == 168 -> true
            o[0] == 169 && o[1] == 254 -> true
            o[0] == 100 && o[1] in 64..127 -> true
            else -> false
        }

        private fun isPrivateIpv6(host: String): Boolean {
            val h = host.substringBefore('%')
            if (h == "::1") return true
            val first = h.substringBefore(':').ifEmpty { return false }
            val value = first.toIntOrNull(16) ?: return false
            return (value and 0xfe00) == 0xfc00 || // fc00::/7 unique local
                (value and 0xffc0) == 0xfe80 // fe80::/10 link-local
        }
    }
}

/** Thrown instead of sending credentials in cleartext; an IOException so callers fail the request normally. */
class CleartextCredentialException(host: String, headers: List<String>) : IOException(
    "Refusing to send ${headers.joinToString(" and ")} to $host over unencrypted HTTP. " +
        "Use an https:// address for this source.",
)
