package com.mangareader.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import org.junit.After
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The reader page-cache prune against a real Android filesystem: folder mtimes,
 * recursive deletion and the in-use guard. The size budget is covered on the
 * JVM by ReaderPageCachePruneTest.
 *
 * Assertions are on the folders left behind, not on prune()'s count: App also
 * prunes once when the instrumentation process starts, under the same policy.
 */
@RunWith(AndroidJUnit4::class)
class ReaderPageCacheDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val root get() = ReaderPageCache.root(context)
    private val names = listOf("devtest-expired", "devtest-recent", "devtest-in-use")
    private val longAgo get() = System.currentTimeMillis() - ReaderPageCache.MAX_AGE_MS - 24L * 60 * 60 * 1000

    private fun folder(name: String, stamp: Long): File =
        File(root, name).apply {
            mkdirs()
            File(this, "0000").writeBytes(ByteArray(64) { 1 })
            File(this, "0001").writeBytes(ByteArray(64) { 2 })
            listFiles()!!.forEach { assertTrue(it.setLastModified(stamp)) }
            assertTrue(setLastModified(stamp))
        }

    @After fun cleanUp() {
        names.forEach { File(root, it).deleteRecursively() }
    }

    @Test fun expiredFoldersGoWhileRecentAndInUseFoldersStay() {
        val expired = folder("devtest-expired", longAgo)
        val recent = folder("devtest-recent", System.currentTimeMillis())
        val inUse = folder("devtest-in-use", longAgo)
        // markUsed refreshes the stamp; put it back so only the in-use guard can save it.
        ReaderPageCache.markUsed(inUse)
        inUse.listFiles()!!.forEach { it.setLastModified(longAgo) }
        assertTrue(inUse.setLastModified(longAgo))

        ReaderPageCache.prune(context)

        assertFalse("expired folder should be removed", expired.exists())
        assertTrue("recent folder should be kept", File(recent, "0001").isFile)
        assertTrue("in-use folder should be kept", File(inUse, "0001").isFile)
    }

    @Test fun markUsedMovesAFolderToTheRecentEnd() {
        val folder = folder("devtest-recent", longAgo)
        ReaderPageCache.markUsed(folder)
        assertTrue(System.currentTimeMillis() - folder.lastModified() < 60_000)
    }
}
