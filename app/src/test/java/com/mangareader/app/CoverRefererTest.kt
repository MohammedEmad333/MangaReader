package com.mangareader.app

import mockwebserver3.Dispatcher
import mockwebserver3.MockResponse
import mockwebserver3.MockWebServer
import mockwebserver3.RecordedRequest
import okhttp3.OkHttpClient
import okhttp3.Request
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class CoverRefererTest {
    private fun fetch(server: MockWebServer): Int {
        val client = OkHttpClient.Builder()
            .addInterceptor { CoverHeaders.proceedWithRememberedReferer(it, it.request()) }
            .build()
        return client.newCall(Request.Builder().url(server.url("/thumb/a.webp")).build())
            .execute().use { it.code }
    }

    @Test fun refusedCoverIsRetriedOnceWithItsSourcesReferer() {
        MockWebServer().use { server ->
            server.dispatcher = object : Dispatcher() {
                override fun dispatch(request: RecordedRequest) =
                    MockResponse(code = if (request.headers["Referer"] == "https://comics.example/") 200 else 403)
            }
            server.start()
            assertEquals(403, fetch(server))
            assertEquals(1, server.requestCount)

            CoverHeaders.remember(server.url("/thumb/b.webp").toString(), "https://comics.example/")
            assertEquals(200, fetch(server))
            assertEquals(3, server.requestCount)
        }
    }

    @Test fun hostIsReadWithoutPortPathOrCredentials() {
        assertEquals("cdn.example.com", CoverHeaders.coverHost("https://CDN.example.com:8443/a?b#c"))
        assertEquals("example.com", CoverHeaders.coverHost("https://user@example.com"))
        assertNull(CoverHeaders.coverHost("/data/user/0/cover.jpg"))
        assertNull(CoverHeaders.coverHost(null))
    }
}
