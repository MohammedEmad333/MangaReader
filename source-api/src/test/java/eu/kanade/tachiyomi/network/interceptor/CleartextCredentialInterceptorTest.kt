package eu.kanade.tachiyomi.network.interceptor

import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.tls.HandshakeCertificates
import okhttp3.tls.HeldCertificate
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.TimeUnit

class CleartextCredentialInterceptorTest {

    /** What reached the (simulated) network after the interceptor ran. */
    private class Outcome(val sent: Request?)

    private val interceptor = CleartextCredentialInterceptor()

    /**
     * Runs [request] through a real OkHttp chain: the interceptor under test,
     * then a terminal interceptor that answers locally, so no network is used.
     */
    private fun run(request: Request, under: CleartextCredentialInterceptor = interceptor): Outcome {
        var sent: Request? = null
        val client = OkHttpClient.Builder()
            .addInterceptor(under)
            .addInterceptor { chain ->
                sent = chain.request()
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body("".toResponseBody()).build()
            }
            .build()
        client.newCall(request).execute().close()
        return Outcome(sent)
    }

    private fun get(url: String, vararg headers: Pair<String, String>): Request =
        Request.Builder().url(url).apply { headers.forEach { (k, v) -> header(k, v) } }.build()

    private fun expectBlocked(request: Request): CleartextCredentialException {
        try {
            run(request)
        } catch (e: CleartextCredentialException) {
            return e
        }
        fail("expected CleartextCredentialException for ${request.url}")
        throw AssertionError()
    }

    // 1-3: remote cleartext

    @Test fun remoteHttpAuthorizationIsBlocked() {
        val e = expectBlocked(get("http://example.com/api", "Authorization" to "Basic dXNlcjpodW50ZXIy"))
        assertTrue(e.message!!.contains("example.com"))
    }

    @Test fun remoteHttpProxyAuthorizationIsBlocked() {
        expectBlocked(get("http://example.com/", "Proxy-Authorization" to "Basic dXNlcjpodW50ZXIy"))
    }

    @Test fun remoteHttpCookieIsNeverTransmitted() {
        val sent = run(get("http://example.com/page", "Cookie" to "PHPSESSID=s3cr3t-session", "Accept" to "text/html")).sent!!
        assertNull(sent.header("Cookie"))
        assertEquals("text/html", sent.header("Accept"))
    }

    @Test fun remoteHttpCookie2IsNeverTransmitted() {
        assertNull(run(get("http://example.com/", "Cookie2" to "\$Version=1")).sent!!.header("Cookie2"))
    }

    // 4-5: https is unchanged

    @Test fun httpsCookieIsUnchanged() {
        val sent = run(get("https://example.com/", "Cookie" to "cf_clearance=abc; sid=1")).sent!!
        assertEquals("cf_clearance=abc; sid=1", sent.header("Cookie"))
    }

    @Test fun httpsAuthorizationIsUnchanged() {
        assertEquals("Bearer t", run(get("https://example.com/", "Authorization" to "Bearer t")).sent!!.header("Authorization"))
    }

    // 6-7: local network servers (Komga, Kavita, ...) keep working over http

    private val localUrls = listOf(
        "http://192.168.1.20:25600/api", "http://10.0.0.2/", "http://172.20.1.1/", "http://127.0.0.1:8080/",
        "http://localhost:4567/", "http://nas.local/", "http://komga.lan/", "http://server.home.arpa/",
        "http://100.101.102.103/", "http://nas/", "http://[::1]:8080/", "http://[fd00::1]/",
    )

    @Test fun localHttpCookieIsUnchanged() {
        localUrls.forEach { url ->
            assertEquals(url, "session=1", run(get(url, "Cookie" to "session=1")).sent!!.header("Cookie"))
        }
    }

    @Test fun localHttpAuthorizationIsUnchanged() {
        localUrls.forEach { url ->
            assertEquals(url, "Basic eDp5", run(get(url, "Authorization" to "Basic eDp5")).sent!!.header("Authorization"))
        }
    }

    // 8: ordinary requests

