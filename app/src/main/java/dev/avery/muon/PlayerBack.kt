package dev.avery.muon

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import kotlinx.coroutines.CancellationException

/** The sheet [position][PlayerSheet.position] for a gesture's [progress], from wherever it held at [baseline]. */
internal fun playerBackPulled(baseline: Float, progress: Float, pull: Float = PLAYER_BACK_PULL): Float {
    val from = baseline.coerceIn(0f, 1f)
    return from + (1f - from) * pull * PredictiveBackEasing.transform(progress.coerceIn(0f, 1f))
}

/**
 * Back pulls the player down the way a downward drag does ([dismissDrag]), so the library shows above
 * it and letting go carries on into the same close.
 *
 * Compose this inside the player's host, so the handler exists only while the player does and takes
 * precedence over the app's own. [back] is read when the gesture is let go rather than when it began, and
 * returns whether it closed the player: a gesture held while a view opened or the player went elsewhere
 * must not leave the sheet pulled.
 */
@Composable
internal fun PlayerBackPull(sheet: PlayerSheet, enabled: Boolean, back: () -> Boolean) {
    val current by rememberUpdatedState(back)
    PredictiveBackHandler(enabled) { gesture ->
        val startedAt = sheet.generation
        val baseline = sheet.position.value
        fun owned() = sheet.open && sheet.generation == startedAt
        try {
            // Collected even when nothing moves: a Back button completes the flow with no events, and the
            // handler requires it to be collected either way.
            gesture.collect { if (owned()) sheet.moveTo(playerBackPulled(baseline, it.progress)) }
            val closed = current()
            if (closed) sheet.settleTo(1f) else if (owned()) sheet.settleBack()
        } catch (cancelled: CancellationException) {
            // The sheet's own scope runs the settle: this coroutine is the one being cancelled.
            if (owned()) sheet.settleBack()
        }
    }
}
