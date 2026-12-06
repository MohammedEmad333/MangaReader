package eu.kanade.tachiyomi.network.interceptor

import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

class CleartextCredentialInterceptorTest {

    /**
     * Runs [request] through a real OkHttp chain: the interceptor under test,
     * then a terminal interceptor that answers locally, so no network is used.
     * (A hand-written Interceptor.Chain would have to track OkHttp's growing
     * interface.)
     */
    private class Outcome(val proceeded: Boolean)

    private val interceptor = CleartextCredentialInterceptor()

    private fun run(request: Request): Outcome {
        var proceeded = false
        val client = OkHttpClient.Builder()
            .addInterceptor(interceptor)
            .addInterceptor { chain ->
                proceeded = true
                Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(200).message("OK").body("".toResponseBody()).build()
            }
            .build()
        client.newCall(request).execute().close()
        return Outcome(proceeded)
    }

    @Test fun blocksAuthorizationOverRemoteHttp() {
        val request = Request.Builder().url("http://example.com/api").header("Authorization", "Basic eDp5").build()
        try {
            run(request)
            fail("expected CleartextCredentialException")
        } catch (e: CleartextCredentialException) {
            assertTrue(e.message!!.contains("example.com"))
            assertFalse("credential value must not leak into the message", e.message!!.contains("eDp5"))
        }
    }

    @Test fun blocksProxyAuthorizationOverRemoteHttp() {
        val request = Request.Builder().url("http://example.com/").header("Proxy-Authorization", "Basic eDp5").build()
        try { run(request); fail() } catch (_: CleartextCredentialException) {}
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
