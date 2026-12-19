package com.mangareader.app

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LibraryPreparationDeviceTest {
    @get:Rule val compose = createComposeRule()

    @Test fun readyGridReplacesPendingBeforeTheDelay() {
        val pending = mutableStateOf(true)
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                if (pending.value) LibraryPreparationPending(error = null)
                else Text("Grid ready")
            }
        }

        val label = compose.onNodeWithText("Preparing library…")
        compose.mainClock.advanceTimeBy(300)
        label.assertDoesNotExist()
        compose.runOnIdle { pending.value = false }
        compose.mainClock.advanceTimeBy(48)
        compose.onNodeWithText("Grid ready").assertIsDisplayed()
        label.assertDoesNotExist()

        // Let the old delay elapse, then reenter. A fresh visit must not
        // inherit a timer or a visible indicator from the first visit.
        compose.mainClock.advanceTimeBy(500)
        compose.runOnIdle { pending.value = true }
        compose.mainClock.advanceTimeBy(300)
        label.assertDoesNotExist()
        compose.mainClock.advanceTimeBy(200)
        label.assertIsDisplayed()
    }

    @Test fun slowPreparationShowsProgressButDoesNotDelayErrors() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            MaterialTheme {
                LibraryPreparationPending(error = "Library fixture error")
            }
        }

        val label = compose.onNodeWithText("Preparing library…")
        val error = compose.onNodeWithText("Library fixture error")
        error.assertIsDisplayed()
        compose.mainClock.advanceTimeBy(400)
        label.assertDoesNotExist()
        compose.mainClock.advanceTimeBy(120)
        label.assertIsDisplayed()
        error.assertIsDisplayed()
    }
}
