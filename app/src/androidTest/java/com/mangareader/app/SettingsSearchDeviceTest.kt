package com.mangareader.app

import android.os.ParcelFileDescriptor
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.isDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performImeAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.unit.dp
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class SettingsSearchDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private lateinit var settingsView: View

    @Test fun findCbzJumpWithoutTogglingAndReturnToTheSameResults() {
        val original = DownloadFormatPrefs.saveAsCbz(instrumentation.targetContext)
        openSettings()
        compose.onNodeWithText("Customize Yomu").assertIsDisplayed()
        query("CBZ", submit = false)
        val result = result(SettingsSearchTarget.CBZ)
        result.assertIsDisplayed()
        capture("results")
        result.performClick()
        awaitKeyboardHidden()
        val anchor = awaitTarget(SettingsSearchTarget.CBZ)
        anchor.assertIsDisplayed()
        compose.onNodeWithText("Search result").assertIsDisplayed()
        compose.onNodeWithText(SettingsSearchTarget.CBZ.label).assertIsDisplayed()
        assertEquals(original, DownloadFormatPrefs.saveAsCbz(instrumentation.targetContext))
        capture("jump")
        compose.onNodeWithContentDescription("Back").performClick()
        result.assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear settings search").performClick()
        compose.onNodeWithText("Customize Yomu").assertIsDisplayed()
    }

    @Test fun scrollsBelowTheFoldAndDoesNotChangeTheRefreshPolicy() {
        val original = LibraryRefreshPrefs.minimumAge(instrumentation.targetContext)
        openSettings(narrow = true)
        query("minimum age")
        result(SettingsSearchTarget.REFRESH_AGAIN).performClick()
        awaitTarget(SettingsSearchTarget.REFRESH_AGAIN).assertIsDisplayed()
        compose.onNodeWithText("Refresh again").assertIsDisplayed()
        assertEquals(original, LibraryRefreshPrefs.minimumAge(instrumentation.targetContext))
    }

    @Test fun noResultsAndActionRowsNeverOpenTheirDialogs() {
        openSettings()
        query("zzznosuchsetting")
        compose.onNodeWithText("No settings found").assertIsDisplayed()
        compose.onNodeWithContentDescription("Clear settings search").performClick()
        query("clear cookies")
        result(SettingsSearchTarget.COOKIES).performClick()
        awaitTarget(SettingsSearchTarget.COOKIES).assertIsDisplayed()
        compose.onNodeWithText("Clear cookies?").assertDoesNotExist()
    }

    private fun openSettings(narrow: Boolean = false) {
        compose.setContent {
            val view = LocalView.current
            SideEffect { settingsView = view }
            MaterialTheme(colorScheme = yomuColorScheme(), typography = YomuTypography, shapes = YomuShapes) {
                Box(modifier = if (narrow) Modifier.height(320.dp) else Modifier) {
                    SettingsScreen(onBack = {}, onOpenDownloadQueue = { error("Search must not open the queue") }, onOpenUpdateSeries = {})
                }
            }
        }
    }

    private fun query(text: String, submit: Boolean = true) {
        val field = compose.onNodeWithText("Search settings")
        field.performTextInput(text)
        if (submit) field.performImeAction()
    }

    private fun result(target: SettingsSearchTarget) = compose.onNodeWithTag("settings-search-result-${target.name}")

    private fun awaitTarget(target: SettingsSearchTarget) = compose.onNodeWithTag("settings-search-target-${target.name}")
        .also { node -> compose.waitUntil(6_000) { runCatching { node.isDisplayed() }.getOrDefault(false) } }

    private fun awaitKeyboardHidden() {
        // Compose can settle before the independent Android IME surface moves.
        compose.waitUntil(6_000) {
            compose.runOnIdle {
                ViewCompat.getRootWindowInsets(settingsView)?.isVisible(WindowInsetsCompat.Type.ime()) == false
            }
        }
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val path = "/data/local/tmp/yomu-settings-search-$name.png"
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("screencap -p $path"))
            .use { it.readBytes() }
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("stat -c %s $path"))
            .bufferedReader().use { assertTrue(it.readText().trim().toInt() > 1_000) }
    }
}
