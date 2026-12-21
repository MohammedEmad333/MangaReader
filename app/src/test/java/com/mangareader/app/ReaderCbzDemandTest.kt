package com.mangareader.app

import java.io.File
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ReaderCbzDemandTest {
    @Test fun resumePagePublishesBeforeNeighborsAndSeekCancelsObsoleteCopy() = runBlocking {
        withTimeout(5_000L) {
            val demand = ReaderCbzDemand(20)
            val neighborStarted = CompletableDeferred<Unit>()
            val neighborCancelled = CompletableDeferred<Unit>()
            val seekFinished = CompletableDeferred<List<File?>>()
            val attempted = mutableListOf<Int>()
            val job = launch {
                demand.load(40, readPage = { index ->
                    attempted += index
                    if (index == 21) {
                        neighborStarted.complete(Unit)
                        try { awaitCancellation() } finally { neighborCancelled.complete(Unit) }
                    }
                    File("$index")
                }) { pages, _ ->
                    if (pages[34] != null) seekFinished.complete(pages)
                }
            }
            neighborStarted.await()
            assertEquals(listOf(20, 21), attempted)
            demand.current(34)
            neighborCancelled.await()
            val seek = seekFinished.await()
            assertEquals(File("20"), seek[20])
            assertEquals(File("34"), seek[34])
            assertEquals(null, seek[21])
            assertFalse(attempted.any { it in 22..32 })
            job.cancelAndJoin()
        }
    }

    @Test fun corruptPageStaysFailedUntilExplicitRetry() = runBlocking {
        withTimeout(5_000L) {
            val demand = ReaderCbzDemand(0)
            val firstFailure = CompletableDeferred<Set<Int>>()
            val recovered = CompletableDeferred<File>()
            var attempts = 0
            val job = launch {
                demand.load(4, readPage = { index ->
                    if (index == 1 && ++attempts == 1) throw IOException("Invalid saved page")
                    File("$index")
                }) { pages, failed ->
                    if (failed.isNotEmpty()) firstFailure.complete(failed)
                    pages[1]?.let { recovered.complete(it) }
                }
            }
            assertEquals(setOf(1), firstFailure.await())
            demand.visible(listOf(1, 0))
            assertFalse(recovered.isCompleted)
            demand.retry(1)
            assertEquals(File("1"), recovered.await())
            assertEquals(2, attempts)
            job.cancelAndJoin()
            assertTrue(job.isCancelled)
        }
    }
}
