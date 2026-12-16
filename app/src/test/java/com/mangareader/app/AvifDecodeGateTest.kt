package com.mangareader.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

/** [AvifDecodeGate]: the process-wide bound on concurrent AVIF decodes. */
class AvifDecodeGateTest {

    @Test fun atMostTwoDecodesRunAtOnceHoweverManyAreRequested() = runBlocking {
        val running = AtomicInteger()
        val peak = AtomicInteger()
        // A fast flip through a gallery: twelve pages ask at once.
        (0 until 12).map {
            async(Dispatchers.Default) {
                AvifDecodeGate.run {
                    peak.accumulateAndGet(running.incrementAndGet(), ::maxOf)
                    Thread.sleep(15)
                    running.decrementAndGet()
                }
            }
        }.awaitAll()
        assertEquals(AvifDecodeGate.MAX_CONCURRENT_DECODES, peak.get())
        assertEquals(2, AvifDecodeGate.MAX_CONCURRENT_DECODES)
        assertEquals(2, AvifDecodeGate.availablePermits)
    }

    @Test fun aFailedDecodeReturnsItsPermit() = runBlocking {
        repeat(5) {
            runCatching { AvifDecodeGate.run { throw IOException("corrupt AVIF") } }
        }
        runCatching { AvifDecodeGate.run { throw OutOfMemoryError("simulated native allocation failure") } }
        assertEquals(2, AvifDecodeGate.availablePermits)
        withTimeout(2_000) { AvifDecodeGate.run { "still decodes" } }
        Unit
    }

    @Test fun cancelledWaitersAndCancelledDecodesReturnTheirPermits() = runBlocking {
        val release = CountDownLatch(1)
        val bothRunning = CountDownLatch(2)
        val holders = (0 until 2).map {
            launch(Dispatchers.Default) {
                AvifDecodeGate.run {
                    bothRunning.countDown()
                    release.await(5, TimeUnit.SECONDS)
                }
            }
        }
        assertTrue(bothRunning.await(5, TimeUnit.SECONDS))
        assertEquals(0, AvifDecodeGate.availablePermits)

        // Pages flipped past while waiting for a permit.
        val waiters = (0 until 6).map {
            launch(Dispatchers.Default) { AvifDecodeGate.run { error("a cancelled waiter must not decode") } }
        }
        delay(50)
        waiters.forEach { it.cancel() }
        waiters.forEach { it.join() }

        // The running decodes' requests are cancelled too; the native call
        // finishes, then the permits come back.
        holders.forEach { it.cancel() }
        release.countDown()
        holders.forEach { it.join() }
        assertEquals(2, AvifDecodeGate.availablePermits)
    }

    @Test fun decodingNeverRunsOnTheCallersThread() = runBlocking {
        val caller = Thread.currentThread()
        val decoder = AvifDecodeGate.run { Thread.currentThread() }
        assertNotEquals(caller, decoder)
    }

    @Test fun aSlowDecodeDoesNotBlockTheThreadThatWaitsForAPermit() = runBlocking {
        val release = CompletableDeferred<Unit>()
        val started = CountDownLatch(2)
        val blockers = (0 until 2).map {
            launch(Dispatchers.Default) {
                AvifDecodeGate.run {
                    started.countDown()
                    runBlocking { release.await() }
                }
            }
        }
        assertTrue(started.await(5, TimeUnit.SECONDS))
        // A third request suspends; the runBlocking thread stays free to do other work.
        val third = async { AvifDecodeGate.run { "third" } }
        var otherWork = 0
        repeat(10) { delay(1); otherWork++ }
        assertEquals(10, otherWork)
        release.complete(Unit)
        blockers.forEach { it.join() }
        assertEquals("third", third.await())
    }
}
