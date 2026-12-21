package com.mangareader.app

import android.content.Context
import android.content.ContextWrapper
import android.graphics.Bitmap
import android.graphics.Color
import android.os.ParcelFileDescriptor
import android.provider.Settings
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.test.ComposeTimeoutException
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import coil.imageLoader
import java.io.File
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlinx.coroutines.runBlocking
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SavedDownloadsReaderDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun cachedRowOpensRealReaderWhileBothScanLocksAreHeld() = opensWhileScanBlocked(asCbz = false)

    @Test fun cachedCbzOpensRealReaderWhileBothScanLocksAreHeld() = opensWhileScanBlocked(asCbz = true)

    private fun opensWhileScanBlocked(asCbz: Boolean) = withFixture { fixture ->
        if (asCbz) fixture.writeCbzChapter()
        if (InstrumentationRegistry.getArguments().getString("requireDownloadsAirplaneMode") == "true") {
            val app = instrumentation.targetContext
            assertEquals(1, Settings.Global.getInt(app.contentResolver, Settings.Global.AIRPLANE_MODE_ON))
            assertEquals(0, Settings.Global.getInt(app.contentResolver, "wifi_on", 0))
        }
        val scanning = CountDownLatch(1)
        val release = CountDownLatch(1)
        val state = YomuStateBundle(StartupUiSnapshot(
            configs = emptyList(), history = emptyList(), searchPinnedOnly = false,
            searchHasResultsOnly = false, searchMediaFilter = "", recentSearches = emptyList(),
            libraryCategory = null, releaseNotes = emptyList(),
        ))
        // Block on the same monitors as a refresh in its path-index rebuild phase.
        val scan = thread(isDaemon = true, name = "blocked-downloads-refresh") {
            DownloadIndex.withOrdinaryDownloadRefresh(fixture.context) {
                synchronized(DownloadPaths) {
                    scanning.countDown()
                    release.await(40, TimeUnit.SECONDS)
                }
            }
        }
        try {
            assertTrue("refresh did not take locks", scanning.await(5, TimeUnit.SECONDS))
            compose.setContent {
                MaterialTheme(colorScheme = yomuColorScheme(), typography = YomuTypography, shapes = YomuShapes) {
                    val scope = rememberCoroutineScope()
                    val actions = remember(scope) { AppActionController(fixture.context, scope, state) }
                    val ui = rememberRootUiBindings(fixture.context, null, emptyList())
                    val root = RootRouteContext(fixture.context, scope, state, actions, ui)
                    if (RootTransientRoute(root) == TransientRouteResult.NONE) {
                        if (state.series.active != null) RootSeriesRoute(root) else DownloadsSeriesRow(
                            entry = fixture.entry, dim = false, badgeLocal = false, unread = null,
                            enabled = downloadRowCanOpen(fixture.entry.sourceId, previousSnapshot = true),
                            allowPagePreview = false, deleteEnabled = false,
                            onOpen = { actions.openFromDownloads(fixture.entry) },
                            onDelete = { fail("Cached deletion must not be possible") },
                        )
                    }
                }
            }
            compose.onNodeWithText(fixture.entry.title).performClick()
            compose.onNodeWithText("Chapter 1").assertIsDisplayed()
            capture(if (asCbz) "cbz-chapters" else "saved-chapters")
            compose.onNodeWithText("Chapter 2").performClick()
            compose.waitUntil(5_000) { compose.runOnIdle { state.app.error == SAVED_CHAPTER_MISSING } }
            compose.onNodeWithText(SAVED_CHAPTER_MISSING).assertIsDisplayed()
            compose.runOnIdle { assertNull(state.reader.chapterIndex) }
            compose.onNodeWithText("Chapter 3").performClick()
            compose.waitUntil(5_000) { compose.runOnIdle { state.app.error == SAVED_CHAPTER_DAMAGED } }
            compose.onNodeWithText(SAVED_CHAPTER_DAMAGED).assertIsDisplayed()
            compose.runOnIdle { assertNull(state.reader.chapterIndex) }
            capture(if (asCbz) "cbz-chapter-error" else "saved-chapter-error")
            compose.onNodeWithText("Chapter 1").performClick()
            compose.waitUntil(10_000) { compose.runOnIdle { state.reader.pages.size == 1 && !state.reader.loading } }
            // The first page must actually be painted, not merely published to the session.
            compose.waitUntil(10_000) { readerPagePainted() }
            capture(if (asCbz) "cbz-chapter-reader" else "saved-chapter-reader")
            assertTrue("reader waited for the scan to exit", scan.isAlive)
            assertEquals(1L, release.count)
            compose.runOnIdle {
                val page = state.reader.pages.single()
                if (asCbz) assertEquals("cbz", page?.parentFile?.name)
                else assertEquals(fixture.goodPage.canonicalFile, page)
                assertNull(state.app.error)
            }
        } finally {
            release.countDown()
            scan.join(5_000)
        }
    }

    @Test fun savedCbzResumesAndOnlyMaterializesPagesNearTheViewport() = withFixture { fixture ->
        val resumeAt = 20
        fixture.writeCbzChapter(pageCount = 40, distinctPage = resumeAt)
        val key = chapterKeyOf(fixture.entry.sourceId, Chapter(fixture.goodId, "Chapter 1"))
        savePage(fixture.context, key, resumeAt)
        val state = YomuStateBundle(StartupUiSnapshot(
            configs = emptyList(), history = emptyList(), searchPinnedOnly = false,
            searchHasResultsOnly = false, searchMediaFilter = "", recentSearches = emptyList(),
            libraryCategory = null, releaseNotes = emptyList(),
        ))
        compose.setContent {
            MaterialTheme(colorScheme = yomuColorScheme(), typography = YomuTypography, shapes = YomuShapes) {
                val scope = rememberCoroutineScope()
                val actions = remember(scope) { AppActionController(fixture.context, scope, state) }
                val ui = rememberRootUiBindings(fixture.context, null, emptyList())
                val root = RootRouteContext(fixture.context, scope, state, actions, ui)
                LaunchedEffect(actions) { actions.openFromDownloads(fixture.entry) }
                // The session and ReaderRoute must share the fixture's saved-progress prefs.
                CompositionLocalProvider(LocalContext provides fixture.context) {
                    if (RootTransientRoute(root) == TransientRouteResult.NONE && state.series.active != null) {
                        RootSeriesRoute(root)
                    }
                }
            }
        }
        compose.onNodeWithText("Chapter 1").performClick()
        compose.waitUntil(15_000) { compose.runOnIdle { state.reader.pages.getOrNull(resumeAt) != null } }
        try {
            compose.waitUntil(15_000) { readerPagePainted(CBZ_RESUME_COLOR) }
        } catch (timeout: ComposeTimeoutException) {
            capture("cbz-resume-timeout")
            val details = compose.runOnIdle {
                "error=${state.app.error} loading=${state.reader.loading} " +
                    "chapterIndex=${state.reader.chapterIndex} " +
                    "demand=${state.reader.hasDemandLoadedPages} " +
                    "failed=${state.reader.demandFailedPages} " +
                    "pageFile=${state.reader.pages.getOrNull(resumeAt)}"
            }
            throw AssertionError("Timed out waiting for CBZ resume page paint ($details)", timeout)
        }
        compose.runOnIdle {
            assertTrue(state.reader.hasDemandLoadedPages)
            assertEquals(40, state.reader.pages.size)
            assertNull(state.reader.pages.first())
            assertNull(state.reader.pages.last())
            state.reader.requestCurrentPage(34)
        }
        compose.waitUntil(10_000) { compose.runOnIdle { state.reader.pages.getOrNull(34) != null } }
        compose.runOnIdle {
            assertNull(state.reader.pages[10])
            assertNull(state.reader.pages[28])
            assertNull(state.reader.pages[39])
            val cache = requireNotNull(state.reader.pages[resumeAt]?.parentFile)
            assertTrue("Page zero must not be extracted to disk", requireNotNull(cache.list()).none { it.startsWith("0-") })
            assertTrue(state.reader.pages.count { it != null } < 15)
            assertNull(state.app.error)
        }
        capture("cbz-resume-demand")
    }

    @Test fun rejectsChangedStorageAmbiguousOwnerAndDistinctCopies() = withFixture { fixture ->
        fun verifyFailure() {
            val source = SavedDownloadsSource(fixture.context, fixture.entry)
            try {
                runBlocking { source.loadPages(source.chapters.first()) }
                fail("Unexpectedly opened an ambiguous chapter")
            } catch (_: SavedChapterOpenException) {
                // No reader file list or online fallback.
            }
        }
        fixture.writeIndex(extraOwner = true)
        verifyFailure()
        fixture.writeIndex(extraOwner = false)
        val extra = File(fixture.context.filesDir, "${StorageLocation.CHAPTERS}/${offlineKey(fixture.goodId)}")
        assertTrue(extra.mkdirs())
        verifyFailure()
        assertTrue(extra.delete())
        val storage = DownloadStorageKey.current(fixture.context)
        try {
            readSavedChapter(fixture.context, fixture.entry.sourceId, fixture.entry.seriesId,
                fixture.goodId, storage.copy(path = "not-the-configured-root"))
            fail("Unexpectedly opened from a changed storage configuration")
        } catch (_: SavedChapterOpenException) {
            assertTrue(fixture.goodPage.isFile)
        }
        assertFalse(downloadRowCanOpen("aniyomi:offline-test", previousSnapshot = true))
    }

    @Test fun multiDeleteVerifiesEverySelectedChapterAndKeepsReadState() = withFixture { fixture ->
        fixture.writeCbzChapter()
        val archive = File(fixture.goodPage.parentFile, DOWNLOAD_CBZ)
        val fullTitle = "A long saved manga title that should wrap on a narrow phone instead of disappearing behind an ellipsis"
        val entry = fixture.entry.copy(title = fullTitle, chapters = fixture.entry.chapters.map { chapter ->
            if (chapter.chapterId == fixture.goodId) chapter.copy(pageCount = 1, sizeBytes = archive.length())
            else chapter
        })
        val key = chapterKeyOf(entry.sourceId, Chapter(fixture.goodId, "Chapter 1"))
        savePage(fixture.context, key, 4)
        ReadState.setRead(fixture.context, key, true)
        val state = YomuStateBundle(StartupUiSnapshot(
            configs = emptyList(), history = emptyList(), searchPinnedOnly = false,
            searchHasResultsOnly = false, searchMediaFilter = "", recentSearches = emptyList(),
            libraryCategory = null, releaseNotes = emptyList(),
        ))
        compose.setContent {
            MaterialTheme(colorScheme = yomuColorScheme(), typography = YomuTypography, shapes = YomuShapes) {
                val scope = rememberCoroutineScope()
                val actions = remember(scope) { AppActionController(fixture.context, scope, state) }
                val ui = rememberRootUiBindings(fixture.context, null, emptyList())
                LaunchedEffect(actions) { actions.openFromDownloads(entry) }
                RootSeriesRoute(RootRouteContext(fixture.context, scope, state, actions, ui))
            }
        }
        compose.onNodeWithText(fullTitle).assertIsDisplayed()
        compose.onNodeWithText("1 page · ${formatBytes(archive.length())}").assertIsDisplayed()
        compose.onNodeWithText("Read").assertIsDisplayed()
        compose.onNodeWithText("Chapter 1").performTouchInput { longClick() }
        compose.onNodeWithText("Chapter 2").performClick()
        compose.onNodeWithText("2 selected").assertIsDisplayed()
        compose.onNodeWithContentDescription("Delete selected downloads").performClick()
        compose.onNodeWithText("Delete 2 downloads?").assertIsDisplayed()
        compose.onNodeWithText("Delete").performClick()
        compose.waitUntil(5_000) {
            compose.onAllNodesWithText("Could not verify every selected download. No chapters were deleted.")
                .fetchSemanticsNodes().isNotEmpty()
        }
        assertTrue(archive.isFile)
        assertTrue(fixture.damagedFolder.isDirectory)

        compose.onNodeWithText("Chapter 2").performClick()
        compose.onNodeWithText("Chapter 3").performClick()
        compose.onNodeWithText("2 selected").assertIsDisplayed()
        capture("saved-delete-selection")
        val selectionPixels = checkNotNull(confirmationCenterSamples())
        compose.onNodeWithContentDescription("Delete selected downloads").performClick()
        compose.onNodeWithText("Delete 2 downloads?").assertIsDisplayed()
        // Compose semantics can update before the dialog's separate window is
        // painted. Wait for the brighter modal surface, not just the scrim.
        compose.waitUntil(5_000) {
            confirmationCenterSamples()?.zip(selectionPixels)?.count { (dialog, previous) ->
                dialog > previous + 25
            }?.let { it >= 6 } == true
        }
        capture("saved-delete-confirmation")
        compose.onNodeWithText("Cancel").performClick()
        assertTrue(archive.isFile)
        assertTrue(fixture.damagedFolder.isDirectory)
        compose.onNodeWithContentDescription("Delete selected downloads").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.waitUntil(5_000) { compose.runOnIdle { state.series.chapters.map { it.name } == listOf("Chapter 2") } }
        assertFalse(archive.exists())
        assertFalse(fixture.damagedFolder.exists())
        assertTrue(ReadState.isRead(fixture.context, key))
        assertEquals(4, savedPage(fixture.context, key))
        val (valid, records) = readDownloadIndexReadOnly(fixture.context)
        assertTrue(valid)
        assertEquals(1, records.size)
        assertEquals("Chapter 2", state.series.chapters.single().name)
    }

    private fun confirmationCenterSamples(): List<Int>? {
        val bitmap = instrumentation.uiAutomation.takeScreenshot() ?: return null
        return try {
            (30..70 step 10).flatMap { x ->
                (50..58 step 2).map { y ->
                    val pixel = bitmap.getPixel(x * bitmap.width / 100, y * bitmap.height / 100)
                    Color.red(pixel) + Color.green(pixel) + Color.blue(pixel)
                }
            }
        } finally {
            bitmap.recycle()
        }
    }

    private fun readerPagePainted(color: Int = PAGE_COLOR): Boolean {
        val pixels = instrumentation.uiAutomation.takeScreenshot() ?: return false
        return try {
            val sampleXs = (2..8).map { it * pixels.width / 10 }
            val sampleYs = (3..7).map { it * pixels.height / 10 }
            sampleXs.sumOf { x -> sampleYs.count { y -> pixels.getPixel(x, y) == color } } >= 8
        } finally {
            pixels.recycle()
        }
    }

    private fun capture(name: String) {
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
            "screencap -p /data/local/tmp/yomu-downloads-$name.png",
        )).use { it.readBytes() }
    }

    private fun withFixture(block: (Fixture) -> Unit) {
        val app = instrumentation.targetContext
        val root = kotlin.io.path.createTempDirectory(app.cacheDir.toPath(), "saved-downloads-reader-").toFile()
        try {
            block(Fixture(app, root))
        } finally {
            root.deleteRecursively()
        }
    }

    private class Fixture(app: Context, root: File) {
        init {
            // Initialize Coil's process-wide singleton from the real App (ImageLoaderFactory)
            // before any test overrides LocalContext with this ContextWrapper.
            app.imageLoader
        }

        val context: Context = object : ContextWrapper(app) {
            override fun getApplicationContext(): Context = this
            override fun getFilesDir(): File = root
            override fun getSharedPreferences(name: String, mode: Int) =
                super.getSharedPreferences("saved-downloads-reader-fixture-$name", mode)
        }
        private val suffix = root.name
        val goodId = "$suffix-good"
        private val missingId = "$suffix-gone"
        private val damagedId = "$suffix-damaged"
        val entry = DownloadedSeries("non-installed-$suffix", "$suffix-series", "Saved manga", "", listOf(
            DownloadedChapter(goodId, "Chapter 1"), DownloadedChapter(missingId, "Chapter 2"),
            DownloadedChapter(damagedId, "Chapter 3"),
        ), 100L)
        private val goodPath = "Source/Series/Good"
        private val damagedPath = "Source/Series/Damaged"
        val goodPage: File
        val damagedFolder: File

        init {
            writeIndex(extraOwner = false)
            File(root, "download_paths.json").writeText(JSONObject().put("chapters", JSONObject()
                .put(goodId, goodPath).put(missingId, "Source/Series/Missing").put(damagedId, damagedPath)).toString())
            goodPage = chapterDirectory(goodPath, goodId).resolve("0000.png")
            writePage(goodPage, PAGE_COLOR)
            damagedFolder = chapterDirectory(damagedPath, damagedId)
            damagedFolder.resolve("0000.png").writeText("<html>invalid</html>")
        }

        private fun writePage(file: File, color: Int) {
            val bitmap = Bitmap.createBitmap(120, 170, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(color)
                file.outputStream().use { assertTrue(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally {
                bitmap.recycle()
            }
        }

        fun writeCbzChapter(pageCount: Int = 1, distinctPage: Int? = null) {
            val folder = requireNotNull(goodPage.parentFile)
            val data = goodPage.readBytes()
            assertTrue(goodPage.delete())
            assertTrue(File(folder, DOWNLOAD_COMPLETE_MARKER).delete())
            val stage = requireNotNull(prepareCbzStaging(folder, goodId, pageCount, preferCbz = true))
            val staged = List(pageCount) { page ->
                File(stage, page.toString().padStart(4, '0')).also { file ->
                    if (page == distinctPage) writePage(file, CBZ_RESUME_COLOR) else file.writeBytes(data)
                }
            }
            publishDownloadedCbz(folder, staged)
        }

        fun writeIndex(extraOwner: Boolean) {
            val records = JSONArray()
            for (chapter in entry.chapters) {
                records.put(JSONObject().put("chapterId", chapter.chapterId)
                    .put("sourceId", entry.sourceId).put("seriesId", entry.seriesId))
            }
            if (extraOwner) records.put(JSONObject().put("chapterId", goodId)
                .put("sourceId", entry.sourceId).put("seriesId", "different-series"))
            File(context.filesDir, "downloads_index.json").writeText(records.toString())
        }

        private fun chapterDirectory(path: String, id: String): File =
            File(context.filesDir, "${StorageLocation.DOWNLOADS}/$path").apply {
                assertTrue(mkdirs())
                resolve(".chapterid").writeText(id)
                resolve(".complete").writeText("1")
            }
    }

    private companion object {
        val PAGE_COLOR = Color.rgb(28, 143, 116)
        val CBZ_RESUME_COLOR = Color.rgb(197, 51, 143)
    }
}
