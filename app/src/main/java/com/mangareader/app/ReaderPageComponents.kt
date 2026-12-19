package com.mangareader.app

import android.app.Activity
import android.content.pm.ActivityInfo
import android.graphics.BitmapFactory
import android.view.WindowManager
import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.ColorMatrix
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import coil.ImageLoader
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import androidx.compose.ui.platform.LocalContext
import me.saket.telephoto.zoomable.coil.ZoomableAsyncImage
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

@Composable
internal fun ReaderPage(
    file: File?,
    index: Int,
    stillLoading: Boolean,
    colorFilter: ColorFilter?,
    modifier: Modifier,
    contentScale: ContentScale,
    /** Readable against whatever the reader background is set to. */
    textColor: Color,
    /** Pinch, double-tap and pan. Paged modes only — see the call site. */
    zoomable: Boolean = false,
    /** Non-null when this page is responsible for its own taps. */
    onTap: ((Float) -> Unit)? = null,
    widePageMode: ReaderWidePageMode = ReaderWidePageMode.FIT,
    rightToLeft: Boolean = false,
    imageLoader: ImageLoader? = null,
    onRetry: () -> Unit,
) {
    // A placeholder handles no gestures of its own, so where the page owns the
    // tap it has to be attached here too — otherwise tapping a page that hasn't
    // loaded would be the one dead spot on the screen.
    val placeholder =
        if (onTap == null) modifier
        else modifier.pointerInput(Unit) {
            detectTapGestures { offset ->
                onTap(offset.x)
            }
        }

    // In portrait, a landscape scan is easier to read rotated. In landscape,
    // preserve the image orientation and zoom rather than forcing rotation.
    val configuration = LocalConfiguration.current
    val effectiveWidePageMode = effectiveReaderWidePageMode(
        widePageMode,
        configuration.screenWidthDp,
        configuration.screenHeightDp,
    )
    val cacheRoot = LocalContext.current.cacheDir
    // A retry may replace the image at the same path. Force a fresh request even
    // when the filesystem timestamp happens not to change between downloads.
    var redownloadGeneration by remember(file) { mutableIntStateOf(0) }
    val revision = readerImageFileRevision(file, redownloadGeneration)
    val retryPage: () -> Unit = {
        redownloadGeneration++
        onRetry()
    }
    // Image headers and BitmapFactory bounds decoding can block disk I/O.
    // A null inspection means the file is still being checked off the UI thread.
    val inspection by produceState<ReaderPageInspection?>(
        initialValue = null,
        key1 = revision,
        key2 = effectiveWidePageMode,
        key3 = stillLoading,
    ) {
        value = if (revision == null) null else withContext(Dispatchers.IO) {
            readerPageInspection(revision.file, cacheRoot, effectiveWidePageMode, ::imageBounds, revision)
        }
    }
    val inspected = currentReaderPageInspection(inspection, file, effectiveWidePageMode, revision)
    val canRedownload = inspected?.canRedownload == true
    val usableFile = file?.takeIf { inspected?.usable == true }
    val rotateWide = inspected?.rotateWide == true
    val splitWide = inspected?.splitWide == true

    if (usableFile != null && rotateWide) {
        var rotatedRenderFailed by remember(revision) { mutableStateOf(false) }
        var decodeAttempt by remember(revision) { mutableIntStateOf(0) }
        val context = LocalContext.current
        val rotatedModel = remember(revision, decodeAttempt) {
            ImageRequest.Builder(context).data(usableFile)
                .memoryCachePolicy(readerImageMemoryCachePolicy(ReaderImageUsage.FULL_PAGE))
                .memoryCacheKey(requireNotNull(revision).cacheKey("rotated", decodeAttempt))
                .listener(
                    onError = { _, _ -> rotatedRenderFailed = true },
                    onSuccess = { _, _ -> rotatedRenderFailed = false },
                ).build()
        }
        BoxWithConstraints(modifier = placeholder, contentAlignment = Alignment.Center) {
            val density = LocalDensity.current
            val screenWidthPx = with(density) { maxWidth.toPx() }
            val rotatedModifier = Modifier
                .width(maxHeight)
                .height(maxWidth)
                .rotate(90f)

            if (zoomable) {
                ZoomableAsyncImage(
                    model = rotatedModel,
                    contentDescription = null,
                    modifier = rotatedModifier,
                    colorFilter = colorFilter,
                    contentScale = contentScale,
                    onClick = { offset ->
                        // After a clockwise quarter-turn, the original Y axis
                        // becomes screen X in reverse.
                        onTap?.invoke((screenWidthPx - offset.y).coerceIn(0f, screenWidthPx))
                    },
                )
            } else {
                AsyncImage(
                    model = rotatedModel,
                    contentDescription = null,
                    modifier = rotatedModifier,
                    contentScale = contentScale,
                    colorFilter = colorFilter,
                    onError = { rotatedRenderFailed = true },
                    onSuccess = { rotatedRenderFailed = false },
                )
            }
            if (rotatedRenderFailed) {
                Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)) {
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        modifier = Modifier.padding(16.dp),
                    ) {
                        Text(
                            text = "Page ${index + 1} could not be displayed.",
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                        TextButton(onClick = { rotatedRenderFailed = false; decodeAttempt++ }) {
                            Text("Retry display")
                        }
                        if (canRedownload) {
                            TextButton(onClick = retryPage, enabled = !stillLoading) {
                                Text("Re-download page")
                            }
                        }
                    }
                }
            }
        }
        return
    }

    if (usableFile != null && splitWide && zoomable) {
        ReaderSplitWidePage(
            file = usableFile,
            revision = requireNotNull(revision),
            index = index,
            modifier = modifier,
            colorFilter = colorFilter,
            rtl = rightToLeft,
            canRedownload = canRedownload,
            stillLoading = stillLoading,
            onTap = onTap,
            onRetry = retryPage,
        )
        return
    }

    when {
        usableFile != null && zoomable -> {
            var renderFailed by remember(revision) { mutableStateOf(false) }
            var decodeAttempt by remember(revision) { mutableIntStateOf(0) }
            val context = LocalContext.current
            val zoomModel = remember(revision, decodeAttempt) {
                ImageRequest.Builder(context).data(usableFile)
                .memoryCachePolicy(readerImageMemoryCachePolicy(ReaderImageUsage.FULL_PAGE))
                    .memoryCacheKey(requireNotNull(revision).cacheKey("zoom", decodeAttempt))
                    .listener(
                        onError = { _, _ -> renderFailed = true },
                        onSuccess = { _, _ -> renderFailed = false },
                    ).build()
            }
            Box(modifier = modifier, contentAlignment = Alignment.Center) {
                ZoomableAsyncImage(
                    model = zoomModel,
                    contentDescription = null,
                    modifier = Modifier.fillMaxSize(),
                    colorFilter = colorFilter,
                    contentScale = contentScale,
                    onClick = { offset -> onTap?.invoke(offset.x) },
                )
                if (renderFailed) {
                    Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)) {
                        Column(
                            modifier = Modifier.padding(20.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            Text("Page ${index + 1} could not be displayed.")
                            TextButton(onClick = { renderFailed = false; decodeAttempt++ }) {
                                Text("Retry display")
                            }
                            if (canRedownload) {
                                TextButton(onClick = retryPage, enabled = !stillLoading) {
                                Text("Re-download page")
                            }
                            }
                        }
                    }
                }
            }
        }
        usableFile != null -> {
            var renderFailed by remember(revision) { mutableStateOf(false) }
            var decodeAttempt by remember(revision) { mutableIntStateOf(0) }
            val context = LocalContext.current
            val imageModel = remember(revision, decodeAttempt) {
                ImageRequest.Builder(context).data(usableFile)
                .memoryCachePolicy(readerImageMemoryCachePolicy(ReaderImageUsage.FULL_PAGE))
                    .memoryCacheKey(requireNotNull(revision).cacheKey("page", decodeAttempt)).build()
            }
            Box(modifier = modifier, contentAlignment = Alignment.Center) {
                AsyncImage(
                    model = imageModel,
                    contentDescription = null,
                    imageLoader = imageLoader ?: context.imageLoader,
                    modifier = Modifier.fillMaxSize(),
                    contentScale = contentScale,
                    colorFilter = colorFilter,
                    onError = { renderFailed = true },
                    onSuccess = { renderFailed = false },
                )
                if (renderFailed) {
                    Surface(color = MaterialTheme.colorScheme.surface.copy(alpha = 0.94f)) {
                        Column(
                            horizontalAlignment = Alignment.CenterHorizontally,
                            modifier = Modifier.padding(20.dp),
                        ) {
                            Text(
                                text = "Page ${index + 1} could not be displayed. Try reopening this chapter.",
                                color = MaterialTheme.colorScheme.onSurface,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            Text(
                                text = "Retry display reloads the saved image; it does not download it again.",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                style = MaterialTheme.typography.bodySmall,
                            )
                            TextButton(onClick = { renderFailed = false; decodeAttempt++ }) {
                                Text("Retry display")
                            }
                            if (canRedownload) {
                                TextButton(onClick = retryPage, enabled = !stillLoading) {
                                    Text("Re-download page")
                                }
                            }
                        }
                    }
                }
            }
        }
        file != null && inspected == null -> Box(
            modifier = placeholder.heightIn(min = 240.dp),
            contentAlignment = Alignment.Center,
        ) {
            CircularProgressIndicator()
        }
        // Null while the chapter is still downloading means "not here yet";
        // null once it has finished means that page failed.
        stillLoading -> ReaderPageLoadingPlaceholder(
            modifier = placeholder.heightIn(min = 240.dp),
            pageIndex = index,
            textColor = textColor,
        )
        else -> Box(
            modifier = placeholder.heightIn(min = 240.dp),
            contentAlignment = Alignment.Center
        ) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Text(
                    "Page ${index + 1} couldn't be loaded. Check your connection and try again.",
                    color = textColor,
                    style = MaterialTheme.typography.bodyMedium
                )
                Button(onClick = retryPage) {
                    Text("Retry page ${index + 1}")
                }
            }
        }
    }
}


