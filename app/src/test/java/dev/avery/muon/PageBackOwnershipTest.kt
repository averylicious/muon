package dev.avery.muon

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class PageBackOwnershipTest {
    @Test fun anEmptyProgressSecondBackCancelsTheOldPageRestore() = runTest {
        val peek = BackPeek()
        val finishSpring = CompletableDeferred<Unit>()
        var page = "album"
        val first = peek.begin()
        peek.step(backgroundScope, first, 0.3f, {}, {})
        peek.cancelGesture(backgroundScope, first) { finishSpring.await(); page = "album" }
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
        peek.step(backgroundScope, first, 0.05f, {}, {})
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
        peek.step(backgroundScope, gesture, 0.05f, {}, {})
        var destination = "artist"
        peek.cancelGesture(backgroundScope, gesture) { destination = "album" }
        peek.interrupt() // The logical page effect changes the transition destination.
        runCurrent()
        assertEquals("artist", destination)
        assertFalse(peek.owns(gesture))
    }

    /** A logical navigation under a held gesture takes the page; the gesture's later events change nothing. */
    @Test fun aGestureOverTakenByNavigationStaysAway() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin()
        peek.step(backgroundScope, gesture, 0.05f, {}, {})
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
        for (progress in listOf(0.01f, 0.03f, 0.049f, 0.05f, 0.08f, 0.045f, 0.041f, 0.06f, 0.6f, 1f)) {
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

    /** A tiny swipe that never reached the trigger still puts the preview away when it is cancelled. */
    @Test fun cancellingUnderTheTriggerResetsThePeek() = runTest {
        val peek = BackPeek()
        val gesture = peek.begin()
        peek.step(backgroundScope, gesture, 0.03f, {}, {})
        assertTrue(peek.active)
        var restored = 0
        peek.cancelGesture(backgroundScope, gesture) { restored++ }
        runCurrent()
        assertEquals(1, restored)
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
        peek.cancelGesture(backgroundScope, gesture) { originBack.await() }
        runCurrent()
        assertTrue(destinationCancelled)
        assertFalse(peek.previewed)
        // Still settling: shared pictures stay off until the origin is back in place.
        assertTrue(peek.active)
        originBack.complete(Unit)
        runCurrent()
        assertFalse(peek.active)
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
        peek.commit()
        assertFalse(peek.active)
        assertFalse(peek.alone)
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
        peek.commit()
        assertTrue(peek.active)
        assertTrue(peek.alone)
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
        peek.step(backgroundScope, first, 0.3f, {}, {})
        runCurrent()
        peek.cancelGesture(backgroundScope, first) { awaitCancellation() }
        runCurrent()
        val second = peek.begin()
        assertTrue(peek.owns(second))
        assertFalse(peek.previewed)
        peek.commit()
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
        peek.commit()
        assertTrue(peek.active)
    }
}
