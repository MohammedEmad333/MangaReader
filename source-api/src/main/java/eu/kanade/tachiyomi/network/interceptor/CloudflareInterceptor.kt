package eu.kanade.tachiyomi.network.interceptor

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import eu.kanade.tachiyomi.network.AndroidCookieJar
import eu.kanade.tachiyomi.network.ClearanceUserAgents
import okhttp3.HttpUrl
import okhttp3.Interceptor
import okhttp3.Request
import okhttp3.Response
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

/**
 * Answers Cloudflare's JavaScript challenge in a WebView, then retries.
 *
 * The WebView stack was stripped out of this vendored API, which left every
 * Cloudflare-protected source returning a flat 403. This puts back the smallest
 * part that actually matters.
 *
 * **Why this is short.** `AndroidCookieJar` is backed by
 * `android.webkit.CookieManager` — the same store a WebView writes to. So there
 * is no cookie plumbing to write: the WebView solves the challenge, the browser
 * cookie store gains `cf_clearance`, and OkHttp picks it up on the next request
 * because it was already reading from there. All this class has to do is notice
 * the challenge, drive a WebView at it, and wait.
 *
 * **The User-Agent has to match, and the WebView picks it.** `cf_clearance` is
 * issued against the UA that solved the challenge and rejected if a later
 * request presents a different one. The visible WebView also records its native
 * UA when it can load a protected page without receiving a clearance cookie.
 * [ClearanceUserAgents] lets OkHttp reuse that host-specific browser identity.
 *
 * **What this does not do.** Cloudflare's interactive challenges — the ones with
 * a checkbox — cannot be solved by a WebView nobody can see. Those still fail,
 * and fail with the original 403 so the error message stays honest; the browse
 * screen turns that into an "Open in WebView" button, which is where a human
 * answers it.
 *
 * **A dead renderer fails this interception instead of killing the app.** The
 * WebView's renderer is a separate process; if it dies and the client does not
 * say it has handled that, Android kills the host process. There is no Java
 * exception in ours, so nothing can catch it and CrashLog cannot see it — the
 * app just closes, which is the worst diagnostic profile in this codebase. The
 * client below answers, the wait stops early, and the challenge reports the
 * same failure it would for any other unsolved challenge: the original 403.
 * Not reproduced — this is read off the code — but every Cloudflare source
 * goes through here.
 */
