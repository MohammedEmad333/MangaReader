package com.mangareader.app

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.platform.LocalDensity
import coil.ImageLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.io.File

@Composable
internal fun ReaderLongStripPages(
    listState: LazyListState,
    modifier: Modifier,
    pages: List<File?>,
    stillLoading: Boolean,
    chapters: List<Chapter>,
    chapterIndex: Int,
    chapterName: String,
    hasPrev: Boolean,
    hasNext: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    colorFilter: ColorFilter?,
    textColor: Color,
    pageGap: Dp,
    onRetryPage: (Int) -> Unit,
    imageLoader: ImageLoader? = null,
) {
    val currentPages by rememberUpdatedState(pages)
    var retryGenerations by remember(chapterIndex) { mutableStateOf(emptyMap<Int, Int>()) }
    var slots by remember(chapterIndex) { mutableStateOf(emptyList<ReaderStripPageSlot?>()) }
    BoxWithConstraints(modifier) {
        val density = LocalDensity.current
        val widthPx = constraints.maxWidth
        val minHeightPx = with(density) { 240.dp.roundToPx() }
        val fallbackHeightPx = constraints.maxHeight.coerceAtLeast(minHeightPx)
        fun heightPx(slot: ReaderStripPageSlot?): Int {
            val height = slot?.bounds?.heightAtWidth(widthPx)?.coerceAtLeast(minHeightPx)
                ?: fallbackHeightPx
            // A malformed header can declare far more pixels than a Compose
            // constraint can pack. Fit the complete image into the capped row.
            return Constraints.fitPrioritizingWidth(widthPx, widthPx, height, height).maxHeight
        }

        LaunchedEffect(chapterIndex, listState, widthPx, minHeightPx, fallbackHeightPx) {
            var inspected = slots
            // Observe streaming updates without cancelling an in-flight scan on
            // every arriving page. Keep dimensions outside the lazy items.
            snapshotFlow { currentPages to retryGenerations }.collect { (files, retries) ->
                inspected = withContext(Dispatchers.IO) {
                    readerStripPageSlots(files, retries, inspected)
                }
                // Don't cancel a drag/fling to publish new geometry. A settled
                // resize of the anchor row keeps the same relative page offset.
                snapshotFlow { listState.isScrollInProgress }.first { !it }
                val firstVisibleItem = listState.firstVisibleItemIndex
                val firstPage = firstVisibleItem - 1 // one preceding chapter-transition row
                val firstRow = listState.layoutInfo.visibleItemsInfo.firstOrNull { it.index == firstVisibleItem }
                val oldHeight = firstRow?.size
                val nextSlot = inspected.getOrNull(firstPage)?.takeIf {
                    it.revision.file == currentPages.getOrNull(firstPage)
                }
                val newHeight = heightPx(nextSlot)
                if (firstPage in currentPages.indices && oldHeight != null && oldHeight != newHeight) {
                    val offset = readerStripResizedOffset(listState.firstVisibleItemScrollOffset, oldHeight, newHeight)
                    if (offset != listState.firstVisibleItemScrollOffset) {
                        listState.requestScrollToItem(firstVisibleItem, offset)
                    }
                }
                slots = inspected
            }
        }

        LazyColumn(
            state = listState,
            modifier = Modifier.fillMaxSize(),
            verticalArrangement = Arrangement.spacedBy(pageGap),
        ) {
            item(
                key = "reader:previous",
                contentType = "transition",
            ) {
                ChapterTransitionRow(
                    topLabel = if (hasPrev) "Previous" else null,
                    topName = if (hasPrev) chapters.getOrNull(chapterIndex - 1)?.name else null,
                    bottomLabel = "Current",
                    bottomName = chapterName,
                    fallback = "There's no previous chapter",
                    textColor = textColor,
                    onClick = if (hasPrev) onPrev else null,
                )
            }

            itemsIndexed(
                pages,
                key = { index, _ -> "reader:page:$index" },
                contentType = { _, _ -> "page" },
            ) { index, file ->
                val generation = retryGenerations[index] ?: 0
                val slot = slots.getOrNull(index)?.takeIf { it.revision.file == file }
                val waitingForBounds = file != null && slot == null
                val slotHeight = heightPx(slot)
                ReaderPage(
                    file = file.takeUnless { waitingForBounds },
                    index = index,
                    stillLoading = stillLoading || waitingForBounds,
                    colorFilter = colorFilter,
                    modifier = Modifier.fillMaxWidth().height(with(density) { slotHeight.toDp() }),
                    contentScale = ContentScale.Fit,
                    textColor = textColor,
                    imageLoader = imageLoader,
                    onRetry = {
                        retryGenerations = retryGenerations + (index to (generation + 1))
                        onRetryPage(index)
                    },
                )
            }

            item(
                key = "reader:next",
                contentType = "transition",
            ) {
                ChapterTransitionRow(
                    topLabel = "Finished",
                    topName = chapterName,
                    bottomLabel = if (hasNext) "Next" else null,
                    bottomName = if (hasNext) chapters.getOrNull(chapterIndex + 1)?.name else null,
                    fallback = "There's no next chapter",
                    textColor = textColor,
                    onClick = if (hasNext) onNext else null,
                )
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun ReaderPagedPages(
    pagerState: PagerState,
    modifier: Modifier,
    mode: ReaderMode,
    pages: List<File?>,
    stillLoading: Boolean,
    headRows: Int,
    chapters: List<Chapter>,
    chapterIndex: Int,
    chapterName: String,
    hasPrev: Boolean,
    hasNext: Boolean,
    onPrev: () -> Unit,
    onNext: () -> Unit,
    colorFilter: ColorFilter?,
    textColor: Color,
    onTap: (Float) -> Unit,
    widePageMode: ReaderWidePageMode,
    twoPageTablet: Boolean,
    onRetryPage: (Int) -> Unit,
) {
    val slots = if (twoPageTablet) readerSpreadCount(pages.size) else pages.size
    HorizontalPager(
        state = pagerState,
        reverseLayout = mode == ReaderMode.PAGED_RTL,
        modifier = modifier,
    ) { index ->
        when (index) {
            0 -> ChapterTransitionRow(
                topLabel = if (hasPrev) "Previous" else null,
                topName = if (hasPrev) chapters.getOrNull(chapterIndex - 1)?.name else null,
                bottomLabel = "Current",
                bottomName = chapterName,
                fallback = "There's no previous chapter",
                textColor = textColor,
                onClick = if (hasPrev) onPrev else null,
            )

            slots + headRows -> ChapterTransitionRow(
                topLabel = "Finished",
                topName = chapterName,
                bottomLabel = if (hasNext) "Next" else null,
                bottomName = if (hasNext) chapters.getOrNull(chapterIndex + 1)?.name else null,
                fallback = "There's no next chapter",
                textColor = textColor,
                onClick = if (hasNext) onNext else null,
            )

            else -> {
                if (!twoPageTablet) {
                    ReaderPage(
                        file = pages.getOrNull(index - headRows),
                        index = index - headRows,
                        stillLoading = stillLoading,
                        colorFilter = colorFilter,
                        modifier = Modifier.fillMaxSize(),
                        contentScale = ContentScale.Fit,
                        textColor = textColor,
                        zoomable = true,
                        onTap = onTap,
                        widePageMode = widePageMode,
                        rightToLeft = mode == ReaderMode.PAGED_RTL,
                        onRetry = { onRetryPage(index - headRows) },
                    )
                } else {
                    BoxWithConstraints(Modifier.fillMaxSize()) {
                        val halfWidthPx = with(LocalDensity.current) { maxWidth.toPx() / 2f }
                        val first = readerSpreadFirstPage(index - headRows, pages.size)
                        val second = first + 1
                        val left = if (mode == ReaderMode.PAGED_RTL) second else first
                        val right = if (mode == ReaderMode.PAGED_RTL) first else second
                        Row(Modifier.fillMaxSize()) {
                            for ((position, pageIndex) in listOf(left, right).withIndex()) {
                                if (pageIndex in pages.indices) {
                                    ReaderPage(
                                        file = pages[pageIndex],
                                        index = pageIndex,
                                        stillLoading = stillLoading,
                                        colorFilter = colorFilter,
                                        modifier = Modifier.weight(1f).fillMaxHeight(),
                                        contentScale = ContentScale.Fit,
                                        textColor = textColor,
                                        zoomable = true,
                                        onTap = { x -> onTap(x + position * halfWidthPx) },
                                        widePageMode = widePageMode,
                                        rightToLeft = mode == ReaderMode.PAGED_RTL,
                                        onRetry = { onRetryPage(pageIndex) },
                                    )
                                } else {
                                    Spacer(Modifier.weight(1f).fillMaxHeight())
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
