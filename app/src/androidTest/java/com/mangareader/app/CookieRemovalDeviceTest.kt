package com.mangareader.app

import android.webkit.CookieManager
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import eu.kanade.tachiyomi.network.AndroidCookieJar
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real WebView CookieManager. Uses a reserved test domain only, and wipes it
 * before and after, so no real site session is touched.
 */
@RunWith(AndroidJUnit4::class)
class CookieRemovalDeviceTest {
    private val site = "https://yomu-cookie-test.example.com/series/1"
    private val url = site.toHttpUrl()

    private fun onMain(block: () -> Unit) =
        InstrumentationRegistry.getInstrumentation().runOnMainSync(block)

    private fun names(): Set<String> =
        CookieManager.getInstance().getCookie(site)
            ?.split(";")?.map { it.substringBefore("=").trim() }?.toSet().orEmpty()

    @Before @After fun wipe() = onMain {
        AndroidCookieJar().remove(url, maxAge = 0)
        CookieManager.getInstance().flush()
    }

    @Test fun cloudflareDomainClearanceAfterAnotherCookieIsRemovedAndSessionKept() {
        onMain {
            val cm = CookieManager.getInstance()
            cm.setCookie(site, "session=abc; Path=/")
            // How Cloudflare issues it: a Domain cookie, never the first in the header.
            cm.setCookie(site, "cf_clearance=stale; Domain=.example.com; Path=/; Secure")
            cm.flush()
        }
        assertTrue(names().containsAll(listOf("session", "cf_clearance")))

        var removed = 0
        onMain { removed = AndroidCookieJar().remove(url, listOf("cf_clearance"), maxAge = 0) }

        assertEquals(1, removed)
        assertFalse(names().contains("cf_clearance"))
        assertTrue(names().contains("session"))
    }

    @Test fun webViewHelperClearsDomainClearance() {
        onMain {
            CookieManager.getInstance().setCookie(site, "a=1; Path=/")
            CookieManager.getInstance().setCookie(site, "cf_clearance=stale; Domain=example.com; Path=/")
        }
        assertTrue(hasClearanceCookie(site))
        onMain { clearClearanceCookie(site) }
        assertFalse(hasClearanceCookie(site))
    }

    @Test fun freshClearanceCanBeIssuedAfterRemoval() {
        onMain { CookieManager.getInstance().setCookie(site, "cf_clearance=stale; Domain=.example.com; Path=/") }
        onMain { AndroidCookieJar().remove(url, listOf("cf_clearance"), maxAge = 0) }
        onMain { CookieManager.getInstance().setCookie(site, "cf_clearance=fresh; Domain=.example.com; Path=/") }
        assertEquals("fresh", AndroidCookieJar().get(url).single { it.name == "cf_clearance" }.value)
    }
}
