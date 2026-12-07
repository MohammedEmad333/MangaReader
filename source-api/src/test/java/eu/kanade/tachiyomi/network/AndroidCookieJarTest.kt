package eu.kanade.tachiyomi.network

import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A minimal model of CookieManager: cookies keyed by (name, domain, path),
 * where a Set-Cookie only replaces/expires the cookie with the same key. That
 * keying is exactly why a host-only expiry cannot delete a Domain cookie.
 */
private class FakeCookieStore : AndroidCookieJar.CookieStore {
    data class Key(val name: String, val domain: String, val hostOnly: Boolean, val path: String)

    val cookies = linkedMapOf<Key, String>()
    var flushes = 0

    fun put(name: String, value: String, domain: String, hostOnly: Boolean = false, path: String = "/") {
        cookies[Key(name, domain, hostOnly, path)] = value
    }

    override fun getCookie(url: String): String? {
        val parsed = url.toHttpUrl()
        val visible = cookies.filterKeys { key ->
            val domainMatch = if (key.hostOnly) parsed.host == key.domain
            else parsed.host == key.domain || parsed.host.endsWith(".${key.domain}")
            domainMatch && parsed.encodedPath.startsWith(key.path)
        }
        return visible.entries.joinToString("; ") { "${it.key.name}=${it.value}" }.ifEmpty { null }
    }

    override fun setCookie(url: String, value: String) {
        val parsed = url.toHttpUrl()
        val parts = value.split(";").map { it.trim() }
        val name = parts.first().substringBefore("=")
        val attrs = parts.drop(1).associate { it.substringBefore("=").lowercase() to it.substringAfter("=", "") }
        val domain = attrs["domain"]?.removePrefix(".")
        val path = attrs["path"] ?: "/"
        val key = Key(name, domain ?: parsed.host, hostOnly = domain == null, path = path)
        val maxAge = attrs["max-age"]?.toIntOrNull()
        if (maxAge != null && maxAge <= 0) cookies.remove(key)
        else cookies[key] = parts.first().substringAfter("=")
    }

    override fun flush() { flushes++ }
    override fun removeAllCookies() = cookies.clear()
}

class AndroidCookieJarTest {
    private val url = "https://asuracomic.net/series/abc".toHttpUrl()

    @Test fun namesAreTrimmedSoLaterCookiesMatch() {
        assertEquals(
            listOf("session", "cf_clearance", "theme"),
            AndroidCookieJar.cookieNamesIn("session=abc; cf_clearance=xyz;theme=dark"),
        )
    }

    @Test fun valueContainingTargetNameIsNotMistakenForTheCookie() {
        assertEquals(listOf("note"), AndroidCookieJar.cookieNamesIn("note=cf_clearance=1"))
    }

    @Test fun removesClearanceThatIsNotTheFirstCookie() {
        val store = FakeCookieStore().apply {
            put("session", "abc", "asuracomic.net", hostOnly = true)
            put("cf_clearance", "stale", "asuracomic.net")
        }
        val jar = AndroidCookieJar(store)

        val removed = jar.remove(url, listOf("cf_clearance"), maxAge = 0)

        assertEquals(1, removed)
        assertFalse(jar.get(url).any { it.name == "cf_clearance" })
        assertEquals(listOf("session"), jar.get(url).map { it.name })
        assertTrue(store.flushes > 0)
    }

    @Test fun removesDomainCookieSetOnParentDomain() {
        val sub = "https://www.example.co.uk/a/b".toHttpUrl()
        val store = FakeCookieStore().apply {
            put("keep", "1", "www.example.co.uk", hostOnly = true)
            put("cf_clearance", "x", "example.co.uk")
        }
        val jar = AndroidCookieJar(store)

        jar.remove(sub, listOf("cf_clearance"), maxAge = 0)

        assertEquals(listOf("keep"), jar.get(sub).map { it.name })
    }

