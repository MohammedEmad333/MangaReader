package com.mangareader.app

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertSame
import org.junit.Test
import java.util.concurrent.atomic.AtomicInteger

class DownloadRefreshCoordinatorTest {
    @Test fun sharesAnActiveScanAndReplacesAnObsoleteRequest() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val worker = DownloadRefreshCoordinator<Int, String>(scope)
            val started = CompletableDeferred<Unit>()
            val stop = CompletableDeferred<Unit>()
            val active = AtomicInteger(0)
            val peak = AtomicInteger(0)
            val first = worker.request(1, "pending") { emit ->
                val count = active.incrementAndGet()
                peak.updateAndGet { maxOf(it, count) }
                try {
                    started.complete(Unit)
                    stop.await()
                    emit("old")
                } finally {
                    active.decrementAndGet()
                }
            }
            withTimeout(5000) { started.await() }
            assertSame(first, worker.request(1, "ignored") { error("duplicate scan") })
            val second = worker.request(2, "pending") { emit ->
                val count = active.incrementAndGet()
                peak.updateAndGet { maxOf(it, count) }
                try {
                    emit("new")
                } finally {
                    active.decrementAndGet()
                }
            }
            assertNotSame(first, second)
            assertEquals("new", withTimeout(5000) { second.first { it == "new" } })
            assertEquals(1, peak.get())
            assertEquals("pending", first.value)
        } finally {
            scope.cancel()
        }
    }

    @Test fun sameKeyReusesCompletedResultUntilFreshnessExpires() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var clock = 1_000L
            var runs = 0
            val worker = DownloadRefreshCoordinator<Int, String>(
                scope, reuseCompletedForMillis = 300_000L,
                nowMillis = { clock }, canReuse = { it == "done" },
            )
            fun request(key: Int) = worker.request(key, "pending") { emit ->
                runs++
                emit("done")
            }
            val initial = request(1)
            assertEquals("done", initial.value)
            clock += 180_000
            assertSame(initial, request(1))
            assertEquals(1, runs)
            clock += 120_000
            val refreshed = request(1)
            assertNotSame(initial, refreshed)
            assertEquals(2, runs)
            assertNotSame(refreshed, request(2))
            assertEquals(3, runs)
        } finally {
            scope.cancel()
        }
    }

    @Test fun failedResultCanBeRetriedWithoutWaitingForExpiry() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            val worker = DownloadRefreshCoordinator<Int, String>(
                scope, reuseCompletedForMillis = 300_000L, canReuse = { it == "done" },
            )
            val failed = worker.request(1, "pending") { it("error") }
            val retried = worker.request(1, "pending") { it("done") }
            assertNotSame(failed, retried)
            assertEquals("done", retried.value)
        } finally {
            scope.cancel()
        }
    }

    @Test fun returningAfterSeveralMinutesKeepsTheActiveScan() = runBlocking {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
        try {
            var clock = 1_000L
            val worker = DownloadRefreshCoordinator<Int, String>(
                scope, reuseCompletedForMillis = 300_000L,
                nowMillis = { clock }, canReuse = { it == "done" },
            )
            val finish = CompletableDeferred<Unit>()
            val active = worker.request(1, "pending") { emit ->
                emit("checking")
                finish.await()
                emit("done")
            }
            clock += 600_000
            assertSame(active, worker.request(1, "pending") { error("unexpected restart") })
            assertEquals("checking", active.value)
            finish.complete(Unit)
            assertEquals("done", withTimeout(5000) { active.first { it == "done" } })
        } finally {
            scope.cancel()
        }
    }
}
