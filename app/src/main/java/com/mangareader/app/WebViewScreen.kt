package com.mangareader.app

import android.annotation.SuppressLint
import android.webkit.WebSettings
import android.os.Build
import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.FileDownload
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.runtime.Stable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import eu.kanade.tachiyomi.network.ClearanceUserAgents
import eu.kanade.tachiyomi.network.interceptor.CloudflareChallengeBackoff
import kotlinx.coroutines.delay

/**
 * A WebView the user can actually see and tap.
 *
 * `CloudflareInterceptor` already answers the *JavaScript* challenge in a
 * headless WebView, and that covers most protected sources. What it cannot do is
 * the interactive kind — the checkbox, or a managed challenge that decides it
 * wants one — because there is nobody there to click it. That is the entire
 * reason this screen exists: it is the same WebView, on screen, with the user
 * supplying the one thing automation can't.
 *
 * `AndroidCookieJar` and WebView share `android.webkit.CookieManager`, so
 * cookies written by the visible browser are already available to OkHttp.
 *
 * A protected page can also load successfully in WebView without Cloudflare
 * issuing a `cf_clearance` cookie. In that case the browser's native User-Agent
 * still matters: OkHttp must use the same host-specific UA or it can be blocked
 * even though the visible page loaded. A successful, same-host main-frame load
 * therefore syncs both the browser cookies and its UA before retrying Yomu.
 */
/**
 * Owns the one WebView of a [ChallengeWebViewScreen].
 *
 * Every access goes through [view], which is null before the factory runs and
 * after [destroy], so no callback can touch a destroyed WebView. Plain fields
 * that nothing renders are not snapshot state.
 */
@Stable
private class ChallengeWebViewHolder {
    var view: WebView? by mutableStateOf(null)
        private set

    /** Bumped to replace a WebView whose renderer died with a fresh one. */
    var generation by mutableIntStateOf(0)
        private set

    fun attach(webView: WebView) {
        view = webView
    }

    /** Detach, stop and destroy. Safe to call more than once and for a stale view. */
    fun destroy(target: WebView? = view) {
        if (target == null) return
        if (target === view) view = null
        runCatching {
            target.stopLoading()
            target.webChromeClient = null
            (target.parent as? ViewGroup)?.removeView(target)
            target.destroy()
        }
    }

    fun recreate() {
        destroy()
        generation++
    }
}

