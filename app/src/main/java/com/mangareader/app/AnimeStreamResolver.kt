package com.mangareader.app

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withTimeoutOrNull

/** Playable videos, or the reason there are none. */
internal data class AnimeStreams(
    val videos: List<Video>,
    val failure: Throwable? = null,
    val timedOut: Boolean = false,
)

/** The extension calls involved in finding a stream, kept apart so they can be tested. */
internal interface AnimeStreamCalls {
    /** False for extensions that predate hosters (extensions-lib 14 and 15). */
    val usesHosters: Boolean
    suspend fun hosters(): List<Hoster>
    suspend fun videosOf(hoster: Hoster): List<Video>
    suspend fun videosOfEpisode(): List<Video>
    /** Fills in an address the extension left for later. Null when it has none. */
    suspend fun finish(video: Video): Video?
}

internal data class AnimeStreamBudget(
    val listMs: Long = 20_000L,
    /** Finding an address can take an extension several requests in a row. */
    val videosMs: Long = 30_000L,
    /** How long slower mirrors may still join once one has answered. */
    val graceMs: Long = 4_000L,
    val finishMs: Long = 15_000L,
)

/**
 * Finds the streams of an episode without letting one slow mirror hold the
 * chooser open, and without cutting off a source that is merely slow.
 *
 * Extension code may block its thread and ignore cancellation. It therefore
 * runs in a scope of its own that is abandoned on return rather than awaited,
 * which is what makes the budgets real.
 */
internal suspend fun resolveAnimeStreams(
    calls: AnimeStreamCalls,
    budget: AnimeStreamBudget = AnimeStreamBudget(),
): AnimeStreams {
    val worker = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    var failure: Throwable? = null
    var timedOut = false

    suspend fun <T : Any> attempt(limitMs: Long, block: suspend () -> T): T? {
        val result = worker.async { runCatching { block() } }
        val done = try {
            withTimeoutOrNull(limitMs) { result.await() }
        } catch (cancelled: CancellationException) {
            currentCoroutineContext().ensureActive()
            Result.failure(cancelled)
        }
        if (done == null) {
            timedOut = true
            return null
        }
        return done.getOrElse {
            if (failure == null) failure = it
            null
        }
    }

    suspend fun finishAll(videos: List<Video>): List<Video> {
        if (videos.isEmpty()) return videos
        val gate = Semaphore(4)
        val slots = videos.map { video ->
            worker.async { runCatching { gate.withPermit { calls.finish(video) } } }
        }
        val deadline = System.nanoTime() + budget.finishMs * 1_000_000L
        return slots.mapNotNull { slot ->
            val left = ((deadline - System.nanoTime()) / 1_000_000L).coerceAtLeast(1L)
            val done = attempt(left) { slot.await() }
            done?.getOrElse {
                if (failure == null) failure = it
                null
            }?.takeIf { hasStreamAddress(it) }
        }
    }

    suspend fun fromHosters(hosters: List<Hoster>): List<Video> {
        // A hoster that already carries its videos needs no further request.
        val ready = hosters.flatMap { it.videoList.orEmpty() }
        if (ready.isNotEmpty()) return finishAll(ready)
        val pending = hosters.filter { it.videoList == null }
        if (pending.isEmpty()) return emptyList()

        val answers = Channel<Pair<Int, Result<List<Video>>>>(Channel.UNLIMITED)
        pending.forEachIndexed { index, hoster ->
            worker.launch { answers.send(index to runCatching { calls.videosOf(hoster) }) }
        }
        val found = sortedMapOf<Int, List<Video>>()
        var deadline = System.nanoTime() + budget.videosMs * 1_000_000L
        var waiting = pending.size
        while (waiting > 0) {
            val left = (deadline - System.nanoTime()) / 1_000_000L
            val answer = if (left > 0) withTimeoutOrNull(left) { answers.receive() } else null
            if (answer == null) {
                if (found.isEmpty()) timedOut = true
                break
            }
            waiting--
            val videos = answer.second.getOrElse {
                if (failure == null) failure = it
                emptyList()
            }
            if (videos.isNotEmpty()) {
                if (found.isEmpty()) {
                    deadline = minOf(deadline, System.nanoTime() + budget.graceMs * 1_000_000L)
                }
                found[answer.first] = videos
            }
        }
        return finishAll(found.values.flatten())
    }

    return try {
        var videos = if (calls.usesHosters) {
            fromHosters(attempt(budget.listMs) { calls.hosters() }.orEmpty())
        } else {
            emptyList()
        }
        if (videos.isEmpty()) {
            videos = finishAll(attempt(budget.videosMs) { calls.videosOfEpisode() }.orEmpty())
        }
        AnimeStreams(
            videos = videos,
            failure = failure.takeIf { videos.isEmpty() },
            timedOut = timedOut && videos.isEmpty(),
        )
    } finally {
        worker.cancel()
    }
}

/** Extensions-lib 14 stores an unknown address as the text "null". */
internal fun hasStreamAddress(video: Video): Boolean =
    video.videoUrl.isNotBlank() && video.videoUrl != "null"

/** Why the stream list is empty, in words the user can act on. */
internal fun animeStreamFailureNote(streams: AnimeStreams): String {
    val failure = streams.failure
    return when {
        // An extension's own time limit arrives as a cancellation.
        streams.timedOut && failure == null || failure is CancellationException ->
            "The source took too long to answer. Try again in a moment."
        failure != null -> sourceFailureMessage(failure, "The anime extension failed")
        else -> "The anime extension returned no playable video for this episode."
    }
}

/**
 * Whether an extension implements hosters itself. Asking one that does not
 * costs a request and always fails, so Aniyomi makes the same check.
 */
internal fun implementsHosters(source: AnimeSource): Boolean {
    var current: Class<*>? = source.javaClass
    while (current != null && current != Any::class.java) {
        // The shared base classes declare the default implementations.
        if (current.name.startsWith("eu.kanade.tachiyomi.animesource.") &&
            current.classLoader === AnimeHttpSource::class.java.classLoader
        ) return false
        if (current.declaredMethods.any { it.name in HOSTER_METHODS }) return true
        current = current.superclass
    }
    return false
}

private val HOSTER_METHODS = setOf("getHosterList", "hosterListRequest", "hosterListParse")