    @Test fun ordinaryRemoteHttpRequestIsUnchanged() {
        val request = get("http://example.com/chapter/1", "User-Agent" to "Yomu", "Referer" to "http://example.com/")
        val sent = run(request).sent!!
        assertEquals(request.headers, sent.headers)
        assertEquals(request.url, sent.url)
    }

    // 9: no secrets in messages

    @Test fun exceptionMessagesNeverContainHeaderValues() {
        val secret = "dXNlcjpodW50ZXIy"
        val e = expectBlocked(
            get("http://example.com/", "Authorization" to "Basic $secret", "Proxy-Authorization" to "Basic $secret", "Cookie" to "sid=$secret"),
        )
        assertFalse(e.message!!.contains(secret))
        assertTrue(e.message!!.contains("Authorization"))
    }

    @Test fun reportsWhichHeadersFailTheRequest() {
        val request = get("http://example.com/", "Authorization" to "a", "Proxy-Authorization" to "b", "Cookie" to "c")
        assertEquals(listOf("Authorization", "Proxy-Authorization"), interceptor.blockedHeaders(request))
    }

    @Test fun publicAddressesAreNotLocal() {
        listOf("8.8.8.8", "172.32.0.1", "192.169.0.1", "100.128.0.1", "example.com", "localhost.example.com", "2001:4860::8888")
            .forEach { assertFalse(it, CleartextCredentialInterceptor.isLocalNetworkHost(it)) }
    }

    // 10: https -> http redirect downgrade, with real servers.
    // Both servers run on this machine, so the policy is told to treat every
    // host as remote.

    private class AlwaysCookies(private val cookieName: String) : CookieJar {
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) = Unit
        override fun loadForRequest(url: HttpUrl): List<Cookie> =
            listOf(Cookie.Builder().name(cookieName).value("s3cr3t-session").domain(url.host).path("/").build())
    }

    private fun downgrade(configure: OkHttpClient.Builder.() -> Unit, request: (HttpUrl) -> Request): Pair<Request?, mockwebserver3.RecordedRequest> {
        val cert = HeldCertificate.Builder().addSubjectAlternativeName("localhost").build()
        val serverCerts = HandshakeCertificates.Builder().heldCertificate(cert).build()
        val clientCerts = HandshakeCertificates.Builder().addTrustedCertificate(cert.certificate).build()
        MockWebServer().use { plain ->
            MockWebServer().use { secure ->
                plain.start()
                secure.useHttps(serverCerts.sslSocketFactory())
                secure.start()
                plain.enqueue(MockResponse.Builder().code(200).body("ok").build())
                secure.enqueue(
                    MockResponse.Builder().code(302).setHeader("Location", plain.url("/landing").toString()).build(),
                )
                val client = OkHttpClient.Builder()
                    .sslSocketFactory(clientCerts.sslSocketFactory(), clientCerts.trustManager)
                    .addNetworkInterceptor(CleartextCredentialInterceptor { false })
                    .apply(configure)
                    .build()
                val start = request(secure.url("/start"))
                client.newCall(start).execute().use { assertEquals(200, it.code) }
                val first = secure.takeRequest(5, TimeUnit.SECONDS)
                val second = plain.takeRequest(5, TimeUnit.SECONDS)!!
                assertEquals("https", first?.url?.scheme)
                return first?.let { Request.Builder().url(it.url).headers(it.headers).build() } to second
            }
        }
    }

    @Test fun redirectToRemoteHttpDoesNotCarryCookies() {
        val (secureHop, plainHop) = downgrade({ cookieJar(AlwaysCookies("sid")) }) { Request.Builder().url(it).build() }
        assertEquals("sid=s3cr3t-session", secureHop!!.header("Cookie"))
        assertNull(plainHop.headers["Cookie"])
    }

    @Test fun redirectToRemoteHttpDoesNotCarryAuthorization() {
        val (secureHop, plainHop) = downgrade({}) { Request.Builder().url(it).header("Authorization", "Bearer t0k3n").build() }
        assertEquals("Bearer t0k3n", secureHop!!.header("Authorization"))
        assertNull(plainHop.headers["Authorization"])
        assertNull(plainHop.headers["Proxy-Authorization"])
    }
}