@SuppressLint("SetJavaScriptEnabled")
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ChallengeWebViewScreen(
    url: String,
    onSolved: () -> Unit,
    onBack: () -> Unit,
    checkSession: suspend (url: String, userAgent: String?) -> BrowserSessionResult = ::checkBrowserSession,
) {
    val context = LocalContext.current
    val expectedHost = remember(url) { hostOf(url) }
    val holder = remember(url) { ChallengeWebViewHolder() }

    var progress by remember(url) { mutableIntStateOf(0) }
    var solved by remember(url) { mutableStateOf(false) }
    var clearancePresent by remember(url) { mutableStateOf(false) }
    var browserPageReady by remember(url) { mutableStateOf(false) }
    var mainFrameHttpStatusCode by remember(url) { mutableIntStateOf(0) }
    // The page actually on screen. After a redirect this is what is trusted,
    // never the URL the screen was opened with.
    var currentPageUrl by remember(url) { mutableStateOf<String?>(null) }
    var blockedNavigation by remember(url) { mutableStateOf<String?>(null) }
    var loadFailure by remember(url) { mutableStateOf<String?>(null) }
    // Yomu's own request was still challenged with this browser session. The
    // WebView then stays open, because it is the only place the site works.
    var sessionRejected by remember(url) { mutableStateOf(false) }
    var checkingSession by remember(url) { mutableStateOf(false) }
    var sessionCheck by remember(url) { mutableIntStateOf(0) }

    // The renderer is a separate process and can die under us. Its WebView is
    // then unusable; the screen says so and offers a fresh one.
    var rendererDied by remember(url) { mutableStateOf(false) }

    // The UA this WebView presents. Read rather than set. Once this exact
    // host's page is accessible, OkHttp reuses the same UA for its requests.
    var nativeUserAgent by remember(url) { mutableStateOf<String?>(null) }

    fun createWebView(): WebView {
        val view = WebView(context)
        view.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            useWideViewPort = true
            loadWithOverviewMode = true
            // Nothing here needs local files or content providers, and a
            // challenge page has no business reaching them.
            allowFileAccess = false
            allowContentAccess = false
            @Suppress("DEPRECATION")
            allowFileAccessFromFileURLs = false
            @Suppress("DEPRECATION")
            allowUniversalAccessFromFileURLs = false
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            javaScriptCanOpenWindowsAutomatically = false
            setSupportMultipleWindows(false)
            setGeolocationEnabled(false)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) safeBrowsingEnabled = true
        }
        nativeUserAgent = view.settings.userAgentString
        CookieManager.getInstance().let { cookies ->
            cookies.setAcceptCookie(true)
            cookies.setAcceptThirdPartyCookies(view, true)
        }
        // A client keeps navigation inside this WebView — without one a redirect
        // can be handed to the system browser, whose cookie store this app
        // cannot read — and decides which navigations are allowed at all.
        view.webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(v: WebView?, request: WebResourceRequest?): Boolean {
                if (request == null || !request.isForMainFrame) return false
                return when (val d = ChallengeNavigationPolicy.decide(expectedHost, request.url?.toString())) {
                    ChallengeNavigationPolicy.Decision.Allow -> false
                    is ChallengeNavigationPolicy.Decision.Block -> {
                        blockedNavigation = d.reason
                        true
                    }
                }
            }

            override fun onPageStarted(v: WebView?, pageUrl: String?, favicon: Bitmap?) {
                if (v == null || v !== holder.view) return
                currentPageUrl = pageUrl
                browserPageReady = false
                loadFailure = null
                if (ChallengeNavigationPolicy.maySyncSession(expectedHost, pageUrl)) {
                    mainFrameHttpStatusCode = 200
                }
            }

            override fun doUpdateVisitedHistory(v: WebView?, pageUrl: String?, isReload: Boolean) {
                if (v != null && v === holder.view) currentPageUrl = pageUrl
            }

            override fun onReceivedHttpError(
                v: WebView?,
                request: WebResourceRequest?,
                errorResponse: WebResourceResponse?
            ) {
                if (v == null || v !== holder.view) return
                if (
                    request?.isForMainFrame == true &&
                    isSameHostOrSubdomain(expectedHost, request.url.host.orEmpty())
                ) {
                    mainFrameHttpStatusCode = errorResponse?.statusCode ?: 599
                }
            }

            // Network-level failures (DNS, refused connection, TLS, offline)
            // never reach onReceivedHttpError. Without this, Chromium's own
            // "site can't be reached" page finished loading with the
            // optimistic 200 from onPageStarted and was accepted as the site.
            override fun onReceivedError(v: WebView?, request: WebResourceRequest?, error: WebResourceError?) {
                if (v == null || v !== holder.view || request?.isForMainFrame != true) return
                mainFrameHttpStatusCode = MAIN_FRAME_NETWORK_ERROR
                browserPageReady = false
                loadFailure = error?.description?.toString()?.takeIf { it.isNotBlank() } ?: "network error"
            }

            override fun onPageFinished(v: WebView?, finishedUrl: String?) {
                if (v == null || v !== holder.view) return
                currentPageUrl = finishedUrl ?: currentPageUrl
                if (!ChallengeNavigationPolicy.maySyncSession(expectedHost, finishedUrl)) return

                val responseCode = mainFrameHttpStatusCode
                v.evaluateJavascript(CLOUDFLARE_CHALLENGE_DETECT_SCRIPT) { result ->
                    // The view may have been destroyed, replaced or navigated
                    // away while the script ran.
                    if (v !== holder.view || rendererDied) return@evaluateJavascript
                    if (!ChallengeNavigationPolicy.maySyncSession(expectedHost, v.url)) return@evaluateJavascript
                    if (shouldAcceptWebViewPage(responseCode, result == "true")) {
                        browserPageReady = true
                    }
                }
            }

            // Not answering this lets Android kill the whole app, with no Java
            // exception for CrashLog to see. Returning true keeps us alive.
            override fun onRenderProcessGone(v: WebView?, detail: RenderProcessGoneDetail?): Boolean {
                if (v === holder.view) rendererDied = true
                holder.destroy(v)
                return true
            }
        }
        view.webChromeClient = object : WebChromeClient() {
            override fun onProgressChanged(v: WebView?, newProgress: Int) {
                if (v === holder.view) progress = newProgress
            }
        }
        return view
    }

    // Loading is an effect of a WebView existing, not something done while
    // composing. Re-runs for a replacement WebView after renderer death.
    LaunchedEffect(holder.view, url) {
        val view = holder.view ?: return@LaunchedEffect
        // Only reached after the source request was challenged, so an existing
        // cf_clearance is one Cloudflare already rejected. Drop it (and its
        // bound UA) so a fresh verification can be issued.
        if (hasClearanceCookie(url)) {
            clearClearanceCookie(url)
            ClearanceUserAgents.remove(context, expectedHost)
        }
        clearancePresent = false
        browserPageReady = false
        mainFrameHttpStatusCode = 0
        // The first load does not pass through shouldOverrideUrlLoading, so
        // apply the same policy here: a remote http:// page is never opened.
        val initial = ChallengeNavigationPolicy.decide(expectedHost, url)
        if (initial is ChallengeNavigationPolicy.Decision.Block) {
            blockedNavigation = initial.reason
            return@LaunchedEffect
        }
        view.loadUrl(url)
    }

    // A cookie is the strongest success signal, but not the only one: Asura can
    // serve the complete manga page to WebView without issuing cf_clearance.
    // Either way the session is only synced while the page on screen is the
    // source's own host.
    LaunchedEffect(url, holder.generation, sessionCheck) {
        // After a rejection, only a clearance cookie that was not there before
        // is new evidence. Reload page restarts this effect.
        var rejectedWithClearance: Boolean? = null
        while (true) {
            if (!rendererDied && holder.view != null) {
                clearancePresent = hasClearanceCookie(url)
                val onSourceHost = ChallengeNavigationPolicy.maySyncSession(expectedHost, currentPageUrl)
                val worthChecking = rejectedWithClearance == null ||
                    (clearancePresent && rejectedWithClearance == false)
                if (onSourceHost && worthChecking && (clearancePresent || browserPageReady)) {
                    runCatching { CookieManager.getInstance().flush() }
                    // Record the UA first: the network client applies a recorded
                    // UA over the request's own, so an old one would be checked.
                    nativeUserAgent?.let { ua ->
                        runCatching { ClearanceUserAgents.set(context, expectedHost, ua) }
                    }
                    val checkedWithClearance = clearancePresent
                    checkingSession = true
                    val result = try {
                        checkSession(url, nativeUserAgent)
                    } finally {
                        checkingSession = false
                    }
                    if (result != BrowserSessionResult.STILL_BLOCKED) break
                    runCatching { ClearanceUserAgents.remove(context, expectedHost) }
                    rejectedWithClearance = checkedWithClearance
                    sessionRejected = true
                }
            }
            delay(POLL_MS)
        }

        sessionRejected = false
        // The hidden OkHttp attempt may have recorded a 60-second host cooldown
        // before the user opened this visible WebView. Clear it, otherwise the
        // immediate retry is rejected without making a network request.
        CloudflareChallengeBackoff.clearHost(expectedHost)
        solved = true
        // A beat so the user sees the challenge complete rather than the screen
        // vanishing out from under the tap.
        delay(SETTLE_MS)
        onSolved()
    }

    // The one place the WebView is torn down when the screen leaves, so it
    // cannot outlive (and leak) the Activity it was created with.
    DisposableEffect(holder) {
        onDispose {
            runCatching { CookieManager.getInstance().flush() }
            holder.destroy()
        }
    }

    // The toolbar arrow and Android Back both navigate WebView history first.
    fun navigateBack() {
        val view = holder.view
        if (!rendererDied && view != null && view.canGoBack()) view.goBack() else onBack()
    }
    BackHandler { navigateBack() }

    val shownHost = ChallengeNavigationPolicy.actualHost(currentPageUrl) ?: expectedHost

    Column(modifier = Modifier.fillMaxSize()) {
        TopAppBar(
            title = {
                // The host actually displayed, so a redirect is visible.
                Text(
                    text = shownHost,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            },
            navigationIcon = { BackButton { navigateBack() } },
            actions = {
                TextButton(
                    onClick = {
                        if (rendererDied) {
                            rendererDied = false
                            progress = 0
                            holder.recreate()
                        } else if (sessionRejected || (!clearancePresent && !browserPageReady)) {
                            sessionRejected = false
                            browserPageReady = false
                            sessionCheck++
                            mainFrameHttpStatusCode = 0
                            blockedNavigation = null
                            loadFailure = null
                            holder.view?.reload()
                        }
                    },
                    enabled = rendererDied || sessionRejected || (!clearancePresent && !browserPageReady),
                ) { Text("Reload page") }
            }
        )

        if (progress in 1..99) {
            LinearProgressIndicator(
                progress = { progress / 100f },
                modifier = Modifier.fillMaxWidth()
            )
        }

        Text(
            text = when {
                rendererDied -> "The browser view stopped unexpectedly. Tap Reload page to try again."
                solved -> "Browser session synced — returning to Yomu…"
                blockedNavigation != null -> blockedNavigation.orEmpty()
                loadFailure != null -> "The page could not be loaded ($loadFailure). Check your connection, then tap Reload page."
                checkingSession -> "The page loaded. Checking that Yomu can use this session…"
                sessionRejected -> "This page works here, but Cloudflare still blocks Yomu from loading it. " +
                    "You can keep reading in this browser view, or go back and try another source."
                clearancePresent -> "Cloudflare clearance received. Returning automatically."
                browserPageReady -> "The series page loaded successfully. Syncing its cookies and browser identity with Yomu..."
                shownHost != expectedHost.lowercase() &&
                    !isSameHostOrSubdomain(expectedHost, shownHost) ->
                    "This page is on $shownHost, not $expectedHost. Its session will not be used."
                else -> "Waiting for Cloudflare. Complete any check shown in the page. " +
                    "If the site page loads without a check, Yomu will sync that browser session automatically."
            },
            style = MaterialTheme.typography.bodySmall,
            color = when {
                rendererDied || blockedNavigation != null || loadFailure != null ||
                    (sessionRejected && !checkingSession) -> MaterialTheme.colorScheme.error
                solved || clearancePresent || browserPageReady -> MaterialTheme.colorScheme.primary
                else -> MaterialTheme.colorScheme.onSurfaceVariant
            },
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 6.dp)
        )

        // Dropped from the tree once the renderer is gone; a destroyed WebView
        // must never be handed to AndroidView. `key` gives a replacement
        // WebView its own factory call.
        if (!rendererDied) {
            key(holder.generation) {
                AndroidView(
                    factory = { createWebView().also(holder::attach) },
                    modifier = Modifier.fillMaxSize()
                )
            }
        }
    }
}

/** Name of the cookie Cloudflare issues once a challenge has been passed. */
