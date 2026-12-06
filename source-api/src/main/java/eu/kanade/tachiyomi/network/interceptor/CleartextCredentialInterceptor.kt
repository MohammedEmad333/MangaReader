package eu.kanade.tachiyomi.network.interceptor

import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.io.IOException

/**
 * Refuses to put credentials on an unencrypted connection to a remote host.
 *
 * Cleartext HTTP stays allowed in general (some sources and self-hosted
 * servers still need it), but an `Authorization` or `Proxy-Authorization`
 * header sent over plain HTTP to the internet can be read by anyone on the
 * path. Installed as a *network* interceptor so it sees every hop, including a
 * redirect that downgrades https to http on the same host — OkHttp keeps
 * `Authorization` on same-host redirects, and an application interceptor never
 * sees the redirected request.
 *
 * Hosts on the local network (loopback, RFC 1918, link-local, CGNAT/Tailscale,
 * `.local`, `.lan`, `.home.arpa`, `.internal`, single-label names) are exempt,
 * because self-hosted servers such as Komga or Kavita commonly run there over
 * HTTP and the traffic never leaves the user's own network.
 *
 * Cookies are not stripped: `CookieManager` never returns `Secure` cookies for
 * an `http://` URL, so whatever cookies reach this point were issued for
 * cleartext use by that site itself.
 */
class CleartextCredentialInterceptor internal constructor(
    private val isLocal: (String) -> Boolean,
) : Interceptor {

    constructor() : this(::isLocalNetworkHost)

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val blocked = blockedHeaders(request)
        if (blocked.isNotEmpty()) {
            throw CleartextCredentialException(request.url.host, blocked)
        }
        return chain.proceed(request)
    }

    internal fun blockedHeaders(request: Request): List<String> {
        if (request.url.isHttps || isLocal(request.url.host)) return emptyList()
        return CREDENTIAL_HEADERS.filter { request.header(it) != null }
    }

    internal companion object {
        val CREDENTIAL_HEADERS = listOf("Authorization", "Proxy-Authorization")

        private val LOCAL_SUFFIXES = listOf(".localhost", ".local", ".lan", ".home.arpa", ".internal")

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
