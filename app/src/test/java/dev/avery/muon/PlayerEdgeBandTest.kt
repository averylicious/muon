package dev.avery.muon

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlayerEdgeBandTest {
    @Test fun aRestingOrClosedPlayerHasNoBand() {
        assertNull(playerEdgeBand(dropped = 0f, open = 1f, width = 1080f, band = 200f, under = 80f, capsule = null))
        assertNull(playerEdgeBand(dropped = 2000f, open = 0f, width = 1080f, band = 200f, under = 80f, capsule = null))
    }

    @Test fun theBandSitsAboveTheEdgeAndReachesBehindTheCorners() {
        assertEquals(EdgeBand(0f, 1080f, 600f, 880f),
            playerEdgeBand(dropped = 800f, open = 0.6f, width = 1080f, band = 200f, under = 80f, capsule = null))
    }

    @Test fun itShortensToNothingAsThePlayerCloses() {
        val band = playerEdgeBand(dropped = 1800f, open = PLAYER_EDGE_BAND_GROWS / 2f, width = 1080f, band = 200f,
            under = 80f, capsule = null)!!
        assertEquals(1700f, band.top, 1e-3f)
    }

    @Test fun itGrowsFromTheFloatingMiniPlayersWidth() {
        val capsule = Rect(40f, 1900f, 1040f, 2060f)
        val closing = playerEdgeBand(dropped = 1800f, open = 0.1f, width = 1080f, band = 200f, under = 80f, capsule = capsule)!!
        assertEquals(36f, closing.left, 1e-3f)
        assertEquals(1044f, closing.right, 1e-3f)
        val open = playerEdgeBand(dropped = 100f, open = 1f, width = 1080f, band = 200f, under = 80f, capsule = capsule)!!
        assertEquals(0f, open.left, 0f)
        assertEquals(1080f, open.right, 0f)
    }

    @Test fun itReachesPastThePanelsSidesToFadeOut() {
        val capsule = Rect(40f, 1900f, 1040f, 2060f)
        val band = playerEdgeBand(dropped = 1800f, open = 0.1f, width = 1080f, band = 200f, under = 80f,
            capsule = capsule, sideFade = 60f)!!
        assertEquals(-24f, band.left, 1e-3f)
        assertEquals(1104f, band.right, 1e-3f)
    }
}