    @Test fun removesHostOnlyCookie() {
        val store = FakeCookieStore().apply { put("cf_clearance", "x", "asuracomic.net", hostOnly = true) }
        val jar = AndroidCookieJar(store)
        jar.remove(url, listOf("cf_clearance"), maxAge = 0)
        assertTrue(jar.get(url).isEmpty())
    }

    @Test fun doesNotTouchUnrequestedCookies() {
        val store = FakeCookieStore().apply {
            put("session", "abc", "asuracomic.net")
            put("cf_clearance", "x", "asuracomic.net")
            put("cf_clearance_extra", "y", "asuracomic.net")
        }
        val jar = AndroidCookieJar(store)
        jar.remove(url, listOf("cf_clearance"), maxAge = 0)
        assertEquals(setOf("session", "cf_clearance_extra"), jar.get(url).map { it.name }.toSet())
    }

    @Test fun removeWithoutNamesExpiresEverythingVisible() {
        val store = FakeCookieStore().apply {
            put("a", "1", "asuracomic.net")
            put("b", "2", "asuracomic.net", hostOnly = true)
        }
        val jar = AndroidCookieJar(store)
        assertEquals(2, jar.remove(url, maxAge = 0))
        assertTrue(jar.get(url).isEmpty())
    }

    @Test fun noCookiesReturnsZeroWithoutWriting() {
        val store = FakeCookieStore()
        assertEquals(0, AndroidCookieJar(store).remove(url, listOf("cf_clearance")))
        assertEquals(0, store.flushes)
    }

    @Test fun freshClearanceCanBeStoredAfterRemoval() {
        val store = FakeCookieStore().apply { put("cf_clearance", "stale", "asuracomic.net") }
        val jar = AndroidCookieJar(store)
        jar.remove(url, listOf("cf_clearance"), maxAge = 0)
        store.put("cf_clearance", "fresh", "asuracomic.net")
        assertEquals("fresh", jar.get(url).single { it.name == "cf_clearance" }.value)
    }

    @Test fun ipHostsOnlyGetHostOnlyDirectives() {
        val directives = AndroidCookieJar.expiryDirectives("http://192.168.1.5:8080/".toHttpUrl(), "a", 0)
        assertTrue(directives.none { it.contains("Domain=") })
    }

    @Test fun directivesStopAtRegistrableDomain() {
        val directives = AndroidCookieJar.expiryDirectives("https://a.b.example.com/".toHttpUrl(), "n", 0)
        val domains = directives.mapNotNull { d -> d.split("; ").firstOrNull { it.startsWith("Domain=") } }.toSet()
        assertEquals(setOf("Domain=a.b.example.com", "Domain=b.example.com", "Domain=example.com"), domains)
    }

    @Test fun directivesUseInjectedPublicSuffixRules() {
        // As the real list would answer for a multi-label public suffix.
        val directives = AndroidCookieJar.expiryDirectives(
            "https://x.site.co.uk/".toHttpUrl(), "n", 0, registrableDomain = { "site.co.uk" },
        )
        val domains = directives.mapNotNull { d -> d.split("; ").firstOrNull { it.startsWith("Domain=") } }.toSet()
        assertEquals(setOf("Domain=x.site.co.uk", "Domain=site.co.uk"), domains)
    }

    @Test fun unknownRegistrableDomainFallsBackToHostOnly() {
        val directives = AndroidCookieJar.expiryDirectives(
            "https://a.example.com/".toHttpUrl(), "n", 0, registrableDomain = { null },
        )
        assertTrue(directives.none { it.contains("Domain=") })
    }

    @Test fun registrableDomainNeverThrows() {
        // On the JVM the public suffix resource is absent; on a device it is
        // present. Either way a usable answer comes back.
        assertEquals("example.com", AndroidCookieJar.registrableDomainOf("https://a.b.example.com/".toHttpUrl()))
    }
}
