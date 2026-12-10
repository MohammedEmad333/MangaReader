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
}
