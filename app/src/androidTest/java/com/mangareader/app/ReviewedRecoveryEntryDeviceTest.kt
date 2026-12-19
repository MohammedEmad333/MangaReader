package com.mangareader.app

import android.graphics.Bitmap
import android.graphics.Color
import android.os.ParcelFileDescriptor
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.util.UUID
import org.json.JSONObject
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

/** Opens the same More entry as production, on synthetic app-private files only. */
@RunWith(AndroidJUnit4::class)
class ReviewedRecoveryEntryDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun moreEntryProtectsFreshAuditBeforeAnyOrdinaryRefresh() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val filesDir = context.filesDir.canonicalFile
        val index = File(filesDir, "downloads_index.json")
        val paths = File(filesDir, "download_paths.json")
        // Never use a selected external tree, wait on a real queue, or disturb interrupted files.
        check(StorageLocation.chosen(context) == null)
        check(DownloadQueue.items.isEmpty() && DownloadQueue.activeId == null)
        check(!reviewedRecoveryHasPendingJournal(context))
        listOf(index, paths).forEach {
            check(!File(it.path + ".new").exists() && !File(it.path + ".bak").exists())
        }
        val originalIndex = index.takeIf(File::exists)?.readBytes()
        val originalPaths = paths.takeIf(File::exists)?.readBytes()
        val source = "AuditFixture-${UUID.randomUUID()}"
        val sourceId = "$source-source"
        val chapterId = "$source-chapter"
        val relative = "$source/FixtureSeries/Chapter 1"
        val root = File(filesDir, StorageLocation.DOWNLOADS)
        val rootOriginallyExists = root.exists()
        val syntheticSource = File(root, source)
        val folder = File(root, relative)
        val page = File(folder, "0000.png")
        val marker = File(folder, ".chapterid")
        val complete = File(folder, ".complete")
        val previousPaused = DownloadQueue.paused
        val baselineIndex = originalIndex ?: "[]".encodeToByteArray()
        val pathJson = originalPaths?.let { JSONObject(it.decodeToString()) } ?: JSONObject()
        fun map(name: String) = (pathJson.optJSONObject(name) ?: JSONObject()).also { pathJson.put(name, it) }
        map("sources").put(sourceId, source)
        map("series").put("$sourceId|series", "FixtureSeries")
        map("chapters").put(chapterId, relative)
        val baselinePaths = pathJson.toString().encodeToByteArray()

        try {
            DownloadQueue.setPaused(context, false)
            check(folder.mkdirs())
            marker.writeText(chapterId)
            complete.writeText("1")
            val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888)
            try {
                bitmap.eraseColor(Color.MAGENTA)
                page.outputStream().use { check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it)) }
            } finally { bitmap.recycle() }
            val baselinePage = page.readBytes()
            index.writeBytes(baselineIndex)
            paths.writeBytes(baselinePaths)
            val expected = generateReviewedDownloadDryRun(context) {}
            val fixture = expected.entries.single { it.target.path == folder.path }
            assertEquals(DownloadRecoveryDisposition.EXACT_MARKER_MATCH, fixture.disposition)
            assertEquals(chapterId, fixture.candidate?.chapterId)
            compose.setContent { MaterialTheme { MoreTab(onOpenDownloads = {}, onOpenSettings = {}) } }
            compose.onNodeWithText("Reviewed download recovery").performClick()
            compose.waitUntil(timeoutMillis = 10_000) {
                compose.onAllNodesWithText("Maintenance on. Ordinary Downloads refresh is paused.")
                    .fetchSemanticsNodes().isNotEmpty()
            }
            var ordinaryRefreshRan = false
            DownloadIndex.withOrdinaryDownloadRefresh(context) { ordinaryRefreshRan = true }
            assertFalse("The production entry must acquire maintenance before preflight", ordinaryRefreshRan)
            compose.onNodeWithText("Generate fresh recovery dry-run").assertIsEnabled().performClick()
            val summary = "${expected.entries.size} complete unlinked folders · ${expected.proposedCount} proposed · ${expected.reviewCount} need review"
            compose.waitUntil(timeoutMillis = 15_000) {
                compose.onAllNodesWithText(summary).fetchSemanticsNodes().isNotEmpty()
            }
            compose.onNodeWithText("Save fresh dry-run TXT").assertIsEnabled()
            // Shell-owned output outlives the test app's Gradle-managed uninstall.
            val capture = InstrumentationRegistry.getInstrumentation().uiAutomation.executeShellCommand(
                "screencap -p /data/local/tmp/yomu-reviewed-recovery-entry.png",
            )
            ParcelFileDescriptor.AutoCloseInputStream(capture).use { it.readBytes() }
            assertArrayEquals(baselineIndex, index.readBytes())
            assertArrayEquals(baselinePaths, paths.readBytes())
            assertArrayEquals(baselinePage, page.readBytes())
            assertEquals(chapterId, marker.readText())
            assertEquals("1", complete.readText())
            assertFalse(DownloadQueue.paused)
            assertTrue(DownloadQueue.items.isEmpty())
            compose.onNodeWithText("Close").performClick()
            compose.waitUntil(timeoutMillis = 10_000) {
                DownloadIndex.withOrdinaryDownloadRefresh(context) { ordinaryRefreshRan = true }
                ordinaryRefreshRan
            }
        } finally {
            if (originalIndex == null) index.delete() else index.writeBytes(originalIndex)
            if (originalPaths == null) paths.delete() else paths.writeBytes(originalPaths)
            syntheticSource.deleteRecursively()
            if (!rootOriginallyExists && root.list()?.isEmpty() == true) root.delete()
            DownloadQueue.setPaused(context, previousPaused)
        }
    }
}