/**
 * Keep the spinner, but explain when a source is taking unusually long.
 * This does not restart downloads or hide a page that is still in progress.
 * The keyed effect resets elapsed time as soon as a new page takes this slot.
 */
@Composable
private fun ReaderPageLoadingPlaceholder(
    modifier: Modifier,
    pageIndex: Int,
    textColor: Color,
) {
    var elapsedMs by remember(pageIndex) { mutableLongStateOf(0L) }
    LaunchedEffect(pageIndex) {
        elapsedMs = 0L
        delay(READER_PAGE_SLOW_LOAD_DELAY_MS)
        elapsedMs = READER_PAGE_SLOW_LOAD_DELAY_MS
        delay(READER_PAGE_LONG_LOAD_DELAY_MS - READER_PAGE_SLOW_LOAD_DELAY_MS)
        elapsedMs = READER_PAGE_LONG_LOAD_DELAY_MS
    }
    val message = when (readerPageWaitLevel(elapsedMs)) {
        ReaderPageWaitLevel.LOADING -> "Loading page ${pageIndex + 1}…"
        ReaderPageWaitLevel.SLOW -> "Page ${pageIndex + 1} is taking longer than usual."
        ReaderPageWaitLevel.VERY_SLOW ->
            "Still waiting for page ${pageIndex + 1}. The source or your connection may be slow."
    }
    Column(
        modifier = modifier,
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        CircularProgressIndicator()
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = message,
            color = textColor,
            style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 16.dp),
        )
    }
}

