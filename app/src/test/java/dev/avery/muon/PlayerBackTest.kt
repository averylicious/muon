package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerBackTest {
    @Test fun anOpenPlayerIsPulledAShareOfTheWayClosed() {
        assertEquals(0f, playerBackPulled(0f, 0f, pull = 0.25f), 0f)
        assertEquals(0.25f, playerBackPulled(0f, 1f, pull = 0.25f), 1e-6f)
    }

    @Test fun theFingerPullsFartherAsItGoes() {
        val steps = (0..10).map { playerBackPulled(0f, it / 10f, pull = 0.25f) }
        assertTrue(steps.zipWithNext().all { (a, b) -> b >= a })
    }

    /** A player still opening is held where it is, and the pull covers only what is left of the way. */
    @Test fun aGestureStartsFromWhereverTheSheetWas() {
        assertEquals(0.4f, playerBackPulled(0.4f, 0f, pull = 0.25f), 1e-6f)
        assertEquals(0.55f, playerBackPulled(0.4f, 1f, pull = 0.25f), 1e-6f)
    }

    @Test fun progressOutsideTheGestureIsClamped() {
        assertEquals(playerBackPulled(0f, 1f, pull = 0.25f), playerBackPulled(0f, 3f, pull = 0.25f), 0f)
        assertEquals(0f, playerBackPulled(0f, -1f, pull = 0.25f), 0f)
    }
}
