package com.mangareader.app

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.Shader
import android.os.ParcelFileDescriptor
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Local synthetic art only. Uses the same controls and row composables as DownloadsTab. */
@RunWith(AndroidJUnit4::class)
class DownloadsTabDesignDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun savedCoversFallbackAndDownloadsControls() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val fixtureId = UUID.randomUUID().toString()
        val cover = File(context.cacheDir, "downloads-cover-$fixtureId.png")
        val corruptCover = File(context.cacheDir, "downloads-broken-$fixtureId.png")
        val localChapterId = "downloads-thumbnail-$fixtureId"
        val chapterDir = File(File(context.filesDir, StorageLocation.CHAPTERS), offlineKey(localChapterId))
        try {
            writeArt(cover, Color.rgb(20, 40, 88), Color.rgb(105, 66, 148), Color.rgb(250, 218, 151))
            corruptCover.writeText("not an image")
            check(chapterDir.mkdirs())
            writeArt(File(chapterDir, "0000.png"), Color.rgb(14, 44, 53), Color.rgb(24, 105, 111), Color.rgb(137, 224, 193))
            File(chapterDir, ".complete").writeText("1")
            val big = DownloadedSeries(
                "local", "$fixtureId-manga", "The Last Lantern", cover.path,
                (1..18).map { DownloadedChapter("$fixtureId-$it", "Chapter $it") }, 820_343_240,
            )
            val small = DownloadedSeries(
                "manga-source", "$fixtureId-recovered", "Cloud Atlas Express", corruptCover.path,
                listOf(DownloadedChapter(localChapterId, "Chapter 1")), 29_917_592,
            )
            val noArt = DownloadedSeries(
                "aniyomi:fixture", "$fixtureId-anime", "After the Rain", "",
                listOf(DownloadedChapter("$fixtureId-episode", "Episode 1")), 133_004_192,
            )
            val entries = listOf(big, small, noArt)
            val total = summarizeDownloads(entries)
            var sort by mutableStateOf(DownloadsSortMode.SIZE)
            var descending by mutableStateOf(true)
            var filter by mutableStateOf(DownloadsMediaFilter.ALL)
            var query by mutableStateOf("")
            var searchOpen by mutableStateOf(false)
            var warning by mutableStateOf<String?>(null)
            var retries = 0
            var auditing by mutableStateOf(false)
            var pendingDelete by mutableStateOf<DownloadedSeries?>(null)
            var opened: DownloadedSeries? = null
            var deleted: DownloadedSeries? = null
            var queueOpened = false
            compose.setContent {
                MaterialTheme(colorScheme = yomuColorScheme(), typography = YomuTypography, shapes = YomuShapes) {
                    Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
                        Column {
                            val visible = filterAndSortDownloads(entries, query, sort, descending, filter)
                            DownloadsHeader(
                                queued = 2,
                                failedCount = 1,
                                onOpenQueue = { queueOpened = true },
                                checkingOffline = false,
                                onCheckOffline = {},
                                auditingStorage = auditing,
                                onAuditStorage = { auditing = true },
                            )
                            DownloadsTools(
                                summary = downloadsSummaryLabel(total, previousSnapshot = false),
                                showControls = true,
                                searchOpen = searchOpen,
                                onSearchToggle = { if (searchOpen) query = ""; searchOpen = !searchOpen },
                                onSearchFocusChanged = {},
                                query = query, onQueryChange = { query = it }, sortMode = sort,
                                onSortModeChange = { sort = it }, descending = descending,
                                onDescendingChange = { descending = it }, mediaFilter = filter,
                                onMediaFilterChange = { filter = it },
                                onClear = {
                                    query = ""
                                    searchOpen = false
                                    sort = DownloadsSortMode.SIZE
                                    descending = true
                                    filter = DownloadsMediaFilter.ALL
                                },
                            )
                            DownloadsProgress(false, null, false, false, auditing)
                            DownloadsStatusBanner(warning, retryEnabled = !auditing) {
                                retries++
                                warning = null
                            }
                            LazyColumn(modifier = Modifier.weight(1f)) {
                                items(visible, key = { it.seriesId }) { entry ->
                                    DownloadsSeriesRow(
                                        entry = entry, dim = false, badgeLocal = entry == big,
                                        unread = if (entry == big) 47 else if (entry == small) 1 else null,
                                        onOpen = { opened = entry }, onDelete = { pendingDelete = entry },
                                        deleteEnabled = !auditing,
                                    )
                                }
                            }
                            MainBottomNavigation(currentTab = 3, onSelectTab = {})
                        }
                        DownloadsDeleteDialog(pendingDelete, { pendingDelete = null }) {
                            deleted = it
                            pendingDelete = null
                        }
                    }
                }
            }
            compose.waitUntil(timeoutMillis = 15_000) {
                compose.onAllNodesWithTag("downloads-thumbnail", useUnmergedTree = true).fetchSemanticsNodes().size == 2
            }
            compose.onNodeWithText("47 unread").assertIsDisplayed()
            compose.onNodeWithText("1 episode", substring = true).assertIsDisplayed()
            compose.onNodeWithText("Delete downloads").assertDoesNotExist()
            capture("downloads-tab.png")

            compose.onNode(hasSetTextAction()).assertDoesNotExist()
            compose.onNodeWithContentDescription("Retry verification").assertDoesNotExist()
            compose.runOnIdle { warning = downloadsStatusMessage(DownloadsLoadState(unverifiedRecords = 21)) }
            compose.onNodeWithText("21 saved chapter records need verification.").assertIsDisplayed()
            capture("downloads-warning.png")
            compose.onNodeWithContentDescription("Retry verification").performClick()
            compose.runOnIdle { assertEquals(1, retries) }
            compose.onNodeWithContentDescription("Retry verification").assertDoesNotExist()

            compose.onNodeWithContentDescription("Download queue, 2 queued, 1 failed").performClick()
            compose.runOnIdle { check(queueOpened) }
            compose.onNodeWithText(big.title).performClick()
            compose.runOnIdle { assertEquals(big, opened) }

            compose.onNodeWithContentDescription("Search downloads").performClick()
            compose.onNode(hasSetTextAction()).assertIsDisplayed()
            capture("downloads-search.png")
            compose.onNode(hasSetTextAction()).performTextInput("Last Lantern")
            compose.onNodeWithText(big.title).assertIsDisplayed()
            compose.onNodeWithText(noArt.title).assertDoesNotExist()
            compose.onNodeWithContentDescription("Close search").performClick()
            compose.onNode(hasSetTextAction()).assertDoesNotExist()
            compose.runOnIdle { assertEquals("", query) }
            compose.onNodeWithText(noArt.title).assertIsDisplayed()

            compose.onNodeWithContentDescription("Sort: Size ↓").performClick()
            compose.onNodeWithText("Size").assertIsSelected()
            capture("downloads-sort.png")
            compose.onNodeWithText("Title").performClick()
            compose.onNodeWithContentDescription("Sort: Title ↓").performClick()
            compose.onNodeWithText("Ascending ↑").performClick()
            compose.onNodeWithContentDescription("Sort: Title ↑").assertIsDisplayed()
            compose.onNodeWithContentDescription("Type: All").performClick()
            compose.onNodeWithText("Manga").performClick()
            compose.onNodeWithText(noArt.title).assertDoesNotExist()
            compose.onNodeWithContentDescription("Sort: Title ↑").performClick()
            compose.onNodeWithText("Reset view").performClick()
            compose.onNodeWithContentDescription("Type: All").assertIsDisplayed()
            compose.onNodeWithContentDescription("Sort: Size ↓").assertIsDisplayed()

            compose.onNodeWithContentDescription("Actions for ${big.title}").performClick()
            compose.onNodeWithText("Delete downloads").performClick()
            compose.onNodeWithText("Delete downloads?").assertIsDisplayed()
            compose.onNodeWithText("Cancel").performClick()
            compose.runOnIdle { assertNull(deleted) }
            compose.onNodeWithContentDescription("Actions for ${big.title}").performClick()
            compose.onNodeWithText("Delete downloads").performClick()
            compose.onNodeWithText("Delete").performClick()
            compose.runOnIdle { assertEquals(big, deleted) }

            compose.onNodeWithContentDescription("Storage audit").performClick()
            compose.onNodeWithText("Auditing storage…").assertIsDisplayed()
            compose.onNodeWithContentDescription("Check offline chapters").assertIsNotEnabled()
            compose.onNodeWithContentDescription("Actions for ${big.title}").assertIsNotEnabled()
            capture("downloads-audit.png")
        } finally {
            cover.delete()
            corruptCover.delete()
            chapterDir.deleteRecursively()
        }
    }

    private fun capture(name: String) {
        val output = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
            "screencap -p /data/local/tmp/yomu-$name",
        )
        ParcelFileDescriptor.AutoCloseInputStream(output).use { it.readBytes() }
    }

    private fun writeArt(file: File, sky: Int, ground: Int, moon: Int) {
        val width = 224
        val height = 320
        val bitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            val paint = Paint(Paint.ANTI_ALIAS_FLAG)
            paint.shader = LinearGradient(0f, 0f, 0f, height.toFloat(), sky, ground, Shader.TileMode.CLAMP)
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
            paint.shader = null
            paint.color = moon
            canvas.drawCircle(146f, 100f, 43f, paint)
            for (layer in 0..2) {
                paint.color = Color.argb(90 + layer * 50, 7, 18, 27)
                val ridge = Path().apply {
                    moveTo(0f, 202f + layer * 30f)
                    lineTo(43f, 143f + layer * 42f)
                    lineTo(81f, 195f + layer * 24f)
                    lineTo(171f, 152f + layer * 40f)
                    lineTo(224f, 211f + layer * 12f)
                    lineTo(224f, 320f)
                    lineTo(0f, 320f)
                    close()
                }
                canvas.drawPath(ridge, paint)
            }
            file.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
        } finally {
            bitmap.recycle()
        }
    }
}
