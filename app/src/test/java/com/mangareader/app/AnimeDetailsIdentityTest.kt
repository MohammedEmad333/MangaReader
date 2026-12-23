package com.mangareader.app

import eu.kanade.tachiyomi.animesource.model.SAnime
import org.junit.Assert.assertEquals
import org.junit.Test

class AnimeDetailsIdentityTest {
    private val requested = SAnime.create().apply { url = "/anime/1"; title = "Requested" }

    @Test
    fun detailsWithoutUrlOrTitleKeepTheRequestedIdentity() {
        val details = SAnime.create().apply { description = "From the page" }
        AniyomiSourceAdapter.fillMissingAnimeIdentity(details, requested)
        assertEquals("/anime/1", details.url)
        assertEquals("Requested", details.title)
        assertEquals("From the page", details.description)
    }

    @Test
    fun valuesReturnedByTheExtensionWin() {
        val details = SAnime.create().apply { url = "/anime/moved"; title = "New title" }
        AniyomiSourceAdapter.fillMissingAnimeIdentity(details, requested)
        assertEquals("/anime/moved", details.url)
        assertEquals("New title", details.title)
    }
}
