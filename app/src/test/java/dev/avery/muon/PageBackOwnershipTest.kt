package dev.avery.muon

import androidx.compose.runtime.MonotonicFrameClock
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

/** A frame every 16 ms of virtual time, so the peek's Compose animations run as they would on screen. */
private class TestFrames : MonotonicFrameClock {
    private var nanos = 0L
    override suspend fun <R> withFrameNanos(onFrame: (Long) -> R): R {
        delay(16)
        nanos += 16_000_000L
        return onFrame(nanos)
    }
}

private fun TestScope.ui(): CoroutineScope = backgroundScope + TestFrames()

/** Long enough for any of the peek's springs to come to rest. */
@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
private fun TestScope.settle() {
    advanceTimeBy(5_000)
    runCurrent()
}

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PageBackOwnershipTest {
    @Test fun anEmptyProgressSecondBackCancelsTheOldPageRestore() = runTest {
        val peek = BackPeek()
        val finishSpring = CompletableDeferred<Unit>()
        var page = "album"
        val first = peek.begin()
        peek.step(ui(), first, 0.3f, {}, {})
        peek.cancelGesture(ui(), first) { finishSpring.await(); page = "album" }
        runCurrent() // The first cancelled gesture is waiting for its spring to finish.
        val second = peek.begin()
        page = "library" // Normal/hardware Back commits without a progress event.
        finishSpring.complete(Unit)
        runCurrent()
        assertEquals("library", page)
        assertFalse(peek.owns(first))
        assertTrue(peek.owns(second))
    }

    @Test fun anObsoleteCancellationCannotScheduleCleanupForANewerGesture() = runTest {
        val peek = BackPeek()
        val first = peek.begin()
        peek.step(backgroundScope, first, 0.02f, {}, {})
        val second = peek.begin()
        var restored = false
        // The old handler's catch may be delivered after the new handler starts.
        peek.cancelGesture(backgroundScope, first) { restored = true }
        runCurrent()
        assertFalse(restored)
        assertTrue(peek.active)
        assertTrue(peek.owns(second))
    }

    @Test fun logicalNavigationCancelsEvenAQueuedRestore() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin()
        peek.step(backgroundScope, gesture, 0.02f, {}, {})
        var destination = "artist"
        peek.cancelGesture(ui(), gesture) { destination = "album" }
        peek.interrupt() // The logical page effect changes the transition destination.
        runCurrent()
        assertEquals("artist", destination)
        assertFalse(peek.owns(gesture))
    }

    /** A logical navigation under a held gesture takes the page; the gesture's later events change nothing. */
    @Test fun aGestureOverTakenByNavigationStaysAway() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin()
        peek.step(backgroundScope, gesture, 0.02f, {}, {})
        peek.interrupt()
        peek.reset()
        var moved = 0
        peek.step(backgroundScope, gesture, 0.5f, { moved++ }, { moved++ })
        runCurrent()
        assertFalse(peek.active)
        assertFalse(peek.previewed)
        assertEquals(0, moved)
    }

    /** Shared pictures go off with the first event, before any step can start. */
    @Test fun theFirstEventActivatesWithoutMovingAnything() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin()
        val moves = mutableListOf<String>()
        peek.step(backgroundScope, gesture, 0f, { moves += "destination" }, { moves += "origin" })
        runCurrent()
        assertTrue(peek.active)
        assertFalse(peek.previewed)
        assertEquals(emptyList<String>(), moves)
    }

    @Test fun crossingTheTriggerPlaysTheStepOnce() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin()
        val moves = mutableListOf<String>()
        val toDestination: suspend () -> Unit = { moves += "destination" }
        val toOrigin: suspend () -> Unit = { moves += "origin" }
        // Slow or fast, the step starts once and is never restarted while the finger moves on, or rests in the gap.
        for (progress in listOf(0.01f, 0.03f, 0.049f, 0.05f, 0.2f, 0.045f, 0.041f, 0.049f, 0.6f, 1f)) {
            peek.step(backgroundScope, gesture, progress, toDestination, toOrigin)
            runCurrent()
        }
        assertEquals(listOf("destination"), moves)
        assertTrue(peek.previewed)
    }

    @Test fun drawingBackUnderTheCancelThresholdPlaysTheStepBack() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin()
        val moves = mutableListOf<String>()
        val toDestination: suspend () -> Unit = { moves += "destination" }
        val toOrigin: suspend () -> Unit = { moves += "origin" }
        for (progress in listOf(0.3f, 0.045f, 0.04f, 0.02f, 0.045f, 0.05f)) {
            peek.step(backgroundScope, gesture, progress, toDestination, toOrigin)
            runCurrent()
        }
        assertEquals(listOf("destination", "origin", "destination"), moves)
        assertTrue(peek.previewed)
        assertTrue(peek.active)
    }

    /** Each crossing replaces the step still running, so only the latest direction ever finishes. */
    @Test fun rapidCrossingsCancelTheStaleSteps() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin()
        val cancelled = mutableListOf<String>()
        val finished = mutableListOf<String>()
        val last = CompletableDeferred<Unit>()
        fun move(name: String, hold: suspend () -> Unit): suspend () -> Unit = {
            try { hold(); finished += name } catch (e: kotlinx.coroutines.CancellationException) { cancelled += name; throw e }
        }
        peek.step(backgroundScope, gesture, 0.2f, move("destination 1") { awaitCancellation() }, {})
        runCurrent()
        peek.step(backgroundScope, gesture, 0.02f, {}, move("origin") { awaitCancellation() })
        runCurrent()
        peek.step(backgroundScope, gesture, 0.4f, move("destination 2") { last.await() }, {})
        runCurrent()
        last.complete(Unit)
        runCurrent()
        assertEquals(listOf("destination 1", "origin"), cancelled)
        assertEquals(listOf("destination 2"), finished)
    }

    /**
     * A tiny swipe that never reached the trigger drifts its page back smoothly rather than snapping, and is
     * then put away.
     */
    @Test fun cancellingUnderTheTriggerResetsThePeek() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin(origin = "album", destination = "artist")
        peek.step(backgroundScope, gesture, 0.03f, {}, {})
        assertTrue(peek.active)
        assertEquals(0.03f, peek.progress, 0f)
        var restored = 0
        peek.cancelGesture(ui(), gesture) { restored++ }
        runCurrent()
        assertEquals(1, restored)
        advanceTimeBy(40)
        runCurrent()
        assertTrue(peek.progress > 0f && peek.progress < 0.03f)
        assertTrue(peek.active)
        settle()
        assertEquals(0f, peek.progress, 0f)
        assertFalse(peek.active)
        assertFalse(peek.previewed)
    }

    @Test fun cancellingAfterTheTriggerBringsTheOriginBackFirst() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin()
        val destinationReached = CompletableDeferred<Unit>()
        var destinationCancelled = false
        peek.step(backgroundScope, gesture, 0.3f, {
            try { destinationReached.await() } catch (e: kotlinx.coroutines.CancellationException) { destinationCancelled = true; throw e }
        }, {})
        runCurrent()
        val originBack = CompletableDeferred<Unit>()
        peek.cancelGesture(ui(), gesture) { originBack.await() }
        runCurrent()
        assertTrue(destinationCancelled)
        assertFalse(peek.previewed)
        // Still settling: shared pictures stay off until the origin is back in place.
        assertTrue(peek.active)
        originBack.complete(Unit)
        settle()
        assertFalse(peek.active)
        assertEquals(0f, peek.held.value, 0f)
    }

    /** A Back with no events, cancelled, has nothing to put back. */
    @Test fun cancellingWithoutProgressDoesNothing() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin()
        var restored = 0
        peek.cancelGesture(backgroundScope, gesture) { restored++ }
        runCurrent()
        assertEquals(0, restored)
        assertFalse(peek.active)
    }

    /** Released under the trigger: put away, so the button's ordinary transition (shared pictures and all) plays. */
    @Test fun committingWithoutAStepPutsThePeekAway() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin(alone = true)
        peek.step(backgroundScope, gesture, 0.03f, {}, {})
        assertTrue(peek.active)
        peek.commit(backgroundScope)
        assertFalse(peek.active)
        assertFalse(peek.alone)
        assertEquals(0f, peek.progress, 0f)
    }

    /**
     * Released after the trigger: the step keeps running past the page effect's interrupt, so the effect's
     * own transition to the same page carries on from it, and the page stays flat until the effect resets it.
     */
    @Test fun committingAfterTheStepLeavesItRunning() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin(alone = true)
        val reached = CompletableDeferred<Unit>()
        var arrived = false
        peek.step(backgroundScope, gesture, 0.4f, { reached.await(); arrived = true }, {})
        runCurrent()
        peek.commit(backgroundScope)
        assertTrue(peek.active)
        assertTrue(peek.alone)
        // Nothing comes in for Search, so there is no held pose to settle.
        assertEquals(0f, peek.held.value, 0f)
        peek.interrupt() // The page effect, after the logical navigation.
        reached.complete(Unit)
        runCurrent()
        assertTrue(arrived)
        assertTrue(peek.active)
        peek.reset()
        assertFalse(peek.active)
    }

    /** A second Back over a preview still settling is not put away under it, which would make the page jump. */
    @Test fun committingOverASettlingPreviewKeepsItGoing() = runTest {
        val peek = BackPeek()
        val first = peek.begin()
        peek.step(ui(), first, 0.3f, {}, {})
        runCurrent()
        peek.cancelGesture(ui(), first) { awaitCancellation() }
        runCurrent()
        val second = peek.begin()
        assertTrue(peek.owns(second))
        assertFalse(peek.previewed)
        peek.commit(ui())
        assertTrue(peek.active)
    }

    /** Released while the step back to the origin is still running: it is left for the page effect to take over. */
    @Test fun committingWhileSteppingBackKeepsThePreview() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin()
        peek.step(backgroundScope, gesture, 0.3f, {}, {})
        runCurrent()
        peek.step(backgroundScope, gesture, 0.02f, {}, { awaitCancellation() })
        runCurrent()
        assertFalse(peek.previewed)
        peek.commit(ui())
        assertTrue(peek.active)
    }

    @Test fun theGestureTracksItsProgress() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin()
        peek.step(backgroundScope, gesture, 0.03f, {}, {})
        assertEquals(0.03f, peek.progress, 0f)
        peek.step(backgroundScope, gesture, Float.NaN, {}, {})
        assertEquals(0.03f, peek.progress, 0f)
        peek.step(backgroundScope, gesture, 1.5f, {}, {})
        assertEquals(1f, peek.progress, 0f)
        // A gesture that has lost ownership moves nothing.
        peek.interrupt()
        peek.step(backgroundScope, gesture, 0.2f, {}, {})
        assertEquals(1f, peek.progress, 0f)
    }

    /** The destination arrives already in its held pose, rather than arriving and then jumping into it. */
    @Test fun crossingTheTriggerHoldsTheDestinationBeforeItMoves() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin(origin = "album", destination = "artist")
        var heldWhenMoved = -1f
        peek.step(backgroundScope, gesture, 0.3f, { heldWhenMoved = peek.held.value }, {})
        runCurrent()
        assertEquals(1f, heldWhenMoved, 0f)
        assertEquals("artist", peek.heldPage)
        assertEquals("album", peek.origin)
        // Drawn back: the destination fades out in its held pose; it is cleared once put away.
        peek.step(backgroundScope, gesture, 0.02f, {}, {})
        runCurrent()
        assertEquals(1f, peek.held.value, 0f)
        peek.reset()
        assertEquals(0f, peek.held.value, 0f)
        assertNull(peek.heldPage)
        assertNull(peek.origin)
    }

    @Test fun aPageLeavingAloneHasNoHeldPose() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin(origin = "album", alone = true)
        peek.step(backgroundScope, gesture, 0.3f, {}, {})
        runCurrent()
        assertEquals(0f, peek.held.value, 0f)
        assertNull(peek.heldPage)
    }

    /**
     * Let go over the held destination: the commit returns at once, the page effect for the landing runs
     * its transition, and the gesture is put away only once the held pose has settled, never snapped.
     */
    @Test fun theLandingWaitsForTheHeldPoseToSettle() = runTest {
        val peek = BackPeek()
        val ui = ui()
        val gesture = peek.begin(origin = "album", destination = "artist")
        peek.step(ui, gesture, 0.4f, {}, {})
        runCurrent()
        peek.commit(ui)
        var shown = "album"
        val effect = backgroundScope.launch { peek.navigate("artist") { shown = "artist" } }
        runCurrent()
        assertEquals("artist", shown)
        advanceTimeBy(48)
        runCurrent()
        assertTrue("${peek.held.value}", peek.held.value > 0.05f && peek.held.value < 1f)
        assertTrue(peek.active)
        assertEquals("artist", peek.heldPage)
        assertTrue(effect.isActive)
        settle()
        assertTrue(peek.held.value <= 0f)
        assertFalse(peek.active)
        assertNull(peek.heldPage)
        assertTrue(effect.isCompleted)
    }

    /** A new navigation while the held pose settles puts the gesture away before its own transition starts. */
    @Test fun aNewNavigationCutsTheSettleShortAtOnce() = runTest {
        val peek = BackPeek()
        val ui = ui()
        val gesture = peek.begin(origin = "album", destination = "artist")
        peek.step(ui, gesture, 0.4f, {}, {})
        runCurrent()
        peek.commit(ui)
        val landing = backgroundScope.launch { peek.navigate("artist") {} }
        advanceTimeBy(48)
        runCurrent()
        assertTrue(peek.held.isRunning)
        // The page effect restarts for the new page, as LaunchedEffect does.
        landing.cancel()
        var activeWhenMoved: Boolean? = null
        var heldWhenMoved = -1f
        backgroundScope.launch {
            peek.navigate("another album") { activeWhenMoved = peek.active; heldWhenMoved = peek.held.value }
        }
        runCurrent()
        assertEquals(false, activeWhenMoved)
        assertEquals(0f, heldWhenMoved, 0f)
        assertNull(peek.heldPage)
        assertFalse(peek.held.isRunning)
    }

    /** Arriving back at the same page by another route is a new navigation too, once the landing has been taken. */
    @Test fun theLandingIsTakenOnce() = runTest {
        val peek = BackPeek()
        val ui = ui()
        val gesture = peek.begin(origin = "album", destination = "artist")
        peek.step(ui, gesture, 0.4f, {}, {})
        runCurrent()
        peek.commit(ui)
        val landing = backgroundScope.launch { peek.navigate("artist") {} }
        advanceTimeBy(48)
        runCurrent()
        landing.cancel()
        var activeWhenMoved: Boolean? = null
        backgroundScope.launch { peek.navigate("artist") { activeWhenMoved = peek.active } }
        runCurrent()
        assertEquals(false, activeWhenMoved)
    }

    /** A gesture that starts over a page still settling is not put away under the finger when the settle ends. */
    @Test fun aNewGestureOutlastsTheSettleBeneathIt() = runTest {
        val peek = BackPeek()
        val ui = ui()
        val first = peek.begin(origin = "album", destination = "artist")
        peek.step(ui, first, 0.4f, {}, {})
        runCurrent()
        peek.commit(ui)
        backgroundScope.launch { peek.navigate("artist") {} }
        advanceTimeBy(48)
        runCurrent()
        val second = peek.begin(origin = "artist", destination = "top")
        peek.step(ui, second, 0.02f, {}, {})
        settle()
        assertTrue(peek.owns(second))
        assertTrue(peek.active)
        assertEquals(0.02f, peek.progress, 0f)
        assertEquals("artist", peek.origin)
        assertTrue(peek.held.value <= 0f)
    }

    /** Past the trigger the held pose follows the finger both ways, back to its poised spot at the trigger. */
    @Test fun theHeldPoseFollowsTheFingerBothWays() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin(origin = "album", destination = "artist")
        peek.step(backgroundScope, gesture, PAGE_BACK_TRIGGER, {}, {})
        runCurrent()
        assertEquals(0f, peek.pull, 0f)
        var last = 0f
        for (progress in listOf(0.2f, 0.35f, 0.85f, 1f)) {
            peek.step(backgroundScope, gesture, progress, {}, {})
            assertEquals("$progress", peekHeldPull(progress), peek.pull, 0f)
            assertTrue("$progress", peek.pull > last)
            last = peek.pull
        }
        for (progress in listOf(0.6f, 0.2f, 0.045f)) {
            peek.step(backgroundScope, gesture, progress, {}, {})
            assertTrue("$progress", peek.pull < last)
            last = peek.pull
        }
        assertEquals(0f, peek.pull, 0f)
        peek.step(backgroundScope, gesture, Float.NaN, {}, {})
        assertEquals(0f, peek.pull, 0f)
        assertEquals(1f, peek.held.value, 0f)
    }

    /** Let go anywhere: the pull keeps still while the held pose settles, so the page never jumps back. */
    @Test fun releasingSettlesFromThePoseOnScreen() = runTest {
        for (release in listOf(PAGE_BACK_TRIGGER, 0.35f, 0.85f, 1f)) {
            val peek = BackPeek()
            val ui = ui()
            val gesture = peek.begin(origin = "album", destination = "artist")
            peek.step(ui, gesture, PAGE_BACK_TRIGGER, {}, {})
            runCurrent()
            peek.step(ui, gesture, release, {}, {})
            val pull = peekHeldPull(release)
            var pose = peekHeldPose(peek.held.value, peek.pull)
            assertEquals("$release", 1f - pull, pose, 1e-6f)
            peek.commit(ui)
            backgroundScope.launch { peek.navigate("artist") {} }
            repeat(30) {
                advanceTimeBy(16)
                runCurrent()
                if (!peek.active) return@repeat
                assertEquals("$release", pull, peek.pull, 0f)
                val next = peekHeldPose(peek.held.value, peek.pull)
                assertTrue("$release: $next after $pose", next <= pose + 1e-6f)
                pose = next
            }
            settle()
            assertFalse(peek.active)
            assertEquals(0f, peek.pull, 0f)
        }
    }

    /** Cancelled: the destination fades out where it was, with no brightening as the progress eases back. */
    @Test fun aCancelledGestureKeepsItsPose() = runTest {
        val peek = BackPeek()
        val ui = ui()
        val gesture = peek.begin(origin = "album", destination = "artist")
        peek.step(ui, gesture, PAGE_BACK_TRIGGER, {}, {})
        runCurrent()
        peek.step(ui, gesture, 0.6f, {}, {})
        val pose = peekHeldPose(peek.held.value, peek.pull)
        peek.cancelGesture(ui, gesture) {}
        advanceTimeBy(48)
        runCurrent()
        assertTrue(peek.progress < 0.6f)
        assertEquals(pose, peekHeldPose(peek.held.value, peek.pull), 0f)
        settle()
        assertFalse(peek.active)
        assertEquals(0f, peek.pull, 0f)
    }

    /** A new gesture creeping over a page still settling leaves that page's pose to the gesture before. */
    @Test fun aNewGestureDoesNotPullASettlingPage() = runTest {
        val peek = BackPeek()
        val ui = ui()
        val first = peek.begin(origin = "album", destination = "artist")
        peek.step(ui, first, PAGE_BACK_TRIGGER, {}, {})
        runCurrent()
        peek.step(ui, first, 0.6f, {}, {})
        peek.commit(ui)
        backgroundScope.launch { peek.navigate("artist") {} }
        advanceTimeBy(48)
        runCurrent()
        val second = peek.begin(origin = "artist", destination = "top")
        for (progress in listOf(0.01f, 0.03f, 0.045f)) {
            peek.step(ui, second, progress, {}, {})
            assertEquals("$progress", peekHeldPull(0.6f), peek.pull, 0f)
        }
    }

    /** A commit before the step's job has run: the destination does not take up its held pose afterwards. */
    @Test fun aStepLaunchedBeforeTheCommitDoesNotHoldAfterIt() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin(origin = "album", destination = "artist")
        peek.step(backgroundScope, gesture, 0.4f, {}, {})
        peek.commit(backgroundScope)
        runCurrent()
        assertEquals(0f, peek.held.value, 0f)
        assertEquals(0f, peek.pull, 0f)
        assertNull(peek.heldPage)
        assertTrue(peek.active)
    }
}
