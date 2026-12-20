package com.mangareader.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SettingsSearchIndexTest {
    @Test fun allEightSectionsHaveDistinctStableTargets() {
        val targets = SettingsSearchTarget.entries
        assertEquals(SettingsSection.entries.toSet(), targets.map { it.section }.toSet())
        assertEquals(targets.size, targets.map { it.section to it.label }.toSet().size)
        assertTrue(targets.all { searchSettings(it.label).firstOrNull() == it })
    }

    @Test fun supportsExactAndPartialNamesPlusUsefulAliases() {
        assertEquals(SettingsSearchTarget.CBZ, searchSettings("  ÇBz! ").first())
        assertEquals(SettingsSearchTarget.DOWNLOAD_QUEUE, searchSettings("download que").first())
        assertEquals(SettingsSearchTarget.REFRESH_AGAIN, searchSettings("refresh again").first())
        assertEquals(SettingsSearchTarget.CHECK_FREQUENCY, searchSettings("chapter schedule").first())
        assertEquals(SettingsSearchTarget.INVERT_COLORS, searchSettings("invert colors").first())
        assertEquals(SettingsSearchTarget.SECURE_SCREEN, searchSettings("screenshot").first())
    }

    @Test fun keepsTheTwoWifiControlsDistinct() {
        val results = searchSettings("WI-FI only")
        assertEquals(listOf(SettingsSearchTarget.DOWNLOAD_WIFI, SettingsSearchTarget.CHECK_WIFI), results)
        assertEquals(results, searchSettings("wifi only"))
        assertEquals(SettingsSearchTarget.CHECK_WIFI, searchSettings("scheduled wi fi").first())
    }

    @Test fun hiddenControlsPointToVisibleParentsAndDangerousDiagnosticsAreNotIndexed() {
        assertEquals(SettingsSearchTarget.BRIGHTNESS, searchSettings("brightness").first())
        assertEquals(SettingsSearchTarget.BACKUP_RESTORE, searchSettings("restore backup").first())
        assertTrue(searchSettings("force a test crash").isEmpty())
        assertTrue(searchSettings("zzz-no-such-setting").isEmpty())
        assertTrue(searchSettings(" \t -- ").isEmpty())
        assertFalse(searchSettings("backup").isEmpty())
    }
}
