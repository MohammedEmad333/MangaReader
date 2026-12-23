package com.mangareader.app

import org.junit.Assert.assertEquals
import org.junit.Test

class BrowserSessionResultTest {
    @Test
    fun aMitigatedChallengeMeansTheSessionDoesNotWork() {
        assertEquals(BrowserSessionResult.STILL_BLOCKED, browserSessionResult(403, "challenge"))
        assertEquals(BrowserSessionResult.STILL_BLOCKED, browserSessionResult(503, "Challenge"))
    }

    @Test
    fun successAndErrorsThatAreNotChallengesReturnToTheSource() {
        assertEquals(BrowserSessionResult.USABLE, browserSessionResult(200, null))
        assertEquals(BrowserSessionResult.USABLE, browserSessionResult(403, null))
        assertEquals(BrowserSessionResult.USABLE, browserSessionResult(404, null))
    }
}
