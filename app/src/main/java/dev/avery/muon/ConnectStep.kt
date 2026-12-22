package dev.avery.muon

/** What the Connect screen shows, one at a time. [waiting] while Muon is asking and there is nothing to do yet. */
internal enum class ConnectStep(val waiting: Boolean = false) {
    Reconnecting(waiting = true), Allow, Looking(waiting = true), Found, NotFound, Address, AnotherServer, Connecting(waiting = true),
}

/**
 * [choosing] is the form opened over a saved server, [typing] the address field opened by hand. [answers] are
 * the servers found so far. A lone one is held back until the search ends, since it is connected to without
 * asking then, unless that was [tried] already.
 */
internal fun connectStep(reconnecting: Boolean, busy: Boolean, allowed: Boolean, choosing: Boolean, typing: Boolean,
    searching: Boolean, answers: Int, tried: Boolean): ConnectStep = when {
    reconnecting -> ConnectStep.Reconnecting
    busy -> ConnectStep.Connecting
    !allowed -> ConnectStep.Allow
    choosing -> ConnectStep.AnotherServer
    typing -> ConnectStep.Address
    answers > 1 || answers == 1 && tried -> ConnectStep.Found
    searching || answers == 1 -> ConnectStep.Looking
    else -> ConnectStep.NotFound
}
