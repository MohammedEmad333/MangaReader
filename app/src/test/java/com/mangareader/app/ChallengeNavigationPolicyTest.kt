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
        assertEquals(Decision.Allow, ChallengeNavigationPolicy.decide(host, "http://asuracomic.net/"))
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
