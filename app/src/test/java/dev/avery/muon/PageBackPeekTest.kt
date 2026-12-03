package dev.avery.muon

import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.lerp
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
        for (progress in listOf(0f, 0.01f, 0.03f, 0.04f, 0.049f)) assertFalse("$progress", peekTarget(false, progress))
    }

    @Test fun atAndPastTheTriggerTheStepStarts() {
        for (progress in listOf(PAGE_BACK_TRIGGER, 0.1f, 0.5f, 1f)) assertTrue("$progress", peekTarget(false, progress))
    }

    /** Between the two thresholds the gesture keeps what it shows, whichever way it came, so it cannot chatter. */
    @Test fun betweenTheThresholdsNothingChanges() {
        for (progress in listOf(0.041f, 0.045f, 0.049f)) {
            assertTrue("$progress", peekTarget(true, progress))
            assertFalse("$progress", peekTarget(false, progress))
        }
    }

    @Test fun atAndUnderTheCancelThresholdTheStepGoesBack() {
        for (progress in listOf(PAGE_BACK_CANCEL, 0.02f, 0f)) assertFalse("$progress", peekTarget(true, progress))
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
        assertEquals(0.05f, PAGE_BACK_TRIGGER, 0f)
        assertEquals(0.04f, PAGE_BACK_CANCEL, 0f)
    }

    /** The container's full slide is signed by direction; the step's share keeps that sign. */
    @Test fun theStepMovesAShareOfTheWidth() {
        assertEquals(144, peekShift(412, PAGE_BACK_LEAVE_SHIFT))
        assertEquals(-144, peekShift(-412, PAGE_BACK_LEAVE_SHIFT))
        assertEquals(91, peekShift(412, PAGE_BACK_ENTER_SHIFT))
        assertEquals(-91, peekShift(-412, PAGE_BACK_ENTER_SHIFT))
        assertEquals(0, peekShift(0, PAGE_BACK_LEAVE_SHIFT))
    }

    /** A page leaving for Search goes toward the layout's end, whichever edge the finger came from. */
    @Test fun aPageLeavingAloneGoesTowardTheEnd() {
        assertEquals(0f, peekAloneShift(0f, 400f, LayoutDirection.Ltr), 0f)
        assertEquals(70f, peekAloneShift(0.5f, 400f, LayoutDirection.Ltr), 1e-4f)
        assertEquals(140f, peekAloneShift(1f, 400f, LayoutDirection.Ltr), 1e-4f)
        assertEquals(-70f, peekAloneShift(0.5f, 400f, LayoutDirection.Rtl), 1e-4f)
        assertEquals(-140f, peekAloneShift(1f, 400f, LayoutDirection.Rtl), 1e-4f)
        // A spring's overshoot back past rest does not move the page the other way.
        assertEquals(0f, peekAloneShift(-0.1f, 400f, LayoutDirection.Ltr), 0f)
        assertEquals(140f, peekAloneShift(1.2f, 400f, LayoutDirection.Ltr), 1e-4f)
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
        peek.commit(backgroundScope)
        assertFalse(peek.active)
    }

    @Test fun aSettledPeekIsFullyPutBack() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin(origin = "album", destination = "top", alone = true)
        peek.aloneProgress.snapTo(0.7f)
        peek.step(backgroundScope, gesture, 0.5f, {}, {})
        assertTrue(peek.alone)
        assertTrue(peek.previewed)
        peek.reset()
        assertFalse(peek.active)
        assertFalse(peek.alone)
        assertFalse(peek.previewed)
        assertEquals(0f, peek.aloneProgress.value, 0f)
        assertEquals(0f, peek.progress, 0f)
        assertEquals(0f, peek.held.value, 0f)
        assertNull(peek.origin)
        assertNull(peek.heldPage)
    }

    @Test fun theOriginCreepsTowardTheEndUpToTheTrigger() {
        assertEquals(0f, peekCreepShift(0f, 1000f, LayoutDirection.Ltr), 0f)
        assertEquals(15f, peekCreepShift(0.025f, 1000f, LayoutDirection.Ltr), 1e-4f)
        assertEquals(30f, peekCreepShift(PAGE_BACK_TRIGGER, 1000f, LayoutDirection.Ltr), 1e-4f)
        // Past the trigger, creep caps so the step launches smoothly without jumping back.
        assertEquals(30f, peekCreepShift(0.4f, 1000f, LayoutDirection.Ltr), 1e-4f)
        assertEquals(-15f, peekCreepShift(0.025f, 1000f, LayoutDirection.Rtl), 1e-4f)
        assertEquals(-30f, peekCreepShift(1f, 1000f, LayoutDirection.Rtl), 1e-4f)
        assertEquals(0f, peekCreepShift(Float.NaN, 1000f, LayoutDirection.Ltr), 0f)
        assertEquals(0f, peekCreepShift(0.03f, 0f, LayoutDirection.Ltr), 0f)
        assertEquals(0f, peekCreepShift(0.03f, Float.NaN, LayoutDirection.Ltr), 0f)
    }

    @Test fun theHeldDestinationWaitsAtNinetyPercentNearTheStartEdge() {
        assertEquals(1f, peekHeldAlpha(0f), 0f)
        assertEquals(0.95f, peekHeldAlpha(0.5f), 1e-5f)
        assertEquals(0.90f, peekHeldAlpha(1f), 1e-5f)
        assertEquals(1f, peekHeldAlpha(-0.1f), 0f)
        assertEquals(0.90f, peekHeldAlpha(1.2f), 1e-5f)
        assertEquals(1f, peekHeldAlpha(Float.NaN), 0f)

        assertEquals(0f, peekHeldShift(0f, 1000f, LayoutDirection.Ltr), 0f)
        assertEquals(-60f, peekHeldShift(1f, 1000f, LayoutDirection.Ltr), 1e-4f)
        assertEquals(60f, peekHeldShift(1f, 1000f, LayoutDirection.Rtl), 1e-4f)
        assertEquals(0f, peekHeldShift(-0.1f, 1000f, LayoutDirection.Ltr), 0f)
        assertEquals(-60f, peekHeldShift(1.2f, 1000f, LayoutDirection.Ltr), 1e-4f)
        assertEquals(0f, peekHeldShift(1f, 0f, LayoutDirection.Ltr), 0f)
        assertEquals(0f, peekHeldShift(1f, Float.NaN, LayoutDirection.Ltr), 0f)
    }

    @Test fun theHeldPoseDoesNotEaseBeforeTheTrigger() {
        for (progress in listOf(0f, 0.02f, PAGE_BACK_CANCEL, 0.045f, PAGE_BACK_TRIGGER)) {
            assertEquals("$progress", 0f, peekHeldPull(progress), 0f)
        }
    }

    /** Felt at once past the trigger, tapering toward the far edge, and never all the way to rest. */
    @Test fun pullingOnEasesTheHeldPoseLessAndLess() {
        assertEquals(0.6f, peekHeldPull(0.525f), 1e-5f)
        assertEquals(PAGE_BACK_HELD_PULL, peekHeldPull(1f), 1e-5f)
        assertTrue(PAGE_BACK_HELD_PULL < 1f)
        var last = 0f
        var lastGain = Float.MAX_VALUE
        for (i in 6..100) {
            val pull = peekHeldPull(i / 100f)
            val gain = pull - last
            assertTrue("${i / 100f}", gain > 0f)
            assertTrue("${i / 100f}", gain < lastGain + 1e-6f)
            last = pull
            lastGain = gain
        }
    }

    @Test fun oddProgressPullsSafely() {
        assertEquals(0f, peekHeldPull(Float.NaN), 0f)
        assertEquals(0f, peekHeldPull(-0.5f), 0f)
        assertEquals(0f, peekHeldPull(Float.NEGATIVE_INFINITY), 0f)
        assertEquals(PAGE_BACK_HELD_PULL, peekHeldPull(1.5f), 1e-5f)
        assertEquals(PAGE_BACK_HELD_PULL, peekHeldPull(Float.POSITIVE_INFINITY), 1e-5f)
    }

    @Test fun thePullEasesThePoseTowardRest() {
        assertEquals(1f, peekHeldPose(1f, 0f), 0f)
        assertEquals(0.4f, peekHeldPose(1f, 0.6f), 1e-6f)
        assertEquals(0.2f, peekHeldPose(0.5f, 0.6f), 1e-6f)
        assertEquals(0f, peekHeldPose(0f, 0.6f), 0f)
        assertEquals(0f, peekHeldPose(Float.NaN, 0.6f), 0f)
        assertEquals(1f, peekHeldPose(1f, Float.NaN), 0f)
        assertEquals(0f, peekHeldPose(1f, 1.5f), 0f)
        assertEquals(1f, peekHeldPose(1.2f, -0.3f), 0f)

        val pose = peekHeldPose(1f, peekHeldPull(0.525f))
        assertEquals(0.96f, peekHeldAlpha(pose), 1e-5f)
        assertEquals(-24f, peekHeldShift(pose, 1000f, LayoutDirection.Ltr), 1e-3f)
        assertEquals(24f, peekHeldShift(pose, 1000f, LayoutDirection.Rtl), 1e-3f)
        assertEquals(0f, peekHeldShift(pose, 0f, LayoutDirection.Ltr), 0f)
        assertEquals(0f, peekHeldShift(pose, Float.NaN, LayoutDirection.Rtl), 0f)
    }

    /**
     * On release the pull stays where the finger left it while [BackPeek.held] settles from 1 to 0, so the
     * destination starts from the pose on screen and only ever brightens and slides on toward rest.
     */
    @Test fun releasingAnywhereSettlesFromThePoseOnScreen() {
        for (release in listOf(PAGE_BACK_TRIGGER, 0.35f, 0.85f, 1f)) {
            val pull = peekHeldPull(release)
            var alpha = peekHeldAlpha(peekHeldPose(1f, pull))
            var shift = peekHeldShift(peekHeldPose(1f, pull), 1000f, LayoutDirection.Ltr)
            assertEquals("$release", lerp(1f, PAGE_BACK_HELD_ALPHA, 1f - pull), alpha, 1e-6f)
            for (i in 100 downTo 0) {
                val pose = peekHeldPose(i / 100f, pull)
                val nextAlpha = peekHeldAlpha(pose)
                val nextShift = peekHeldShift(pose, 1000f, LayoutDirection.Ltr)
                assertTrue("$release at ${i / 100f}", nextAlpha >= alpha - 1e-6f && nextAlpha - alpha <= (1f - PAGE_BACK_HELD_ALPHA) / 100f + 1e-4f)
                assertTrue("$release at ${i / 100f}", nextShift >= shift - 1e-4f && nextShift - shift <= PAGE_BACK_HELD_SHIFT * 10f + 1e-3f)
                alpha = nextAlpha
                shift = nextShift
            }
            assertEquals(1f, alpha, 0f)
            assertEquals(0f, shift, 0f)
        }
    }

    @Test fun preparedTransitionPreComposesAtRestOrZeroFractionOnly() {
        // At rest moving to a new page: compose at fraction 0 first so layout does not eat the slide.
        assertEquals(PreparedStep.SeekThenAnimate, preparedTransitionStep("album", "album", 0f, "top"))
        // Interrupted after seekTo(0f, target) set targetState but before animation advanced: still prepare.
        assertEquals(PreparedStep.SeekThenAnimate, preparedTransitionStep("album", "top", 0f, "top"))
        // Cancelled back to origin while still at fraction 0: snap cleanly without a phantom reverse.
        assertEquals(PreparedStep.Snap, preparedTransitionStep("album", "top", 0f, "album"))
        // Mid-flight: animate directly to continue or reverse with velocity.
        assertEquals(PreparedStep.Animate, preparedTransitionStep("album", "top", 0.4f, "top"))
        assertEquals(PreparedStep.Animate, preparedTransitionStep("album", "top", 0.4f, "album"))
        // Already settled on the desired page: animateTo is a no-op.
        assertEquals(PreparedStep.Animate, preparedTransitionStep("top", "top", 0f, "top"))
    }
}