internal fun shouldRotateWidePage(
    width: Int,
    height: Int,
    mode: ReaderWidePageMode,
): Boolean =
    mode == ReaderWidePageMode.ROTATE_RIGHT &&
        width > 0 &&
        height > 0 &&
        width > height

private fun imageBounds(file: File): Pair<Int, Int> {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    return runCatching {
        BitmapFactory.decodeFile(file.absolutePath, options)
        options.outWidth to options.outHeight
    }.getOrDefault(0 to 0)
}

/**
 * The row between two chapters, at each end of a strip.
 *
 * Modelled on TachiyomiSY's `ChapterTransition`: two labelled lines, or a single
 * fallback when there is nothing on the other side. It is an *item in the list*
 * rather than an overscroll affordance, which is the whole point — it can be
 * read, it can be tapped, and it cannot misfire.
 *
 * SY goes further and loads the neighbouring chapters' pages into the same list,
 * so scrolling simply continues into them and this row is what you pass through.
 * That needs a reader that holds three chapters at once; this one holds one, so
 * here the row is the destination rather than a divider.
 */
@Composable
internal fun ChapterTransitionRow(
    topLabel: String?,
    topName: String?,
    bottomLabel: String?,
    bottomName: String?,
    fallback: String,
    textColor: Color,
    onClick: (() -> Unit)?
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .then(if (onClick == null) Modifier else Modifier.clickable { onClick() })
            .padding(horizontal = 32.dp, vertical = 48.dp),
        verticalArrangement = Arrangement.spacedBy(20.dp)
    ) {
        // Both sides absent means there is no neighbour in that direction, which
        // is worth saying rather than leaving a blank gap at the end of a
        // chapter that looks like something failed to load.
        if (topName == null && bottomName == null) {
            Text(fallback, color = textColor, style = MaterialTheme.typography.bodyMedium)
            return@Column
        }
        listOfNotNull(
            topLabel?.let { it to topName },
            bottomLabel?.let { it to bottomName }
        ).forEach { (label, name) ->
            if (name == null) return@forEach
            Column {
                Text(
                    label,
                    color = textColor.copy(alpha = 0.6f),
                    style = MaterialTheme.typography.labelMedium
                )
                Text(name, color = textColor, style = MaterialTheme.typography.bodyLarge)
            }
        }
        if (onClick != null) {
            Text(
                "Keep scrolling, or tap",
                color = textColor.copy(alpha = 0.6f),
                style = MaterialTheme.typography.labelSmall
            )
        }
    }
}
