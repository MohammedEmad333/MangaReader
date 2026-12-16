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
 * The reader page-cache prune against a real Android filesystem: folder
 * mtimes, recursive deletion through tombstones, and the lease guard. The
 * size budget and races are covered on the JVM by ReaderPageCachePruneTest
 * and ReaderPageCacheLifecycleTest.
 *
 * Assertions are on the folders left behind, not on counts: App also prunes
 * in the background while the instrumentation process runs, under the same
 * policy.
 */
@RunWith(AndroidJUnit4::class)
class ReaderPageCacheDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext
    private val root get() = ReaderPageCache.root(context)
    private val names = listOf("devtest-expired", "devtest-recent", "devtest-in-use", "devtest-released")
    private val longAgo get() = System.currentTimeMillis() - ReaderPageCache.MAX_AGE_MS - 24L * 60 * 60 * 1000

    private fun folder(name: String, stamp: Long): File =
        File(root, name).apply {
            mkdirs()
            File(this, "0000").writeBytes(ByteArray(64) { 1 })
            File(this, "nested").mkdirs()
            File(this, "nested/0001").writeBytes(ByteArray(64) { 2 })
            walkBottomUp().forEach { assertTrue(it.setLastModified(stamp)) }
        }

    @After fun cleanUp() {
        names.forEach { File(root, it).deleteRecursively() }
    }

    @Test fun expiredFoldersGoWhileRecentAndLeasedFoldersStay() {
        val expired = folder("devtest-expired", longAgo)
        val recent = folder("devtest-recent", System.currentTimeMillis())
        val inUse = folder("devtest-in-use", longAgo)
        val lease = ReaderPageCache.acquire("devtest-in-use")
        try {
            ReaderPageCache.pruneNow(context)

            assertFalse("expired folder should be removed", expired.exists())
            assertTrue("recent folder should be kept", File(recent, "0000").isFile)
            assertTrue("leased folder should be kept", File(inUse, "nested/0001").isFile)
            assertFalse("no tombstones left", root.list()!!.any { it.startsWith(ReaderPageCacheStore.TOMBSTONE_PREFIX) })
        } finally {
            lease.close()
        }
    }

    @Test fun aReleasedFolderIsStampedAsJustUsedAndKept() {
        val released = folder("devtest-released", longAgo)
        ReaderPageCache.acquire("devtest-released").close()
        ReaderPageCache.pruneNow(context)
        assertTrue("read moments ago: not expired", File(released, "0000").isFile)
        assertTrue(System.currentTimeMillis() - released.lastModified() < 60_000)
    }

    @Test fun clearKeepsOnlyLeasedFolders() {
        // A private root: deviceTest shares the app's id, so never wipe the
        // real page cache of an installed build.
        val privateRoot = File(context.cacheDir, "devtest-page-cache-clear").apply { deleteRecursively(); mkdirs() }
        try {
            val leased = File(privateRoot, "devtest-in-use").apply { mkdirs(); File(this, "0000").writeBytes(ByteArray(8)) }
            val other = File(privateRoot, "devtest-other").apply { mkdirs(); File(this, "0000").writeBytes(ByteArray(8)) }
            val store = ReaderPageCacheStore(
                privateRoot, ReaderPageCache.leases, ReaderPageCache.MAX_BYTES, ReaderPageCache.MAX_AGE_MS, { _, _ -> },
            )
            val lease = ReaderPageCache.acquire("devtest-in-use")
            try {
                store.clearUnleased()
                assertTrue(File(leased, "0000").isFile)
                assertFalse(other.exists())
            } finally {
                lease.close()
            }
        } finally {
            privateRoot.deleteRecursively()
        }
    }
}
