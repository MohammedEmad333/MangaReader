package com.mangareader.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CleartextSiteWarningTest {
    @Test fun remoteHttpSourcesAreWarnedAbout() {
        assertTrue(isCleartextSiteUrl("http://example.com"))
        assertTrue(isCleartextSiteUrl(" HTTP://manga.example.org/path "))
    }

    @Test fun httpsAndLocalServersAreNot() {
        listOf(
            "https://example.com", "http://192.168.1.20:25600", "http://localhost:8080",
            "http://komga.lan", "http://nas.local", "http://[::1]:5000",
        ).forEach { assertFalse(it, isCleartextSiteUrl(it)) }
    }

    @Test fun unparseableOrMissingAddressesAreNot() {
        assertFalse(isCleartextSiteUrl(null))
        assertFalse(isCleartextSiteUrl(""))
        assertFalse(isCleartextSiteUrl("not a url"))
    }
}
