package com.mangareader.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.os.ParcelFileDescriptor
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class MangaMigrationDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun copyPreviewShowsPartialMatchAndMergesWithoutTouchingOriginal() = withFixture { f ->
        f.addExistingDestination()
        f.markRead(f.old, f.oldOne)
        f.markRead(f.old, f.oldTwo)
        f.markBookmarked(f.old, f.oldOne)
        f.markBookmarked(f.old, f.oldTwo)
        f.markBookmarked(f.target, f.targetOne)
        f.markRead(f.target, f.targetUnrelated)
        savePage(f.context, f.key(f.old, f.oldOne), 6)
        savePage(f.context, f.key(f.target, f.targetOne), 3)
        val before = prefs(f.context).all
        val listings = f.listings(targetLive = listOf(f.targetOne, f.targetUnrelated))
        show(f.preview(listings), onAction = { plan, mode -> f.commit(listings, plan, mode) })

        compose.onNodeWithText("Migration preview").assertIsDisplayed()
        compose.onNodeWithText("Move…").assertIsNotEnabled()
        assertEquals(before, prefs(f.context).all)
        capture("partial")
        val details = compose.onNodeWithTag("migration-preview-content")
        details.performScrollToNode(hasText("Show chapter details"))
        compose.onNodeWithText("Show chapter details").performClick()
        details.performScrollToNode(hasText("No destination chapter has this number", substring = true))
        compose.onNodeWithText("No destination chapter has this number", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Copy").performClick()
        compose.waitForIdle()

        assertTrue(Library.contains(f.context, f.old.sourceId, f.old.seriesId))
        assertEquals(f.existingTarget, Library.list(f.context).first { it.seriesId == f.target.seriesId })
        assertEquals(setOf(f.sourceCategory.id), Categories.categoriesFor(f.context, f.old.seriesId))
        assertEquals(setOf(f.sourceCategory.id, f.targetCategory.id), Categories.categoriesFor(f.context, f.target.seriesId))
        assertTrue(f.isRead(f.target, f.targetOne))
        assertTrue(f.isRead(f.target, f.targetUnrelated))
        assertTrue(f.isRead(f.old, f.oldTwo))
        assertTrue(f.isBookmarked(f.target, f.targetOne))
        assertTrue(f.isBookmarked(f.old, f.oldTwo))
        assertEquals(6, savedPage(f.context, f.key(f.old, f.oldOne)))
        assertEquals(3, savedPage(f.context, f.key(f.target, f.targetOne)))
    }

    @Test fun moveRequiresConfirmationAndOnlyRemovesOriginalLibraryPlacements() = withFixture { f ->
        f.markRead(f.old, f.oldOne)
        f.markBookmarked(f.old, f.oldTwo)
        savePage(f.context, f.key(f.old, f.oldOne), 7)
        val listings = f.listings()
        val before = prefs(f.context).all
        show(f.preview(listings), onAction = { plan, mode -> f.commit(listings, plan, mode) })

        compose.onNodeWithText("Move…").performClick()
        compose.onNodeWithText("Confirm move").assertIsDisplayed()
        capture("confirm")
        assertEquals(before, prefs(f.context).all)
        compose.onNodeWithText("Back to preview").performClick()
        compose.onNodeWithText("Copy").assertIsDisplayed()
        compose.onNodeWithText("Move…").performClick()
        compose.onNodeWithText("Confirm move").performClick()
        compose.waitForIdle()

        assertFalse(Library.contains(f.context, f.old.sourceId, f.old.seriesId))
        assertTrue(Library.contains(f.context, f.target.sourceId, f.target.seriesId))
        assertTrue(Categories.categoriesFor(f.context, f.old.seriesId).isEmpty())
        assertEquals(setOf(f.sourceCategory.id), Categories.categoriesFor(f.context, f.target.seriesId))
        assertTrue(f.isRead(f.target, f.targetOne))
        assertTrue(f.isBookmarked(f.target, f.targetTwo))
        assertTrue(f.isRead(f.old, f.oldOne))
        assertTrue(f.isBookmarked(f.old, f.oldTwo))
        assertEquals(7, savedPage(f.context, f.key(f.old, f.oldOne)))
        assertEquals(0, savedPage(f.context, f.key(f.target, f.targetOne)))
    }

    @Test fun unavailableDestinationHasRetryAndNeitherActionUntilTheListLoads() = withFixture { f ->
        val before = prefs(f.context).all
        var attempts = 0
        compose.setContent {
            theme {
                MangaMigrationPreviewDialog(
                    load = {
                        attempts++
                        f.preview(f.listings(targetLive = if (attempts == 1) emptyList() else listOf(f.targetOne)))
                    },
                    apply = { _, _ -> error("Retry must not write the library") },
                    onApplied = {},
                    onDismiss = {},
                )
            }
        }
        compose.onNodeWithText("Retry").assertIsDisplayed()
        compose.onNodeWithText("Copy").assertDoesNotExist()
        compose.onNodeWithText("Move…").assertDoesNotExist()
        capture("blocked")
        compose.onNodeWithText("Retry").performClick()
        compose.onNodeWithText("Copy").assertIsDisplayed()
        assertEquals(before, prefs(f.context).all)
    }

    @Test fun stalePreferencesOrAnAmbiguousLiveListCannotApplyTheReviewedMove() = withFixture { f ->
        f.markRead(f.old, f.oldOne)
        val listings = f.listings()
        val reviewed = (f.preview(listings) as MangaMigrationPreview.Ready).plan
        f.markBookmarked(f.old, f.oldTwo)
        val before = prefs(f.context).all
        val changed = f.commit(listings, reviewed, MangaMigrationMode.Move) as MangaMigrationResult.ReviewAgain
        assertTrue((changed.preview as MangaMigrationPreview.Ready).updated)
        assertEquals(before, prefs(f.context).all)
        val collision = listings.copy(targetLive = listings.targetLive + f.targetOne.copy(id = "another-scan"))
        val result = f.commit(collision, reviewed, MangaMigrationMode.Move) as MangaMigrationResult.ReviewAgain
        assertFalse((result.preview as MangaMigrationPreview.Ready).plan.canMove)
        assertEquals(before, prefs(f.context).all)
    }

    @Test fun cachedOnlyPreviewCopiesProvenNumbersAndRejectsMove() = withFixture { f ->
        f.markRead(f.old, f.oldOne)
        f.markBookmarked(f.old, f.oldTwo)
        val unproven = f.oldTwo.copy(reportedNumber = Chapter.NO_NUMBER)
        val listings = f.listings(originLive = emptyList(), originCached = listOf(f.oldOne, unproven))
        val plan = (f.preview(listings) as MangaMigrationPreview.Ready).plan
        assertFalse(plan.canMove)
        val before = prefs(f.context).all
        assertTrue(f.commit(listings, plan, MangaMigrationMode.Move) is MangaMigrationResult.ReviewAgain)
        assertEquals(before, prefs(f.context).all)
        assertEquals(MangaMigrationResult.Applied, f.commit(listings, plan, MangaMigrationMode.Copy))
        assertTrue(f.isRead(f.target, f.targetOne))
        assertFalse(f.isBookmarked(f.target, f.targetTwo))
        assertTrue(f.isBookmarked(f.old, f.oldTwo))
    }

    @Test fun failedPreferenceCommitRestoresOriginalLibraryCategoriesAndFlags() = withFixture { f ->
        f.markRead(f.old, f.oldOne)
        f.markBookmarked(f.old, f.oldTwo)
        val listings = f.listings()
        val plan = (f.preview(listings) as MangaMigrationPreview.Ready).plan
        val before = prefs(f.context).all
        f.context.failNextCommit = true
        assertEquals(MangaMigrationResult.WriteFailed, f.commit(listings, plan, MangaMigrationMode.Move))
        assertEquals(before, prefs(f.context).all)
    }

    private fun show(
        preview: MangaMigrationPreview,
        onAction: (MangaMigrationPlan, MangaMigrationMode) -> MangaMigrationResult,
    ) = compose.setContent {
        theme {
            MangaMigrationPreviewDialog(load = { preview }, apply = onAction, onApplied = {}, onDismiss = {})
        }
    }

    @androidx.compose.runtime.Composable
    private fun theme(content: @androidx.compose.runtime.Composable () -> Unit) {
        MaterialTheme(colorScheme = yomuColorScheme(), typography = YomuTypography, shapes = YomuShapes, content = content)
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val path = "/data/local/tmp/yomu-manga-migration-$name.png"
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("screencap -p $path"))
            .use { it.readBytes() }
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("stat -c %s $path"))
            .bufferedReader().use { assertTrue(it.readText().trim().toInt() > 1_000) }
    }

    private fun withFixture(test: (Fixture) -> Unit) {
        val context = IsolatedContext(instrumentation.targetContext)
        try { test(Fixture(context)) } finally { context.cleanUp() }
    }

    private class Fixture(val context: IsolatedContext) {
        val old = LibraryEntry("old-series", "old-source", "Harbor Lights", "", 11L)
        val target = LibraryEntry("new-series", "new-source", "Harbor Lights", "", 0L)
        val existingTarget = target.copy(title = "Harbor Lights", cover = "existing-cover", addedAt = 22L)
        private val from = MigrateFrom(old.seriesId, old.sourceId, old.title)
        val sourceCategory = Categories.addAndGet(context, "Reading")
        val targetCategory = Categories.addAndGet(context, "Favorites")
        val oldOne = chapter("old-1", 1f)
        val oldTwo = chapter("old-2", 2f)
        val targetOne = chapter("new-1", 1f)
        val targetTwo = chapter("new-2", 2f)
        val targetUnrelated = chapter("new-3", 3f)

        init {
            Library.add(context, old)
            Categories.setCategoriesFor(context, old.seriesId, setOf(sourceCategory.id))
        }

        fun addExistingDestination() {
            Library.add(context, existingTarget)
            Categories.setCategoriesFor(context, target.seriesId, setOf(targetCategory.id))
        }

        private fun chapter(id: String, number: Float) = Chapter(id, "Chapter ${number.toInt()}", number = number, reportedNumber = number)
        fun key(entry: LibraryEntry, chapter: Chapter) = chapterKeyOf(entry.sourceId, chapter)
        fun markRead(entry: LibraryEntry, chapter: Chapter) = ReadState.setRead(context, key(entry, chapter), true)
        fun markBookmarked(entry: LibraryEntry, chapter: Chapter) = Bookmarks.setBookmarked(context, key(entry, chapter), true)
        fun isRead(entry: LibraryEntry, chapter: Chapter) = ReadState.isRead(context, key(entry, chapter))
        fun isBookmarked(entry: LibraryEntry, chapter: Chapter) = Bookmarks.isBookmarked(context, key(entry, chapter))

        fun listings(
            originLive: List<Chapter> = listOf(oldOne, oldTwo),
            originCached: List<Chapter> = emptyList(),
            targetLive: List<Chapter> = listOf(targetOne, targetTwo),
        ) = MangaMigrationListings("Lantern Manga", "North Pier Manga", target, originLive, originCached, targetLive)

        fun preview(listings: MangaMigrationListings) = migrationPreview(context, from, listings)
        fun commit(listings: MangaMigrationListings, plan: MangaMigrationPlan, mode: MangaMigrationMode) =
            commitMangaMigration(context, from, listings, plan, mode)
    }

    private class IsolatedContext(base: Context) : ContextWrapper(base) {
        private val prefix = "migration-test-${UUID.randomUUID()}"
        private val names = mutableSetOf<String>()
        private val folder = File(base.cacheDir, prefix).apply { mkdirs() }
        var failNextCommit = false
        override fun getFilesDir(): File = folder
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val scoped = "$prefix-$name"
            names += scoped
            val prefs = super.getSharedPreferences(scoped, mode)
            if (!failNextCommit) return prefs
            return object : SharedPreferences by prefs {
                override fun edit(): SharedPreferences.Editor {
                    val edit = prefs.edit()
                    return object : SharedPreferences.Editor by edit {
                        override fun commit(): Boolean {
                            val saved = edit.commit()
                            if (!failNextCommit) return saved
                            failNextCommit = false
                            return false
                        }
                    }
                }
            }
        }

        fun cleanUp() {
            names.forEach(baseContext::deleteSharedPreferences)
            folder.deleteRecursively()
        }
    }
}
