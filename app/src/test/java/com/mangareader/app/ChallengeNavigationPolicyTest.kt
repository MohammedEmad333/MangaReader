package com.mangareader.app

import com.mangareader.app.ChallengeNavigationPolicy.Decision
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChallengeNavigationPolicyTest {
    private val host = "asuracomic.net"

    @Test fun allowsSameHostAndSubdomains() {
        assertEquals(Decision.Allow, ChallengeNavigationPolicy.decide(host, "https://asuracomic.net/series/x"))
        assertEquals(Decision.Allow, ChallengeNavigationPolicy.decide(host, "https://www.asuracomic.net/"))
        assertEquals(Decision.Allow, ChallengeNavigationPolicy.decide(host, "https://gg.asuracomic.net/a?b=c"))
    }

    @Test fun remotePlainHttpIsNeverOpened() {
        listOf("http://asuracomic.net/", "http://www.asuracomic.net/series/x", "HTTP://gg.asuracomic.net/").forEach {
            val d = ChallengeNavigationPolicy.decide(host, it)
            assertTrue(it, d is Decision.Block)
            assertTrue((d as Decision.Block).reason.contains("unencrypted"))
        }
    }

    @Test fun localPlainHttpStillWorks() {
        assertEquals(Decision.Allow, ChallengeNavigationPolicy.decide("192.168.1.20", "http://192.168.1.20:25600/"))
        assertEquals(Decision.Allow, ChallengeNavigationPolicy.decide("komga.lan", "http://komga.lan/series/1"))
        assertEquals(Decision.Allow, ChallengeNavigationPolicy.decide("localhost", "http://localhost:8080/"))
        assertTrue(ChallengeNavigationPolicy.maySyncSession("komga.lan", "http://komga.lan/"))
    }

    @Test fun sessionIsNeverSyncedFromRemotePlainHttp() {
        assertFalse(ChallengeNavigationPolicy.maySyncSession(host, "http://asuracomic.net/series/x"))
        assertTrue(ChallengeNavigationPolicy.maySyncSession(host, "https://asuracomic.net/series/x"))
    }

    @Test fun remoteCleartextDetection() {
        assertTrue(ChallengeNavigationPolicy.isRemoteCleartext("http://example.com/"))
        assertFalse(ChallengeNavigationPolicy.isRemoteCleartext("https://example.com/"))
        assertFalse(ChallengeNavigationPolicy.isRemoteCleartext("http://10.0.0.2/"))
        assertFalse(ChallengeNavigationPolicy.isRemoteCleartext(null))
    }

    @Test fun blocksOtherSitesIncludingLookalikes() {
        listOf(
            "https://evil.example/", "https://asuracomic.net.evil.example/",
            "https://notasuracomic.net/", "https://ads.doubleclick.net/redirect",
        ).forEach { assertTrue(it, ChallengeNavigationPolicy.decide(host, it) is Decision.Block) }
    }

    @Test fun blocksNonWebSchemes() {
        listOf(
            "intent://scan/#Intent;scheme=zxing;end", "market://details?id=x", "file:///data/data/x",
            "content://com.mangareader.app.fileprovider/x", "javascript:alert(1)", "about:blank", "",
        ).forEach { assertTrue(it, ChallengeNavigationPolicy.decide(host, it) is Decision.Block) }
        assertTrue(ChallengeNavigationPolicy.decide(host, null) is Decision.Block)
    }

    @Test fun blockReasonNamesTheBlockedHost() {
        val d = ChallengeNavigationPolicy.decide(host, "https://evil.example/x") as Decision.Block
        assertTrue(d.reason.contains("evil.example"))
    }

    @Test fun sessionSyncFollowsTheActualPageNotTheOpenedUrl() {
        assertTrue(ChallengeNavigationPolicy.maySyncSession(host, "https://asuracomic.net/series/x"))
        // After a redirect to another site, the original host must not be trusted.
        assertFalse(ChallengeNavigationPolicy.maySyncSession(host, "https://evil.example/"))
        assertFalse(ChallengeNavigationPolicy.maySyncSession(host, null))
        assertFalse(ChallengeNavigationPolicy.maySyncSession(host, "file:///sdcard/x.html"))
    }

    @Test fun actualHostIsLowercasedAndWebOnly() {
        assertEquals("asuracomic.net", ChallengeNavigationPolicy.actualHost("https://AsuraComic.NET/x"))
        assertEquals(null, ChallengeNavigationPolicy.actualHost("data:text/html,hi"))
    }
}
