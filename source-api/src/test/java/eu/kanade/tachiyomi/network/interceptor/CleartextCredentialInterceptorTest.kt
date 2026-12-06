package eu.kanade.tachiyomi.network.interceptor

import okhttp3.Call
import okhttp3.Connection
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.util.concurrent.TimeUnit

class CleartextCredentialInterceptorTest {

    private class RecordingChain(private val request: Request) : Interceptor.Chain {
        var proceeded = false
        override fun request() = request
        override fun proceed(request: Request): Response {
            proceeded = true
            return Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK").build()
        }
        override fun connection(): Connection? = null
        override fun call(): Call = throw UnsupportedOperationException()
        override fun connectTimeoutMillis() = 0
        override fun withConnectTimeout(timeout: Int, unit: TimeUnit) = this
        override fun readTimeoutMillis() = 0
        override fun withReadTimeout(timeout: Int, unit: TimeUnit) = this
        override fun writeTimeoutMillis() = 0
        override fun withWriteTimeout(timeout: Int, unit: TimeUnit) = this
    }

    private val interceptor = CleartextCredentialInterceptor()

    private fun run(request: Request): RecordingChain = RecordingChain(request).also { interceptor.intercept(it) }

    @Test fun blocksAuthorizationOverRemoteHttp() {
        val chain = RecordingChain(Request.Builder().url("http://example.com/api").header("Authorization", "Basic eDp5").build())
        try {
            interceptor.intercept(chain)
            fail("expected CleartextCredentialException")
        } catch (e: CleartextCredentialException) {
            assertTrue(e.message!!.contains("example.com"))
            assertFalse("credential value must not leak into the message", e.message!!.contains("eDp5"))
        }
        assertFalse(chain.proceeded)
    }

    @Test fun blocksProxyAuthorizationOverRemoteHttp() {
        val chain = RecordingChain(Request.Builder().url("http://example.com/").header("Proxy-Authorization", "Basic eDp5").build())
        try { interceptor.intercept(chain); fail() } catch (_: CleartextCredentialException) {}
    }

    @Test fun allowsAuthorizationOverHttps() {
        assertTrue(run(Request.Builder().url("https://example.com/").header("Authorization", "Bearer t").build()).proceeded)
    }

    @Test fun allowsPlainHttpWithoutCredentials() {
        assertTrue(run(Request.Builder().url("http://example.com/").header("Cookie", "a=b").build()).proceeded)
    }

    @Test fun allowsCredentialsToLocalNetworkServers() {
        listOf(
            "http://192.168.1.20:25600/api", "http://10.0.0.2/", "http://172.20.1.1/", "http://127.0.0.1:8080/",
            "http://localhost:4567/", "http://nas.local/", "http://komga.lan/", "http://server.home.arpa/",
            "http://100.101.102.103/", "http://nas/", "http://[::1]:8080/", "http://[fd00::1]/",
        ).forEach { url ->
            assertTrue(url, run(Request.Builder().url(url).header("Authorization", "Basic eDp5").build()).proceeded)
        }
    }

    @Test fun publicAddressesAreNotLocal() {
        listOf("8.8.8.8", "172.32.0.1", "192.169.0.1", "100.128.0.1", "example.com", "localhost.example.com", "2001:4860::8888")
            .forEach { assertFalse(it, CleartextCredentialInterceptor.isLocalNetworkHost(it)) }
    }

    @Test fun reportsWhichHeadersWouldBeBlocked() {
        val request = Request.Builder().url("http://example.com/")
            .header("Authorization", "a").header("Proxy-Authorization", "b").build()
        assertEquals(listOf("Authorization", "Proxy-Authorization"), interceptor.blockedHeaders(request))
    }
}
