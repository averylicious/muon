package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackTargetTest {
    @Test fun screensTakeBackInTheOrderTheyAreStackedIn() {
        // Everything open at once, peeled off one press at a time.
        assertEquals(BackTarget.PlayerView, backTarget(connected = true, overlayOpen = true,
            onLibraryTab = false, playlistOpen = true, playerViewShown = true))
        assertEquals(BackTarget.Player, backTarget(connected = true, overlayOpen = true,
            onLibraryTab = false, playlistOpen = true))
        assertEquals(BackTarget.Tab, backTarget(connected = true, overlayOpen = false,
            onLibraryTab = false, playlistOpen = true))
        assertEquals(BackTarget.Playlist, backTarget(connected = true, overlayOpen = false,
            onLibraryTab = true, playlistOpen = true))
    }

    @Test fun theLibraryItselfLeavesBackToTheSystem() {
        assertEquals(BackTarget.None, backTarget(connected = true, overlayOpen = false,
            onLibraryTab = true, playlistOpen = false))
        // Nothing is on screen to go back through until a server is connected.
        assertEquals(BackTarget.None, backTarget(connected = false, overlayOpen = true,
            onLibraryTab = false, playlistOpen = true, playerViewShown = true))
    }

    @Test fun aHeldGestureActsWhileThePlayerIsStillUnderIt() {
        assertTrue(playerGestureCommits(BackTarget.Player))
        // A view opened in the player while the finger was down: still the player's own stack,
        // so letting go returns to the cover rather than closing the player.
        assertTrue(playerGestureCommits(BackTarget.PlayerView))
    }

    @Test fun aHeldGestureWhosePlayerWentAwayNavigatesNothing() {
        // Closed by its own collapse button, or by the queue emptying, mid-gesture. Letting go
        // must not send the user back a tab or out of a playlist they never aimed at.
        assertFalse(playerGestureCommits(BackTarget.Tab))
        assertFalse(playerGestureCommits(BackTarget.Playlist))
        assertFalse(playerGestureCommits(BackTarget.None))
    }

    @Test fun aViewLeftSetUnderAClosedPlayerTakesNoBack() {
        assertEquals(BackTarget.Tab, backTarget(connected = true, overlayOpen = false,
            onLibraryTab = false, playlistOpen = false, playerViewShown = true))
    }
}
