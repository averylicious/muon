package dev.avery.muon

import androidx.compose.ui.unit.LayoutDirection
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageBackPeekTest {
    @Test fun backLeadsToTheArtistAnAlbumWasOpenedFrom() {
        assertEquals(LibraryPage.Artist("a"), libraryBackPage(LibraryPage.Album("x", fromArtist = "a"), fromSearch = false))
        assertEquals(LibraryPage.Artist("a"), libraryBackPage(LibraryPage.Album("x", fromArtist = "a"), fromSearch = true))
    }

    @Test fun otherPagesGoBackToTheTop() {
        assertEquals(LibraryPage.Top, libraryBackPage(LibraryPage.Album("x"), fromSearch = false))
        assertEquals(LibraryPage.Top, libraryBackPage(LibraryPage.Artist("a"), fromSearch = false))
        assertEquals(LibraryPage.Top, libraryBackPage(LibraryPage.Playlist("p"), fromSearch = false))
    }

    /** Back from a page opened from Search leaves the Library tab: there is no Library page to show underneath. */
    @Test fun aPageOpenedFromSearchHasNoLibraryParent() {
        assertNull(libraryBackPage(LibraryPage.Album("x"), fromSearch = true))
        assertNull(libraryBackPage(LibraryPage.Artist("a"), fromSearch = true))
        assertNull(libraryBackPage(LibraryPage.Top, fromSearch = false))
    }

    /** It still previews, as a card on its own; every other page has a parent, and the top has no Back at all. */
    @Test fun onlyAPageWithNoLibraryParentLeavesForSearch() {
        assertTrue(libraryBackLeavesForSearch(LibraryPage.Album("x"), fromSearch = true))
        assertTrue(libraryBackLeavesForSearch(LibraryPage.Artist("a"), fromSearch = true))
        assertTrue(libraryBackLeavesForSearch(LibraryPage.Playlist("p"), fromSearch = true))
        // An album opened from an artist's page goes back to that page first, wherever the artist came from.
        assertFalse(libraryBackLeavesForSearch(LibraryPage.Album("x", fromArtist = "a"), fromSearch = true))
        assertFalse(libraryBackLeavesForSearch(LibraryPage.Album("x"), fromSearch = false))
        assertFalse(libraryBackLeavesForSearch(LibraryPage.Top, fromSearch = true))
        assertFalse(libraryBackLeavesForSearch(LibraryPage.Top, fromSearch = false))
    }

    /** Up or down with the finger, decelerating, over half the height at most. */
    @Test fun theSurfaceFollowsTheFingerLessAndLess() {
        assertEquals(0f, backFollow(0f, 2000f), 0f)
        assertEquals(0.75f, backFollow(500f, 2000f), 1e-6f)
        assertEquals(-0.75f, backFollow(-500f, 2000f), 1e-6f)
        assertEquals(1f, backFollow(1000f, 2000f), 0f)
        assertEquals(1f, backFollow(5000f, 2000f), 0f)
        assertEquals(-1f, backFollow(-5000f, 2000f), 0f)
    }

    /** A button's Back reports no touch position, and a surface not yet measured has no height. */
    @Test fun aBackWithNoFingerFollowsNothing() {
        assertEquals(0f, backFollow(Float.NaN, 2000f), 0f)
        assertEquals(0f, backFollow(300f, 0f), 0f)
        assertEquals(0f, backFollow(300f, Float.NaN), 0f)
    }

    @Test fun belowTheTriggerThePageStaysStill() {
        for (progress in listOf(0f, 0.05f, 0.08f, 0.12f, 0.15f, 0.159f)) assertFalse("$progress", peekTarget(false, progress))
    }

    @Test fun atAndPastTheTriggerTheStepStarts() {
        for (progress in listOf(PAGE_BACK_TRIGGER, 0.25f, 0.5f, 1f)) assertTrue("$progress", peekTarget(false, progress))
    }

    /** Between the two thresholds the gesture keeps what it shows, whichever way it came, so it cannot chatter. */
    @Test fun betweenTheThresholdsNothingChanges() {
        for (progress in listOf(0.09f, 0.12f, 0.15f)) {
            assertTrue("$progress", peekTarget(true, progress))
            assertFalse("$progress", peekTarget(false, progress))
        }
    }

    @Test fun atAndUnderTheCancelThresholdTheStepGoesBack() {
        for (progress in listOf(PAGE_BACK_CANCEL, 0.05f, 0f)) assertFalse("$progress", peekTarget(true, progress))
    }

    @Test fun oddProgressIsSafe() {
        assertTrue(peekTarget(true, Float.NaN))
        assertFalse(peekTarget(false, Float.NaN))
        assertTrue(peekTarget(false, 1.5f))
        assertTrue(peekTarget(false, Float.POSITIVE_INFINITY))
        assertFalse(peekTarget(true, -0.2f))
        assertFalse(peekTarget(true, Float.NEGATIVE_INFINITY))
    }

    @Test fun theThresholdsLeaveAGap() {
        assertTrue(PAGE_BACK_CANCEL < PAGE_BACK_TRIGGER)
        assertEquals(0.16f, PAGE_BACK_TRIGGER, 0f)
        assertEquals(0.08f, PAGE_BACK_CANCEL, 0f)
    }

    /** The container's full slide is signed by direction; the step's share keeps that sign. */
    @Test fun theStepMovesAShareOfTheWidth() {
        assertEquals(82, peekShift(412, PAGE_BACK_LEAVE_SHIFT))
        assertEquals(-82, peekShift(-412, PAGE_BACK_LEAVE_SHIFT))
        assertEquals(49, peekShift(412, PAGE_BACK_ENTER_SHIFT))
        assertEquals(-49, peekShift(-412, PAGE_BACK_ENTER_SHIFT))
        assertEquals(0, peekShift(0, PAGE_BACK_LEAVE_SHIFT))
    }

    /** A page leaving for Search goes toward the layout's end, whichever edge the finger came from. */
    @Test fun aPageLeavingAloneGoesTowardTheEnd() {
        assertEquals(0f, peekAloneShift(0f, 400f, LayoutDirection.Ltr), 0f)
        assertEquals(40f, peekAloneShift(0.5f, 400f, LayoutDirection.Ltr), 1e-4f)
        assertEquals(80f, peekAloneShift(1f, 400f, LayoutDirection.Ltr), 1e-4f)
        assertEquals(-40f, peekAloneShift(0.5f, 400f, LayoutDirection.Rtl), 1e-4f)
        assertEquals(-80f, peekAloneShift(1f, 400f, LayoutDirection.Rtl), 1e-4f)
        // A spring's overshoot back past rest does not move the page the other way.
        assertEquals(0f, peekAloneShift(-0.1f, 400f, LayoutDirection.Ltr), 0f)
        assertEquals(80f, peekAloneShift(1.2f, 400f, LayoutDirection.Ltr), 1e-4f)
    }

    @Test fun aPageLeavingAloneIsSafeUnmeasured() {
        assertEquals(0f, peekAloneShift(Float.NaN, 400f, LayoutDirection.Ltr), 0f)
        assertEquals(0f, peekAloneShift(0.5f, 0f, LayoutDirection.Ltr), 0f)
        assertEquals(0f, peekAloneShift(0.5f, -10f, LayoutDirection.Rtl), 0f)
        assertEquals(0f, peekAloneShift(0.5f, Float.NaN, LayoutDirection.Ltr), 0f)
    }

    @Test fun aPageLeavingAloneFadesAway() {
        assertEquals(1f, peekAloneAlpha(0f), 0f)
        assertEquals(0.5f, peekAloneAlpha(0.5f), 1e-6f)
        assertEquals(0f, peekAloneAlpha(1f), 0f)
        assertEquals(1f, peekAloneAlpha(Float.NaN), 0f)
        assertEquals(1f, peekAloneAlpha(-0.2f), 0f)
        assertEquals(0f, peekAloneAlpha(1.3f), 0f)
    }

    /** A button or hardware Back completes with no progress: nothing is previewed, so the page's own transition plays. */
    @Test fun aBackWithNoProgressPreviewsNothing() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin()
        assertFalse(peek.active)
        assertFalse(peek.previewed)
        assertTrue(peek.owns(gesture))
        peek.commit()
        assertFalse(peek.active)
    }

    @Test fun aSettledPeekIsFullyPutBack() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin(alone = true)
        peek.aloneProgress.snapTo(0.7f)
        peek.step(backgroundScope, gesture, 0.5f, {}, {})
        assertTrue(peek.alone)
        assertTrue(peek.previewed)
        peek.reset()
        assertFalse(peek.active)
        assertFalse(peek.alone)
        assertFalse(peek.previewed)
        assertEquals(0f, peek.aloneProgress.value, 0f)
    }
}
