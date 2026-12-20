package com.mangareader.app

import android.content.Context
import android.content.ContextWrapper
import android.content.SharedPreferences
import android.net.Uri
import android.os.ParcelFileDescriptor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsOff
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID

@RunWith(AndroidJUnit4::class)
class NativeAdditiveRestoreDeviceTest {
    @get:Rule val compose = createComposeRule()
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    @Test fun passwordProtectedBackupAddsOnlySelectedDataAndRepeatsWithoutDuplicates() = fixture { f ->
        val password = "synthetic fixture password".toCharArray()
        try {
            f.writeBackup(password = password)
            val before = f.prefs.all
            assertTrue(Backup.previewRestoreModesFrom(f.context, f.uri).exceptionOrNull() is BackupPasswordRequiredException)
            val preview = f.preview(password)
            assertEquals(before, f.prefs.all)
            assertEquals(BackupProtection.PASSWORD, preview.replace.report.protection)
            assertEquals(NativeRestoreApplied(1, 1, 2, 1, 0), f.add(preview, NativeRestoreSelection(), password).getOrThrow())
            assertEquals(f.onDevice, Library.list(f.context).first())
            assertEquals(listOf(f.onDevice.seriesId, f.inBackup.seriesId), Library.list(f.context).map { it.seriesId })
            assertEquals(setOf("local", "recovered"), Categories.categoriesFor(f.context, f.onDevice.seriesId))
            assertEquals(setOf("recovered"), Categories.categoriesFor(f.context, f.inBackup.seriesId))
            assertTrue(f.prefs.getBoolean(f.readMark, false))
            assertTrue(f.prefs.contains(f.explicitUnread))
            assertFalse(f.prefs.getBoolean(f.explicitUnread, true))
            assertFalse(f.prefs.contains(f.inProgress))
            assertEquals(4, f.prefs.getInt(f.position, 0))
            assertFalse(f.prefs.contains(f.bookmark))
            assertEquals("local download location", f.prefs.getString("storage_dir", null))
            assertEquals("local history", f.prefs.getString("history_json", null))
            assertEquals("local queue", f.prefs.getString("download_queue_json", null))
            assertEquals("local-only", f.prefs.getString("local marker", null))
            assertEquals("local source flag", f.sourcePrefs.getString("test source marker", null))
            assertEquals("test pages", f.download.readText())

            val bookmarkChoice = NativeRestoreSelection(library = false, readMarks = false, bookmarks = true)
            assertEquals(NativeRestoreApplied(0, 0, 0, 0, 1), f.add(f.preview(password), bookmarkChoice, password).getOrThrow())
            assertTrue(f.prefs.getBoolean(f.bookmark, false))
            val again = f.preview(password)
            assertTrue(requireNotNull(again.add).selected(NativeRestoreSelection(bookmarks = true)).all { it.writes.isEmpty() })
            assertEquals(2, Library.list(f.context).size)
        } finally {
            password.fill('\u0000')
        }
    }

    @Test fun aChangedArchiveOrLocalReviewNeverAppliesTheEarlierChoice() = fixture { f ->
        val original = f.preview()
        f.writeBackup(appVersion = "another backup")
        val before = f.prefs.all
        assertTrue(f.add(original).isFailure)
        assertEquals(before, f.prefs.all)
        val current = f.preview()
        f.prefs.edit().putBoolean(f.readMark, false).commit()
        val changed = f.prefs.all
        assertTrue(f.add(current).isFailure)
        assertEquals(changed, f.prefs.all)

        val reviewed = f.preview()
        f.prefs.edit().putString("unrelated theme", "fresh local value").commit()
        assertTrue(f.add(reviewed).isSuccess)
        assertEquals("fresh local value", f.prefs.getString("unrelated theme", null))
        assertFalse(f.prefs.getBoolean(f.readMark, true))
    }

    @Test fun failedCommitRollsBackOnlyTouchedPreferencesAndLeavesDownloadsAlone() = fixture { f ->
        val preview = f.preview()
        val before = f.prefs.all
        f.context.failNextAppCommit = true
        val result = f.add(preview, NativeRestoreSelection(bookmarks = true))
        assertTrue(result.isFailure)
        assertEquals(before, f.prefs.all)
        assertEquals("test pages", f.download.readText())
        assertEquals("local source flag", f.sourcePrefs.getString("test source marker", null))
    }

