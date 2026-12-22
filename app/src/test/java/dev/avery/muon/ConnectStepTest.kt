package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Test

class ConnectStepTest {
    private fun step(reconnecting: Boolean = false, busy: Boolean = false, allowed: Boolean = true, choosing: Boolean = false,
        typing: Boolean = false, searching: Boolean = false, answers: Int = 0, tried: Boolean = false) =
        connectStep(reconnecting, busy, allowed, choosing, typing, searching, answers, tried)

    @Test fun firstRunAsksThenLooksThenLists() {
        assertEquals(ConnectStep.Allow, step(allowed = false, searching = true))
        assertEquals(ConnectStep.Looking, step(searching = true))
        assertEquals(ConnectStep.Found, step(searching = true, answers = 2))
        assertEquals(ConnectStep.Found, step(answers = 2))
        assertEquals(ConnectStep.NotFound, step())
    }

    @Test fun aLoneServerIsNotListedJustBeforeItIsConnectedTo() {
        assertEquals(ConnectStep.Looking, step(searching = true, answers = 1))
        assertEquals(ConnectStep.Looking, step(answers = 1))
        assertEquals(ConnectStep.Connecting, step(answers = 1, busy = true))
    }

    @Test fun afterCancelALoneServerIsListed() {
        assertEquals(ConnectStep.Found, step(answers = 1, tried = true))
        assertEquals(ConnectStep.Found, step(searching = true, answers = 1, tried = true))
    }

    @Test fun aServerThatTurnsUpDoesNotReplaceTheAddressBeingTyped() {
        assertEquals(ConnectStep.Address, step(typing = true, searching = true, answers = 2))
        assertEquals(ConnectStep.AnotherServer, step(choosing = true, answers = 2))
    }

    @Test fun reconnectingIsNotTheFirstRun() {
        assertEquals(ConnectStep.Reconnecting, step(reconnecting = true, busy = true))
    }
}
