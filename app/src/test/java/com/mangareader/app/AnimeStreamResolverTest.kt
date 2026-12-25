package com.mangareader.app

import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.Video
import java.io.IOException
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AnimeStreamResolverTest {
    private open class Calls(override val usesHosters: Boolean = true) : AnimeStreamCalls {
        var hosterCalls = 0
        override suspend fun hosters(): List<Hoster> { hosterCalls++; return emptyList() }
        override suspend fun videosOf(hoster: Hoster): List<Video> = emptyList()
        override suspend fun videosOfEpisode(): List<Video> = emptyList()
        override suspend fun finish(video: Video): Video? = video
    }

    private val budget = AnimeStreamBudget(listMs = 2_000, videosMs = 2_000, graceMs = 100, finishMs = 1_000)
    private fun resolve(calls: AnimeStreamCalls, limits: AnimeStreamBudget = budget) =
        runBlocking { resolveAnimeStreams(calls, limits) }
    private fun hoster(name: String, videos: List<Video>? = null) = Hoster("", name, videos)

    @Test fun olderExtensionsAreNeverAskedForHosters() {
        val calls = object : Calls(usesHosters = false) {
            override suspend fun videosOfEpisode() = listOf(Video("https://v/1", "720p"))
        }
        assertEquals(listOf("https://v/1"), resolve(calls).videos.map { it.videoUrl })
        assertEquals(0, calls.hosterCalls)
    }

    @Test fun addressLeftForLaterIsFilledIn() {
        val result = resolve(object : Calls() {
            override suspend fun hosters() = listOf(hoster("a", listOf(Video("", "lazy"), Video("", "dead"))))
            override suspend fun finish(video: Video) =
                if (video.videoTitle == "lazy") video.copy(videoUrl = "https://v/lazy") else null
        })
        assertEquals(listOf("https://v/lazy"), result.videos.map { it.videoUrl })
    }

    @Test fun placeholderAddressIsNotPlayable() {
        val result = resolve(object : Calls(usesHosters = false) {
            override suspend fun videosOfEpisode() = listOf(Video("page", "720p", null as String?))
        })
        assertTrue(result.videos.isEmpty())
        assertFalse(hasStreamAddress(Video("null", "x")))
    }

    @Test fun slowMirrorDoesNotHoldBackAnAnswerButKeepsMirrorOrder() {
        val started = System.nanoTime()
        val result = resolve(object : Calls() {
            override suspend fun hosters() = listOf(hoster("late"), hoster("quick"), hoster("stuck"))
            override suspend fun videosOf(hoster: Hoster): List<Video> {
                when (hoster.hosterName) {
                    "late" -> delay(30)
                    // Extension code may block its thread and ignore cancellation.
                    "stuck" -> Thread.sleep(5_000)
                }
                return listOf(Video("https://v/${hoster.hosterName}", ""))
            }
        }, budget.copy(graceMs = 500))
        assertEquals(listOf("https://v/late", "https://v/quick"), result.videos.map { it.videoUrl })
        assertTrue((System.nanoTime() - started) / 1_000_000 < 3_000)
    }

    @Test fun failureIsReportedInsteadOfAnEmptyAnswer() {
        val failed = resolve(object : Calls(usesHosters = false) {
            override suspend fun videosOfEpisode(): List<Video> = throw IOException("HTTP error 503")
        })
        assertTrue(animeStreamFailureNote(failed).contains("HTTP error 503"))

        val missing = resolve(object : Calls() {
            override suspend fun hosters(): List<Hoster> = throw NoSuchMethodError("get\$default")
        })
        assertTrue(animeStreamFailureNote(missing).contains("get\$default"))

        val slow = resolve(object : Calls(usesHosters = false) {
            override suspend fun videosOfEpisode(): List<Video> { delay(5_000); return emptyList() }
        }, budget.copy(videosMs = 50))
        assertTrue(slow.timedOut)
        assertTrue(animeStreamFailureNote(slow).contains("too long"))

        assertTrue(animeStreamFailureNote(resolve(Calls())).contains("no playable video"))
    }

    @Test fun oneBrokenMirrorDoesNotHideAWorkingOne() {
        val result = resolve(object : Calls() {
            override suspend fun hosters() = listOf(hoster("broken"), hoster("works"))
            override suspend fun videosOf(hoster: Hoster): List<Video> =
                if (hoster.hosterName == "broken") throw IOException("gone") else listOf(Video("https://v/ok", ""))
        })
        assertEquals(listOf("https://v/ok"), result.videos.map { it.videoUrl })
        assertEquals(null, result.failure)
    }
}
