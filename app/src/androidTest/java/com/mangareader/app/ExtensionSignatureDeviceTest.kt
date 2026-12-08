package com.mangareader.app

import android.content.Context
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Real PackageManager signature reads. Uses Yomu's own installed APK as the
 * archive under test, so the installed-package and APK-file paths must agree.
 */
@RunWith(AndroidJUnit4::class)
class ExtensionSignatureDeviceTest {
    private val context: Context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun archiveAndInstalledSignersAgreeForTheSameApk() {
        val pm = context.packageManager
        val installed = ExtensionTrust.installedSigners(pm, context.packageName)
        val archive = ExtensionTrust.archiveSigners(pm, context.applicationInfo.sourceDir)
        assertTrue("installed signers must be readable", installed.isNotEmpty())
        assertTrue("archive signers must be readable", archive.isNotEmpty())
        assertTrue(installed.all { it.length == 64 })
        assertTrue(archive.any { it in installed })
    }

    @Test fun apkHashIsStableAndHex() {
        val file = java.io.File(context.applicationInfo.sourceDir)
        val first = ExtensionTrustPolicy.sha256Hex(file)
        assertEquals(first, ExtensionTrustPolicy.sha256Hex(file))
        assertEquals(64, first.length)
    }

    @Test fun missingPackageHasNoSigners() {
        assertTrue(ExtensionTrust.installedSigners(context.packageManager, "invalid.yomu.missing.pkg").isEmpty())
    }
}
