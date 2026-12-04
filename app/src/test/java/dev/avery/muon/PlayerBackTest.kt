package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerBackTest {
    @Test fun anOpenPlayerIsPulledAShareOfTheWayClosed() {
        assertEquals(0f, playerBackPulled(0f, 0f, pull = 0.25f), 0f)
        assertEquals(0.25f, playerBackPulled(0f, 1f, pull = 0.25f), 1e-6f)
    }

    /** A few pixels of swipe move the player a few pixels, not most of the way. */
    @Test fun thePullFollowsTheGestureOneToOne() {
        assertEquals(0.025f, playerBackPulled(0f, 0.1f, pull = 0.25f), 1e-6f)
        assertEquals(0.125f, playerBackPulled(0f, 0.5f, pull = 0.25f), 1e-6f)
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
