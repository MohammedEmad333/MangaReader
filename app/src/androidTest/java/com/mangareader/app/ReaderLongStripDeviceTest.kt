package com.mangareader.app

import android.graphics.Bitmap
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipe
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil.ImageLoader
import coil.compose.LocalImageLoader
import coil.intercept.Interceptor
import coil.request.SuccessResult
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.abs

@RunWith(AndroidJUnit4::class)
class ReaderLongStripDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun backwardDragKeepsReenteredPageHeightWhileDecodeIsPending() = checkBackwardScroll(800L)

    @Test fun backwardFlingKeepsReenteredPageHeightWhileDecodeIsPending() = checkBackwardScroll(140L)

    @Suppress("DEPRECATION") // Scoped test loader for the production AsyncImage; leave the app singleton alone.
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
        val loader = ImageLoader.Builder(context).components {
            add(Interceptor { chain ->
                if (chain.request.data != target) return@Interceptor chain.proceed(chain.request)
                if (holdDecode.get()) {
                    enteredGate.set(true)
                    gate.await()
                }
                chain.proceed(chain.request).also {
                    if (it is SuccessResult) completedDecodes.incrementAndGet()
                }
            })
        }.build()
        lateinit var state: LazyListState
        lateinit var scope: CoroutineScope
        try {
            compose.setContent {
                state = rememberLazyListState(initialFirstVisibleItemIndex = TARGET_LIST_INDEX)
                scope = rememberCoroutineScope()
                CompositionLocalProvider(LocalImageLoader provides loader) {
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
                        )
                    }
                }
            }
            compose.waitUntil(10_000) { completedDecodes.get() >= 1 }
            val width = compose.onRoot().fetchSemanticsNode().size.width
            val expectedHeight = width * PAGE_ASPECT_HEIGHT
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
            compose.waitUntil(10_000) { completedDecodes.get() > beforeControl }
            val control = compose.runOnIdle { state.anchor() }
            assertEquals(TARGET_LIST_INDEX, control.index)
            assertEquals(expectedHeight, control.height)

            scrollTo(14)
            holdDecode.set(true)
            scrollTo(TARGET_LIST_INDEX + 1)
            val beforeGated = completedDecodes.get()
            swipeBack() // Identical touch distance and duration, but the bitmap is not ready.
            compose.waitUntil(10_000) { enteredGate.get() }
            val pending = compose.runOnIdle { state.anchor() }
            assertEquals(control.index, pending.index)
            assertEquals(expectedHeight, pending.height)
            // Small tolerance for emulator input sampling/fling frame timing.
            assertTrue("control=$control pending=$pending", abs(control.offset - pending.offset) <= width / 12)
            assertEquals(beforeGated, completedDecodes.get())

            gate.complete(Unit)
            compose.waitUntil(10_000) { completedDecodes.get() > beforeGated }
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
