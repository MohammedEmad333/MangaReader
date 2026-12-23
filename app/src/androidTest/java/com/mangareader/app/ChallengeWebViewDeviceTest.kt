package com.mangareader.app

import androidx.activity.ComponentActivity
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real WebView inside Compose. Loads a reserved, unreachable test domain, so
 * no real site is contacted and no cookies are earned.
 */
@RunWith(AndroidJUnit4::class)
class ChallengeWebViewDeviceTest {
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()

    private val url = "https://yomu-webview-test.invalid/series/1"

    private fun findWebViews(): List<WebView> {
        val found = mutableListOf<WebView>()
        fun walk(v: View) {
            if (v is WebView) found += v
            if (v is ViewGroup) for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        rule.runOnUiThread { walk(rule.activity.window.decorView) }
        return found
    }

    @Test fun createsExactlyOneHardenedWebViewAndDestroysItOnDispose() {
        var shown by mutableStateOf(true)
        rule.setContent {
            if (shown) ChallengeWebViewScreen(url = url, onSolved = {}, onBack = {})
        }
        rule.waitForIdle()
        val views = findWebViews()
        assertEquals(1, views.size)
        rule.runOnUiThread {
            val settings = views.single().settings
            assertTrue(!settings.allowFileAccess)
            assertTrue(!settings.allowContentAccess)
        }

        // Recomposition must not create a second WebView.
        rule.runOnUiThread { rule.activity.window.decorView.requestLayout() }
        rule.waitForIdle()
        assertEquals(1, findWebViews().size)

        shown = false
        rule.waitForIdle()
        assertTrue(findWebViews().isEmpty())
    }

    @Test fun rendererCrashIsHandledAndReloadCreatesAFreshWebView() {
        rule.setContent { ChallengeWebViewScreen(url = url, onSolved = {}, onBack = {}) }
        rule.waitForIdle()
        val first = findWebViews().single()

        // What the framework does when the renderer dies; returning false
        // here would let Android kill the app process.
        var handled = false
        rule.runOnUiThread {
            handled = first.webViewClient.onRenderProcessGone(first, null)
        }
        assertTrue(handled)
        rule.waitForIdle()
        assertTrue(findWebViews().isEmpty())
        rule.onNodeWithText("The browser view stopped unexpectedly", substring = true).assertExists()

        rule.onNodeWithText("Reload page").performClick()
        rule.waitForIdle()
        val second = findWebViews().singleOrNull()
        assertNotNull(second)
        assertTrue(second !== first)
    }

    @Test fun offSiteAndNonWebNavigationsAreRefused() {
        rule.setContent { ChallengeWebViewScreen(url = url, onSolved = {}, onBack = {}) }
        rule.waitForIdle()
        val view = findWebViews().single()
        fun request(target: String) = object : android.webkit.WebResourceRequest {
            override fun getUrl() = android.net.Uri.parse(target)
            override fun isForMainFrame() = true
            override fun isRedirect() = true
            override fun hasGesture() = false
            override fun getMethod() = "GET"
            override fun getRequestHeaders() = emptyMap<String, String>()
        }
        var offSite = false
        var intentLink = false
        var sameSite = true
        rule.runOnUiThread {
            offSite = view.webViewClient.shouldOverrideUrlLoading(view, request("https://evil.example/"))
            intentLink = view.webViewClient.shouldOverrideUrlLoading(view, request("intent://x#Intent;end"))
            sameSite = view.webViewClient.shouldOverrideUrlLoading(view, request("https://yomu-webview-test.invalid/next"))
        }
        assertTrue(offSite)
        assertTrue(intentLink)
        assertTrue(!sameSite)
        rule.waitForIdle()
        rule.onNodeWithText("Blocked", substring = true).assertExists()
    }

    /** The test host never resolves: the WebView shows Chromium's error page. */
    @Test fun unreachableSiteIsNotReportedAsLoaded() {
        var solved = false
        rule.setContent { ChallengeWebViewScreen(url = url, onSolved = { solved = true }, onBack = {}) }
        rule.waitUntil(timeoutMillis = 20_000) {
            rule.onAllNodesWithText("could not be loaded", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        rule.onNodeWithText("loaded successfully", substring = true).assertDoesNotExist()
        assertTrue(!solved)
    }

    @Test fun remotePlainHttpIsNeitherOpenedNorNavigatedTo() {
        rule.setContent { ChallengeWebViewScreen(url = "http://yomu-webview-test.invalid/series/1", onSolved = {}, onBack = {}) }
        rule.waitForIdle()
        // The initial load itself is refused, with the reason on screen.
        rule.onNodeWithText("unencrypted", substring = true).assertExists()
        val view = findWebViews().single()
        var loadedUrl: String? = "unset"
        var downgrade = false
        rule.runOnUiThread {
            loadedUrl = view.url
            downgrade = view.webViewClient.shouldOverrideUrlLoading(
                view,
                object : android.webkit.WebResourceRequest {
                    override fun getUrl() = android.net.Uri.parse("http://yomu-webview-test.invalid/next")
                    override fun isForMainFrame() = true
                    override fun isRedirect() = true
                    override fun hasGesture() = false
                    override fun getMethod() = "GET"
                    override fun getRequestHeaders() = emptyMap<String, String>()
                },
            )
        }
        assertTrue("remote http navigation must be overridden", downgrade)
        assertTrue("nothing may have been loaded, got $loadedUrl", loadedUrl == null || loadedUrl == "about:blank")
    }

    /** Serves one plain page on loopback, the only place http:// is allowed. */
    private fun withLocalPage(block: (String) -> Unit) {
        val server = java.net.ServerSocket(0, 50, java.net.InetAddress.getByName("127.0.0.1"))
        val worker = Thread {
            while (!server.isClosed) {
                runCatching {
                    server.accept().use { socket ->
                        val reader = socket.getInputStream().bufferedReader()
                        while (!reader.readLine().isNullOrEmpty()) Unit
                        val body = "<html><title>Series</title><body>Chapters</body></html>"
                        socket.getOutputStream().write(
                            ("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: ${body.length}\r\n" +
                                "Connection: close\r\n\r\n$body").toByteArray(),
                        )
                    }
                }
            }
        }.apply { isDaemon = true; start() }
        try {
            block("http://127.0.0.1:${server.localPort}/series/1")
        } finally {
            server.close()
            worker.join(2_000)
        }
    }

    @Test fun pageThatYomuStillCannotLoadStaysOpenInsteadOfReturning() = withLocalPage { page ->
        var solved = false
        var checks = 0
        rule.setContent {
            ChallengeWebViewScreen(
                url = page, onSolved = { solved = true }, onBack = {},
                checkSession = { _, _ -> checks++; BrowserSessionResult.STILL_BLOCKED },
            )
        }
        rule.waitUntil(timeoutMillis = 20_000) {
            rule.onAllNodesWithText("still blocks Yomu", substring = true).fetchSemanticsNodes().isNotEmpty()
        }
        Thread.sleep(1_500)
        rule.waitForIdle()
        assertTrue(!solved)
        assertEquals("a rejected session must not be checked in a loop", 1, checks)
        assertEquals(1, findWebViews().size)
    }

    @Test fun usableSessionStillReturnsAutomatically() = withLocalPage { page ->
        var solved = false
        rule.setContent {
            ChallengeWebViewScreen(
                url = page, onSolved = { solved = true }, onBack = {},
                checkSession = { _, _ -> BrowserSessionResult.USABLE },
            )
        }
        rule.waitUntil(timeoutMillis = 20_000) { solved }
    }
}
