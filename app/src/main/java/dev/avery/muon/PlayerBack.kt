package dev.avery.muon

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.CancellationException

/** The sheet [position][PlayerSheet.position] for a gesture's [progress], from wherever it held at [baseline]. */
internal fun playerBackPulled(baseline: Float, progress: Float, pull: Float = PLAYER_BACK_PULL): Float {
    val from = baseline.coerceIn(0f, 1f)
    return from + (1f - from) * pull * PlayerBackEasing.transform(progress.coerceIn(0f, 1f))
}

/**
 * Back draws the player into a card of its cover and titles ([heldPlayer]), and letting go turns that into the mini player. Where there
 * is no mini player to turn into, or the player is still on its way ([canHold]), it is pulled down the way a downward drag does
 * ([dismissDrag]) instead.
 *
 * Compose this inside the player's host, so the handler exists only while the player does and takes
 * precedence over the app's own. [back] is read when the gesture is let go rather than when it began, and
 * returns whether it closed the player: a gesture held while a view opened or the player went elsewhere
 * must not leave the sheet pulled.
 */
@Composable
internal fun PlayerBackPull(sheet: PlayerSheet, enabled: Boolean, canHold: () -> Boolean, back: () -> Boolean) {
    val current by rememberUpdatedState(back)
    PredictiveBackHandler(enabled) { gesture ->
        val startedAt = sheet.generation
        val baseline = sheet.position.value
        val holds = canHold()
        var from = Float.NaN
        fun owned() = sheet.open && sheet.generation == startedAt
        try {
            // Collected even when nothing moves: a Back button completes the flow with no events, and the
            // handler requires it to be collected either way.
            gesture.collect {
                if (!owned()) return@collect
                if (!holds) { sheet.moveTo(playerBackPulled(baseline, it.progress)); return@collect }
                if (from.isNaN()) from = it.touchY
                sheet.hold(PlayerBackEasing.transform(it.progress.coerceIn(0f, 1f)),
                    side = if (it.swipeEdge == BackEventCompat.EDGE_RIGHT) -1 else 1, drift = it.touchY - from)
            }
            val closed = current()
            if (closed) sheet.settleTo(1f) else if (owned()) sheet.settleBack()
        } catch (cancelled: CancellationException) {
            // The sheet's own scope runs the settle: this coroutine is the one being cancelled.
            if (owned()) sheet.settleBack()
        }
    }
}