class CloudflareInterceptor(
    private val context: Context,
    private val cookieJar: AndroidCookieJar,
    private val userAgentProvider: () -> String
) : Interceptor {

    private val handler = Handler(Looper.getMainLooper())

    /** One solve at a time per host — see [solveChallenge]. */
    private val locks = ConcurrentHashMap<String, Any>()

    /**
     * A failed hidden WebView attempt means this host needs the visible
     * challenge flow. Do not make every queued image/chapter request start
     * another hidden WebView and wait again.
     */
    private val failureBackoff = CloudflareChallengeBackoff(FAILURE_BACKOFF_MS)

    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val response = chain.proceed(request)

        if (!response.isCloudflareChallenge()) return response

        // Never solve on a remote plain-HTTP page: the hidden WebView would
        // send this site's cookies in clear, and the clearance it earned could
        // not be used anyway, because CleartextCredentialInterceptor withholds
        // cookies from remote HTTP hosts. The challenge response is returned
        // unchanged so the user sees that Cloudflare blocked the request.
        if (!request.url.isHttps && !CleartextCredentialInterceptor.isLocalNetworkHost(request.url.host)) {
            return response
        }

        // Deliberately not closed and replaced with an exception on failure: the
        // original response still carries the headers that let awaitSuccess()
        // name Cloudflare, and "blocked by Cloudflare" is a better thing for the
        // user to read than whatever this interceptor would invent.
        val solved = runCatching { solveChallenge(request) }.getOrDefault(false)
        if (!solved) return response

        response.close()
        // The UA interceptor ran *before* this one, so `request` still carries
        // whatever UA was current when clearance didn't exist. Retrying with it
        // would present a different string than the one that just passed and be
        // rejected — the retry has to be rebuilt, not reused.
        val earned = ClearanceUserAgents.get(context, request.url.host)
        val retry = if (earned != null) {
            request.newBuilder().header("User-Agent", earned).build()
        } else {
            request
        }
        return chain.proceed(retry)
    }

    private fun Response.isCloudflareChallenge(): Boolean =
        (code == 403 || code == 503) &&
            (
                header("cf-mitigated") != null ||
                    header("cf-ray") != null ||
                    header("server")?.contains("cloudflare", ignoreCase = true) == true
                )

    /**
     * Loads the URL in a WebView and waits for clearance.
     *
     * Blocks the calling thread, which is an OkHttp one — never the main thread,
     * and the guard below makes that explicit rather than deadlocking if it ever
     * changes. The wait is a poll of the cookie store rather than a callback on
     * `onPageFinished`, because a challenge involves several navigations and the
     * only signal that actually matters is the cookie appearing.
     */
    private fun solveChallenge(request: Request): Boolean {
        if (Looper.myLooper() == Looper.getMainLooper()) return false

        val origin = request.url.newBuilder()
            .encodedPath("/")
            .query(null)
            .fragment(null)
            .build()

        // Serialised per host, and the clearance/backoff checks repeated inside
        // the lock. Image loading runs through this client too, so a browse grid
        // can 403 many times at once. The first request gets one short automatic
        // attempt; if it fails, queued requests fail fast during the cooldown
        // instead of each creating another hidden WebView.
        //
        // The lock is a `synchronized` block rather than a hand-held monitor
        // precisely so no failure path has to remember to release it — the
        // renderer-death path included, which returns normally, and any throw,
        // which unwinds through it. Anything added here should keep that
        // property rather than reintroduce a release that can be missed.
        return synchronized(locks.getOrPut(origin.host) { Any() }) {
            // If Cloudflare challenged a request that already carried
            // cf_clearance, that clearance is stale/rejected. Treating its
            // mere presence as success is what caused the verification loop:
            // we retried the same rejected cookie/UA pair without ever giving
            // WebView a chance to earn a fresh one.
            if (hasClearance(origin)) {
                runCatching {
                    cookieJar.remove(origin, listOf(CLEARANCE_COOKIE), maxAge = 0)
                    CookieManager.getInstance().flush()
                    ClearanceUserAgents.remove(context, origin.host)
                }
                failureBackoff.clear(origin.host)
            }

            if (failureBackoff.isCoolingDown(origin.host)) {
                return@synchronized false
            }

            val solved = runChallenge(request, origin)
            if (solved) {
                failureBackoff.clear(origin.host)
            } else {
                failureBackoff.recordFailure(origin.host)
            }
            solved
        }
    }

    /** The actual WebView solve. Only ever called holding the host's lock. */
    @SuppressLint("SetJavaScriptEnabled")
    private fun runChallenge(request: Request, origin: HttpUrl): Boolean {

        // Deliberately *not* set to the outgoing request's UA any more.
        //
        // Doing that was the bug: the app's default claims desktop Windows
        // Chrome, and a challenge evaluated inside an Android WebView reads
        // platform, touch support and renderer as well as the UA string. Those
        // contradict it, which is exactly what a challenge is for, so it was
        // never passable — the visible version of this looped on the checkbox
        // indefinitely. The WebView's own UA is the one it can defend, and
        // whatever passes gets recorded so OkHttp presents the same thing.
        val webView = AtomicReference<WebView?>(null)
        val solvedWith = AtomicReference<String?>(null)

        // Set from onRenderProcessGone below, read by the wait loop.
        //
        // Without this the renderer can die two seconds in and the loop still
        // polls a cookie that is never coming for the remaining twenty-eight,
        // holding the host lock the whole time.
        val rendererGone = AtomicBoolean(false)

        handler.post {
            runCatching {
                val view = WebView(context)
                webView.set(view)
                view.settings.apply {
                    javaScriptEnabled = true
                    domStorageEnabled = true
                    // A headless challenge never needs local files or content
                    // providers.
                    allowFileAccess = false
                    allowContentAccess = false
                    javaScriptCanOpenWindowsAutomatically = false
                }
                solvedWith.set(view.settings.userAgentString ?: userAgentProvider())
                CookieManager.getInstance().apply {
                    setAcceptCookie(true)
                    setAcceptThirdPartyCookies(view, true)
                }
                // A client keeps navigation inside the WebView; without one a
                // redirect can be handed off to the system browser, where the
                // cookie would land somewhere this app can't read.
                //
                // It also has to survive the renderer dying. The renderer is a
                // separate sandboxed process, and when it goes — OOM, a Chrome
                // bug, the system reclaiming it — the framework asks the client
                // what to do. A client that does not answer means Android kills
                // THIS process: no Java exception, nothing for CrashLog to
                // catch, the app simply closes. Answering `true` says we have
                // handled it and keeps the app alive.
                view.webViewClient = object : WebViewClient() {
                    // Only http(s) main-frame navigations; never hand an
                    // intent:/market:/file: link to another app or to the
                    // filesystem from a page nobody is looking at.
                    override fun shouldOverrideUrlLoading(
                        v: WebView?,
                        req: WebResourceRequest?
                    ): Boolean {
                        val url = req?.url ?: return true
                        return when (url.scheme?.lowercase()) {
                            "https" -> false
                            // Same rule as the request itself: plain HTTP
                            // only to hosts on the user's own network.
                            "http" -> !CleartextCredentialInterceptor.isLocalNetworkHost(url.host.orEmpty())
                            else -> true
                        }
                    }

                    override fun onRenderProcessGone(
                        v: WebView?,
                        detail: RenderProcessGoneDetail?
                    ): Boolean {
                        rendererGone.set(true)
                        // Cleared before destroying so the cleanup block below
                        // cannot touch a view that is already gone.
                        webView.set(null)
                        runCatching { v?.destroy() }
                        return true
                    }
                }
                view.loadUrl(request.url.toString())
            }
        }

        val deadline = System.currentTimeMillis() + TIMEOUT_MS
        var solved = false
        while (System.currentTimeMillis() < deadline) {
            // Checked before the cookie: once the renderer is gone nothing is
            // going to write one, so the remaining wait is pure dead time.
            if (rendererGone.get()) break
            if (hasClearance(origin)) {
                solved = true
                break
            }
            try {
                Thread.sleep(POLL_MS)
            } catch (e: InterruptedException) {
                // The call was cancelled. Restore the flag so OkHttp still sees
                // it, and stop waiting.
                Thread.currentThread().interrupt()
                break
            }
        }

        handler.post {
            runCatching {
                webView.get()?.stopLoading()
                webView.get()?.destroy()
            }
        }
        runCatching { CookieManager.getInstance().flush() }

        if (solved) {
            // Recorded before returning, because the retry in intercept() reads
            // it back immediately.
            solvedWith.get()?.let { ua ->
                runCatching { ClearanceUserAgents.set(context, origin.host, ua) }
            }
        }

        return solved
    }

    private fun hasClearance(origin: HttpUrl): Boolean =
        runCatching { cookieJar.get(origin).any { it.name == CLEARANCE_COOKIE } }
            .getOrDefault(false)

    private companion object {
        const val CLEARANCE_COOKIE = "cf_clearance"

        /** Give an automatic JS challenge a short chance before showing the
         *  visible WebView action. Interactive challenges need the user and
         *  should not hold the series screen behind a 30-second hidden wait. */
        const val TIMEOUT_MS = 8_000L
        const val FAILURE_BACKOFF_MS = 60_000L
        const val POLL_MS = 250L
    }
}
