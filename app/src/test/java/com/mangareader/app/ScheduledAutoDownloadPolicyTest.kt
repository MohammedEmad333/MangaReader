package com.mangareader.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduledAutoDownloadPolicyTest {
    private val one = Chapter("/1", "Chapter 1")
    private val two = Chapter("/2", "Chapter 2")
    private val three = Chapter("/3", "Chapter 3")
    private val four = Chapter("/4", "Chapter 4")

    @Test fun firstSuccessfulObservationAndNewOptInNeverBackfill() {
        assertNull(planAutoDownloadDiscovery(null, "first", listOf(Chapter("", "bad")), 3))
        val first = planAutoDownloadDiscovery(null, "first", listOf(one, two), 3)!!
        assertTrue(first.candidates.isEmpty())
        assertTrue(planAutoDownloadDiscovery(first.checkpoint, "second", listOf(one, two, three), 3)!!.candidates.isEmpty())
    }

    @Test fun appliesNewestCapOnceAndDoesNotReplayOverCapChapters() {
        val prior = AutoDownloadCheckpoint("token", setOf(one))
        val result = planAutoDownloadDiscovery(prior, "token", listOf(one, two, three, four), 2)!!
        assertEquals(listOf(three, four), result.candidates)
        assertTrue(planAutoDownloadDiscovery(result.checkpoint, "token", listOf(one, two, three, four), 0)!!.candidates.isEmpty())
    }

    @Test fun renamedUrlsAndReappearingIdsDoNotRecreateCancelledWork() {
        val prior = AutoDownloadCheckpoint("token", setOf(one, two))
        val rewritten = Chapter("/new-url", " CHAPTER   1 ")
        val first = planAutoDownloadDiscovery(prior, "token", listOf(rewritten, three, three), 0)!!
        assertEquals(listOf(three), first.candidates)
        val second = planAutoDownloadDiscovery(first.checkpoint, "token", listOf(one, two, three), 0)!!
        assertTrue(second.candidates.isEmpty())
    }

    @Test fun checkpointRoundTripsAndDownloadMetadataRemainsBackwardCompatible() {
        val checkpoint = AutoDownloadCheckpoint("token", setOf(one, two))
        assertEquals(checkpoint, AutoDownloadCheckpoint.fromJson(checkpoint.toJson()))
        val item = DownloadItem("source", "/1", "Chapter 1", "Series", saveAsCbz = true, scheduledToken = "token")
        assertEquals(item, DownloadItem.fromJson(item.toJson()))
        assertFalse(DownloadItem.fromJson(item.toJson().apply { remove("scheduledToken") }).isScheduledAutoDownload())
        val explicitRetry = DownloadQueueFailures.retry(emptyList(), listOf(FailedDownload(item, "Offline")), setOf(item.chapterId))
        assertFalse(explicitRetry.items.single().isScheduledAutoDownload())
        assertTrue(explicitRetry.items.single().saveAsCbz)
    }
}
