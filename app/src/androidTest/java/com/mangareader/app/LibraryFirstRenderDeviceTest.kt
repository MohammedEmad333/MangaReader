package com.mangareader.app

import android.content.Context
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryFirstRenderDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun downloadedIsAbsentFromFilters() {
        val off = FilterState.OFF
        compose.setContent {
            MaterialTheme {
                Column {
                    LibraryFilterOptions(off, off, off, off, off, off, {}, {}, {}, {}, {}, {})
                }
            }
        }
        compose.onNodeWithText("Unread").assertExists()
        compose.onNodeWithText("Downloaded").assertDoesNotExist()
    }

    @Test fun populatedGridDrawsWhileIndexReadIsBlocked() {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val prefs = context.getSharedPreferences("manga_reader", Context.MODE_PRIVATE)
        val before = prefs.all
        val entry = LibraryEntry(UUID.randomUUID().toString(), "test", "First render fixture", "", 1L)
        val scroll = ScrollMemory()
        try {
            prefs.edit().putInt("lib_f_dl", FilterState.INCLUDE.stored)
                .putString("lib_group", LibraryGroup.UNGROUPED.key)
                .putString("lib_display", LibraryDisplay.COMFORTABLE_GRID.key)
                .putBoolean("lib_badge_dl", true).apply()
            assertFalse(LibraryPrefs.anyFilterActive(context))
            Library.add(context, entry)
            DownloadIndex.invalidate()
            // readForRecovery and the legacy read both acquire this monitor.
            synchronized(DownloadIndexStorage) {
                compose.setContent {
                    MaterialTheme {
                        LibraryTab(
                            libraryTick = 0, error = null, activeCategory = null,
                            onCategoryChange = {}, search = "", onSearchChange = {},
                            searchOpen = false, onSearchOpenChange = {}, scroll = scroll,
                            onOpen = {}, onRemoveMany = {}, onMarkRead = {},
                            onMarkUnread = {}, onDownloadMany = {},
                        )
                    }
                }
                compose.waitUntil(timeoutMillis = 10_000) {
                    compose.onAllNodesWithText(entry.title).fetchSemanticsNodes().isNotEmpty()
                }
                compose.onNodeWithText(entry.title).assertIsDisplayed()
                assertEquals(FilterState.INCLUDE.stored, prefs.getInt("lib_f_dl", 0))
            }
        } finally {
            Library.remove(context, entry.sourceId, entry.seriesId)
            val restore = prefs.edit().remove("lib_f_dl").remove("lib_badge_dl")
            (before["lib_f_dl"] as? Int)?.let { restore.putInt("lib_f_dl", it) }
            (before["lib_badge_dl"] as? Boolean)?.let { restore.putBoolean("lib_badge_dl", it) }
            restore.putString("lib_group", before["lib_group"] as? String)
            restore.putString("lib_display", before["lib_display"] as? String)
            restore.apply()
        }
    }
}
