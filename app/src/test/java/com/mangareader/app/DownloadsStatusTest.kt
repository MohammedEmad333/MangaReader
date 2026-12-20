package com.mangareader.app

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DownloadsStatusTest {
    @Test fun healthyStorageHasNoBanner() {
        assertNull(downloadsStatusMessage(DownloadsLoadState(complete = true)))
    }

    @Test fun unverifiedRecordsUseOneSentenceWithCorrectPlural() {
        assertEquals(
            "1 saved chapter record needs verification.",
            downloadsStatusMessage(DownloadsLoadState(unverifiedRecords = 1)),
        )
        assertEquals(
            "21 saved chapter records need verification.",
            downloadsStatusMessage(DownloadsLoadState(unverifiedRecords = 21)),
        )
    }

    @Test fun bannerReportsStorageAccessAndOtherErrors() {
        assertEquals(
            "The selected folder needs storage access.",
            downloadsStatusMessage(DownloadsLoadState(storageUnavailable = true)),
        )
        assertEquals(
            "Storage access is limited; 21 saved chapter records need verification.",
            downloadsStatusMessage(DownloadsLoadState(storageUnavailable = true, unverifiedRecords = 21)),
        )
        val error = "Older folders could not be checked. Verified chapters remain available."
        assertEquals(error, downloadsStatusMessage(DownloadsLoadState(error = error)))
        assertEquals(
            "Storage check interrupted; 21 saved chapter records need verification.",
            downloadsStatusMessage(DownloadsLoadState(error = error, unverifiedRecords = 21)),
        )
    }
}
