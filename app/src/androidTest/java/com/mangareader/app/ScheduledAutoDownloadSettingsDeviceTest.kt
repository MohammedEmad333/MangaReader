package com.mangareader.app

import android.os.ParcelFileDescriptor
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ScheduledAutoDownloadSettingsDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun downloadSettingsShowsTheRealScheduledOptIn() {
        val instrumentation = InstrumentationRegistry.getInstrumentation()
        val app = instrumentation.targetContext
        val oldFrequency = ChapterUpdateSchedulePrefs.frequency(app)
        val oldEnabled = AutoDownloadPrefs.scheduledEnabled(app)
        try {
            ChapterUpdateSchedulePrefs.setFrequency(app, ChapterUpdateFrequency.DAILY)
            AutoDownloadPrefs.setScheduledEnabled(app, false)
            compose.setContent {
                MaterialTheme(colorScheme = yomuColorScheme(), typography = YomuTypography, shapes = YomuShapes) {
                    DownloadSettings(onOpenDownloadQueue = {})
                }
            }
            val toggle = compose.onNodeWithText("Download after scheduled checks")
            toggle.performScrollTo().assertIsDisplayed().performClick()
            compose.waitUntil(5_000) { AutoDownloadPrefs.scheduledEnabled(app) }
            compose.onNodeWithText("Saves new manga chapters in the background for titles you've opted in.").assertIsDisplayed()
            compose.waitForIdle()
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
                "screencap -p /data/local/tmp/yomu-downloads-scheduled-settings.png",
            )).use { it.readBytes() }
            ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand(
                "stat -c %s /data/local/tmp/yomu-downloads-scheduled-settings.png",
            )).bufferedReader().use { assertTrue(it.readText().trim().toInt() > 1_000) }
        } finally {
            AutoDownloadPrefs.setScheduledEnabled(app, oldEnabled)
            ChapterUpdateSchedulePrefs.setFrequency(app, oldFrequency)
        }
    }
}
