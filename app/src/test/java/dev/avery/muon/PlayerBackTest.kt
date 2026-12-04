package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerBackTest {
    @Test fun anOpenPlayerIsPulledAShareOfTheWayClosed() {
        assertEquals(0f, playerBackPulled(0f, 0f, pull = 0.25f), 0f)
        assertEquals(0.25f, playerBackPulled(0f, 1f, pull = 0.25f), 1e-6f)
    }

    /** A short swipe moves twice its share, not most of the way. */
    @Test fun thePullEasesOut() {
        assertEquals(0.0475f, playerBackPulled(0f, 0.1f, pull = 0.25f), 1e-6f)
        assertEquals(0.1875f, playerBackPulled(0f, 0.5f, pull = 0.25f), 1e-6f)
    }

    @Test fun halfAGestureFinishesAViewsChangeBack() {
        assertEquals(0f, playerViewBackFraction(0f), 0f)
        assertEquals(0.75f, playerViewBackFraction(PLAYER_VIEW_BACK_REACH / 2f), 1e-6f)
        assertEquals(1f, playerViewBackFraction(PLAYER_VIEW_BACK_REACH), 0f)
        assertEquals(1f, playerViewBackFraction(1f), 0f)
    }

    @Test fun aCoverKeepsTheSongRowsProportionUpToItsCorner() {
        assertEquals(12f, coverCorner(52f, largest = 24f), 1e-6f)
        assertEquals(24f, coverCorner(104f, largest = 24f), 1e-6f)
        assertEquals(24f, coverCorner(360f, largest = 24f), 0f)
        assertEquals(0f, coverCorner(0f, largest = 24f), 0f)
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
