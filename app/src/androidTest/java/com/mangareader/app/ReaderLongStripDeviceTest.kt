package com.mangareader.app

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.drawable.BitmapDrawable
import android.util.Log
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil.EventListener
import coil.ImageLoader
import coil.decode.DataSource
import coil.intercept.Interceptor
import coil.request.ErrorResult
import coil.request.ImageRequest
import coil.request.SuccessResult
import coil.size.Size
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class ReaderLongStripDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun backwardDragKeepsReenteredPageHeightWhileDecodeIsPending() = checkBackwardScroll(800L)

    @Test fun backwardFlingKeepsReenteredPageHeightWhileDecodeIsPending() = checkBackwardScroll(140L)

    private fun checkBackwardScroll(durationMillis: Long) {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val dir = File(context.cacheDir, "strip-device-${java.util.UUID.randomUUID()}").apply { check(mkdir()) }
        val pages = tallLocalPages(dir)
        // List index 0 is the chapter header. Page index 2 is list index 3.
        val target = pages[2]
        val gate = CompletableDeferred<Unit>()
        val holdDecode = AtomicBoolean(false)
        val enteredGate = AtomicBoolean(false)
        val completedDecodes = AtomicInteger(0)
        val decodeError = AtomicReference<Throwable?>(null)
        val events = ConcurrentLinkedQueue<String>()
        fun isTarget(request: ImageRequest) = request.data.toString().substringAfterLast('/') == target.name
        fun record(stage: String) {
            events.add(stage)
            Log.i("LongStripFixture", stage)
        }
        val loader = ImageLoader.Builder(context)
            .eventListener(object : EventListener {
                override fun onStart(request: ImageRequest) {
                    if (isTarget(request)) record("started ${target.name}")
                }

                override fun resolveSizeEnd(request: ImageRequest, size: Size) {
                    if (isTarget(request)) record("resolved ${target.name} request size $size")
                }

                override fun onSuccess(request: ImageRequest, result: SuccessResult) {
                    if (isTarget(request)) {
                        record("decoded ${target.name}")
                        completedDecodes.incrementAndGet()
                    }
                }

                override fun onError(request: ImageRequest, result: ErrorResult) {
                    if (isTarget(request)) {
                        Log.e("LongStripFixture", "could not decode ${target.name}", result.throwable)
                        decodeError.set(result.throwable)
                    }
                }

                override fun onCancel(request: ImageRequest) {
                    if (isTarget(request)) record("cancelled ${target.name}")
                }
            })
            .components {
                add(Interceptor { chain ->
                    if (!isTarget(chain.request)) return@Interceptor chain.proceed(chain.request)
                    if (holdDecode.get()) {
                        record("gated ${target.name}")
                        enteredGate.set(true)
                        gate.await()
                    }
                    // Decode the actual on-disk fixture but use a software bitmap,
                    // independent of emulator GPU and the default Coil decoders.
                    val pixels = withContext(Dispatchers.IO) {
                        checkNotNull(BitmapFactory.decodeFile(target.absolutePath)) { "Invalid PNG fixture: ${target.name}" }
                    }
                    SuccessResult(BitmapDrawable(context.resources, pixels), chain.request, DataSource.DISK)
                })
            }.build()
        lateinit var state: LazyListState
        lateinit var scope: CoroutineScope
        try {
            assertTrue("The reader must accept the fixture file", isUsableReaderPage(target))
            assertEquals(ReaderStripPageBounds(160, 160 * PAGE_ASPECT_HEIGHT), readReaderStripBounds(target))
            compose.setContent {
                state = rememberLazyListState(initialFirstVisibleItemIndex = TARGET_LIST_INDEX)
                scope = rememberCoroutineScope()
                MaterialTheme {
                    ReaderLongStripPages(
                        listState = state,
                        modifier = Modifier.fillMaxSize(),
                        pages = pages,
                        stillLoading = false,
                        chapters = emptyList(),
                        chapterIndex = 0,
                        chapterName = "Local test chapter",
                        hasPrev = false,
                        hasNext = false,
                        onPrev = {},
                        onNext = {},
                        colorFilter = null,
                        textColor = Color.Black,
                        pageGap = 0.dp,
                        onRetryPage = {},
                        imageLoader = loader,
                        readPageBounds = { file ->
                            if (file == target) record("reading bounds for ${target.name}")
                            readReaderStripBounds(file).also { bounds ->
                                if (file == target) record("read ${target.name} bounds $bounds")
                            }
                        },
                    )
                }
            }
            val width = compose.onRoot().fetchSemanticsNode().size.width
            val expectedHeight = width * PAGE_ASPECT_HEIGHT
            fun awaitFixture(phase: String, ready: () -> Boolean) {
                try {
                    compose.waitUntil(10_000) { decodeError.get() != null || ready() }
                } catch (timeout: ComposeTimeoutException) {
                    val layout = compose.runOnIdle {
                        state.layoutInfo.visibleItemsInfo.map { Triple(it.index, it.offset, it.size) }
                    }
                    throw AssertionError("$phase: fixture events=$events; visible rows=$layout", timeout)
                }
                decodeError.get()?.let { throw AssertionError("$phase: fixture decode failed; events=$events", it) }
            }
            awaitFixture("first slot measured (expected ${expectedHeight}px from width ${width}px)") {
                compose.runOnUiThread {
                    state.layoutInfo.visibleItemsInfo.any { it.index == TARGET_LIST_INDEX && it.size == expectedHeight }
                }
            }
            awaitFixture("initial decode") { completedDecodes.get() >= 1 }
            assertEquals(expectedHeight, compose.runOnIdle { state.anchor().height })

            fun scrollTo(index: Int) {
                compose.runOnIdle { scope.launch { state.scrollToItem(index) } }
                compose.waitForIdle()
                assertEquals(index, compose.runOnIdle { state.firstVisibleItemIndex })
            }
            fun swipeBack() {
                compose.onRoot().performTouchInput {
                    swipe(
                        start = Offset(center.x, height * .30f),
                        end = Offset(center.x, height * .57f),
                        durationMillis = durationMillis,
                    )
                }
                compose.waitForIdle()
            }

            scrollTo(14) // Well past the visible rows and adjacent prefetch.
            assertTrue(compose.runOnIdle { state.layoutInfo.visibleItemsInfo.none { it.index == TARGET_LIST_INDEX } })
            val beforeControl = completedDecodes.get()
            scrollTo(TARGET_LIST_INDEX + 1)
            swipeBack()
            awaitFixture("control decode") { completedDecodes.get() > beforeControl }
            val control = compose.runOnIdle { state.anchor() }
            assertEquals(TARGET_LIST_INDEX, control.index)
            assertEquals(expectedHeight, control.height)

            scrollTo(14)
            holdDecode.set(true)
            scrollTo(TARGET_LIST_INDEX + 1)
            val beforeGated = completedDecodes.get()
            swipeBack() // Identical touch distance and duration, but the bitmap is not ready.
            awaitFixture("decode enters delay gate") { enteredGate.get() }
            val pending = compose.runOnIdle { state.anchor() }
            assertEquals(control.index, pending.index)
            assertEquals(expectedHeight, pending.height)
            // Small tolerance for emulator input sampling/fling frame timing.
            assertTrue("control=$control pending=$pending", abs(control.offset - pending.offset) <= width / 12)
            assertEquals(beforeGated, completedDecodes.get())

            gate.complete(Unit)
            awaitFixture("decode released from gate") { completedDecodes.get() > beforeGated }
            assertEquals(pending, compose.runOnIdle { state.anchor() })
        } finally {
            gate.complete(Unit)
            loader.shutdown()
            dir.deleteRecursively()
        }
    }

    private fun LazyListState.anchor(): Anchor {
        val index = firstVisibleItemIndex
        return Anchor(index, firstVisibleItemScrollOffset, layoutInfo.visibleItemsInfo.first { it.index == index }.size)
    }

    private fun tallLocalPages(dir: File): List<File> {
        val bitmap = Bitmap.createBitmap(160, 160 * PAGE_ASPECT_HEIGHT, Bitmap.Config.ARGB_8888)
        try {
            bitmap.eraseColor(android.graphics.Color.BLUE)
            return List(18) { index ->
                File(dir, "page-$index.png").apply {
                    outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
                }
            }
        } finally {
            bitmap.recycle()
        }
    }

    private data class Anchor(val index: Int, val offset: Int, val height: Int)

    private companion object {
        const val TARGET_LIST_INDEX = 3
        const val PAGE_ASPECT_HEIGHT = 6
    }
}
