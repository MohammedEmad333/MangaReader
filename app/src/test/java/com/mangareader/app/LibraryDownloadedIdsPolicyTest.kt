package com.mangareader.app

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryDownloadedIdsPolicyTest {

    @Test
    fun downloadBadgesRequestVerifiedIdsEvenWhenTheFilterIsOff() {
        assertTrue(shouldLoadLibraryDownloadedIds(
            badgeDownloaded = true,
            filterDownloaded = FilterState.OFF,
        ))
    }

    @Test
    fun disablingBadgesAvoidsTheScanUnlessTheDownloadedFilterNeedsIt() {
        assertFalse(shouldLoadLibraryDownloadedIds(
            badgeDownloaded = false,
            filterDownloaded = FilterState.OFF,
        ))
        assertTrue(shouldLoadLibraryDownloadedIds(
            badgeDownloaded = false,
            filterDownloaded = FilterState.INCLUDE,
        ))
    }

    @Test
    fun unfilteredLibraryCanArrangeBeforeDownloadVerificationFinishes() {
        assertTrue(canArrangeLibraryGroups(
            filterDownloaded = FilterState.OFF,
            downloadedIdsReady = false,
        ))
    }

    @Test
    fun downloadedFiltersWaitForVerifiedIds() {
        assertFalse(canArrangeLibraryGroups(
            filterDownloaded = FilterState.INCLUDE,
            downloadedIdsReady = false,
        ))
        assertFalse(canArrangeLibraryGroups(
            filterDownloaded = FilterState.EXCLUDE,
            downloadedIdsReady = false,
        ))
    }

    @Test
    fun downloadedFiltersCanArrangeAfterVerification() {
        assertTrue(canArrangeLibraryGroups(
            filterDownloaded = FilterState.INCLUDE,
            downloadedIdsReady = true,
        ))
        assertTrue(canArrangeLibraryGroups(
            filterDownloaded = FilterState.EXCLUDE,
            downloadedIdsReady = true,
        ))
    }
}