    @Test fun addChoicesAreReadOnlyAndReplaceStillHasItsSeparateWarning() = fixture { f ->
        val preview = f.preview()
        val before = f.prefs.all
        var selected: NativeRestoreSelection? = null
        compose.setContent {
            var replace by remember { mutableStateOf(false) }
            MaterialTheme(colorScheme = yomuColorScheme(), typography = YomuTypography, shapes = YomuShapes) {
                if (replace) {
                    NativeBackupReplacementDialog(
                        restoreVerification = preview.replace.report,
                        restoreImpact = preview.replace.impact,
                        onDismissRestore = { replace = false },
                        onConfirmRestore = { error("Opening the replacement warning must not restore") },
                    )
                } else {
                    NativeAdditiveRestoreDialog(
                        report = preview.replace.report,
                        plan = preview.add,
                        onAdd = { selected = it },
                        onReplace = { replace = true },
                        onDismiss = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Add missing library data").assertIsDisplayed()
        compose.onNodeWithText("1 new category · 2 assignments to add").assertIsDisplayed()
        capture("preview")
        val content = compose.onNodeWithTag("native-additive-restore-content")
        content.performScrollToNode(hasText("Bookmarks"))
        compose.onNodeWithText("Bookmarks").assertIsOff()
        compose.onNodeWithText("1 available if selected · 0 already here · 0 skipped").assertIsDisplayed()
        compose.onNodeWithText("Bookmarks").performClick()
        compose.onNodeWithText("1 to add · 0 already here · 0 skipped").assertIsDisplayed()
        compose.onNodeWithText("Add selected data").performClick()
        compose.runOnIdle { assertEquals(NativeRestoreSelection(bookmarks = true), selected) }
        assertEquals(before, f.prefs.all)
        compose.onNodeWithText("Replace from backup…").performClick()
        compose.onNodeWithText("Restore this backup?").assertIsDisplayed()
        compose.onNodeWithText("Confirming will REPLACE your library", substring = true).assertIsDisplayed()
        capture("replace")
        compose.onNodeWithText("Cancel").performClick()
        compose.onNodeWithText("Add missing library data").assertIsDisplayed()
        assertEquals(before, f.prefs.all)
    }

    private fun capture(name: String) {
        compose.waitForIdle()
        val path = "/data/local/tmp/yomu-native-restore-$name.png"
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("screencap -p $path"))
            .use { it.readBytes() }
        ParcelFileDescriptor.AutoCloseInputStream(instrumentation.uiAutomation.executeShellCommand("stat -c %s $path"))
            .bufferedReader().use { assertTrue(it.readText().trim().toInt() > 1_000) }
    }

    private fun fixture(test: (Fixture) -> Unit) {
        val context = IsolatedContext(instrumentation.targetContext)
        try { test(Fixture(context)) } finally { context.cleanUp() }
    }

    private class Fixture(val context: IsolatedContext) {
        val prefs = context.getSharedPreferences("manga_reader", Context.MODE_PRIVATE)
        val sourcePrefs = context.getSharedPreferences("source_11", Context.MODE_PRIVATE)
        val onDevice = LibraryEntry("11:/saved", "tachi:11", "Harbor Lights", "local cover", 20)
        val inBackup = LibraryEntry("11:/recovered", "tachi:11", "North Pier", "old cover", 10)
        val readMark = "read:tachi:11|11:/first"
        val explicitUnread = "read:tachi:11|11:/reset"
        val inProgress = "read:tachi:11|11:/reading"
        val position = "pos:tachi:11|11:/reading"
        val bookmark = "bm:tachi:11|11:/first"
        val download = File(context.filesDir, "chapter.cbz").apply { writeText("test pages") }
        private val file = File(context.filesDir, "fixture-backup.json")
        val uri = Uri.fromFile(file)

        init {
            val localLibrary = JSONArray(listOf(onDevice.toJson())).toString()
            val localCategories = JSONArray(listOf(JSONObject().put("id", "local").put("name", "Reading"))).toString()
            val localAssignments = JSONObject().put(onDevice.seriesId, JSONArray(listOf("local"))).toString()
            assertTrue(prefs.edit().putString("library_json", localLibrary).putString("categories_json", localCategories)
                .putString("category_assign_json", localAssignments).putString("storage_dir", "local download location")
                .putString("history_json", "local history").putString("download_queue_json", "local queue")
                .putString("local marker", "local-only").putInt(position, 4).putBoolean(explicitUnread, false).commit())
            assertTrue(sourcePrefs.edit().putString("test source marker", "local source flag").commit())
            writeBackup()
        }

        fun writeBackup(appVersion: String = "0.349-test", password: CharArray? = null) {
            val library = JSONArray(listOf(onDevice.copy(title = "Old title").toJson(), inBackup.toJson())).toString()
            val categories = JSONArray(listOf(JSONObject().put("id", "recovered").put("name", "Recovered"))).toString()
            val membership = JSONObject().put(onDevice.seriesId, JSONArray(listOf("recovered")))
                .put(inBackup.seriesId, JSONArray(listOf("recovered"))).toString()
            val app = BackupCodec.encode(mapOf(
                "library_json" to library, "categories_json" to categories, "category_assign_json" to membership,
                readMark to true, explicitUnread to true, inProgress to true, bookmark to true, position to 99,
                "storage_dir" to "old download location", "history_json" to "old history", "backup_frequency_hours" to 6,
            ), emptySet())
            val source = BackupCodec.encode(mapOf("test source marker" to "archive source flag"), emptySet())
            val raw = JSONObject().put("version", 1).put("app", appVersion)
                .put("stores", JSONObject().put("manga_reader", app).put("source_11", source)).toString().toByteArray()
            file.writeBytes(if (password == null) raw else BackupEnvelope.encryptWithPassword(raw, password))
        }

        fun preview(password: CharArray? = null) = Backup.previewRestoreModesFrom(context, uri, password).getOrThrow()
        fun add(preview: NativeRestoreModesPreview, selection: NativeRestoreSelection = NativeRestoreSelection(), password: CharArray? = null) =
            Backup.addMissingFrom(context, uri, preview.replace.report, requireNotNull(preview.add), selection, password)
    }

    private class IsolatedContext(base: Context) : ContextWrapper(base) {
        private val prefix = "native-add-test-${UUID.randomUUID()}"
        private val names = mutableSetOf<String>()
        private val folder = File(base.cacheDir, prefix).apply { mkdirs() }
        var failNextAppCommit = false
        override fun getApplicationContext(): Context = this
        override fun getFilesDir(): File = folder
        override fun getSharedPreferences(name: String, mode: Int): SharedPreferences {
            val scoped = "$prefix-$name"
            names += scoped
            val prefs = super.getSharedPreferences(scoped, mode)
            if (name != "manga_reader" || !failNextAppCommit) return prefs
            return object : SharedPreferences by prefs {
                override fun edit(): SharedPreferences.Editor {
                    val editor = prefs.edit()
                    return object : SharedPreferences.Editor by editor {
                        override fun commit(): Boolean {
                            val saved = editor.commit()
                            if (!failNextAppCommit) return saved
                            failNextAppCommit = false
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
