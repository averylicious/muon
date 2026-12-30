package dev.avery.muon

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.sign

private const val ARRIVAL_ROW_MILLIS = 420f
private const val ARRIVAL_STAGGER_MILLIS = 35f
// Rows further down come in with this one.
private const val ARRIVAL_ROWS = 6
private const val ARRIVAL_QUIET_MILLIS = 250f
internal const val ARRIVAL_MILLIS = ARRIVAL_ROW_MILLIS + ARRIVAL_STAGGER_MILLIS * ARRIVAL_ROWS
private val ArrivalEasing = CubicBezierEasing(0.2f, 1.1f, 0.3f, 1f)

/** How far in the [row]th row on screen is at [millis]: 0 away, 1 in place, and a little past it on the way. */
internal fun arrived(millis: Float, row: Int): Float =
    ArrivalEasing.transform(((millis - row.coerceIn(0, ARRIVAL_ROWS) * ARRIVAL_STAGGER_MILLIS) / ARRIVAL_ROW_MILLIS).coerceIn(0f, 1f))

/** Rows coming in after the Library shows another view or order, or with its page from the end [from]. */
@Stable
internal class Arrival(private var view: LibraryView, private var order: Any?, from: Float? = null) {
    /** Milliseconds since the change; at rest from [ARRIVAL_MILLIS] on. */
    var millis by mutableFloatStateOf(if (from == null) ARRIVAL_MILLIS else -SWAP_ROWS_WAIT_MILLIS)
        private set
    /** Read without being told of a change: for a row's first composition. */
    val resting: Boolean get() = Snapshot.withoutReadObservation { millis >= ARRIVAL_MILLIS }
    /** The end the rows come in from, 1 or -1, as the views were moved along; 0 is from below. */
    var side = from ?: 0f
        private set

    /** Called while composing the change, so the new rows are never drawn in place before they come in. */
    fun show(view: LibraryView, order: Any?) {
        if (view == this.view && order == this.order) return
        side = (view.ordinal - this.view.ordinal).toFloat().sign
        this.view = view
        this.order = order
        millis = 0f
    }

    suspend fun play() {
        val from = millis
        if (from < ARRIVAL_MILLIS) animate(from, ARRIVAL_MILLIS, animationSpec = tween((ARRIVAL_MILLIS - from).toInt(), easing = LinearEasing)) { now, _ -> millis = now }
    }
}

/** Null outside the Library's own lists, whose rows then stay put. */
internal val LocalArrival = staticCompositionLocalOf<Arrival?> { null }

/** The rows wait, unseen, until the list is [ready]. */
@Composable
internal fun rememberArrival(view: LibraryView, order: Any?, ready: Boolean = true): Arrival {
    val swap = LocalLibrarySwap.current
    val arrival = remember { Arrival(view, order, swap?.takeIf { it.entering }?.side) }
    arrival.show(view, order)
    LaunchedEffect(view, order, ready) { if (ready) arrival.play() }
    return arrival
}

/** For a message about loading: a new order is ready within a few frames, too short to be told about. */
@Composable
internal fun quietAtFirst(): Modifier {
    val arrival = LocalArrival.current ?: return Modifier
    return Modifier.graphicsLayer { if (arrival.millis < ARRIVAL_QUIET_MILLIS) alpha = 0f }
}

/** For the row at [index] of the list [state] scrolls. */
@Composable
internal fun arriving(state: LazyListState, index: Int): Modifier {
    val arrival = LocalArrival.current ?: return Modifier
    val toEnd = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    return Modifier.graphicsLayer {
        val millis = arrival.millis
        if (millis >= ARRIVAL_MILLIS) return@graphicsLayer
        val left = 1f - arrived(millis, index - state.firstVisibleItemIndex)
        alpha = (1f - left).coerceIn(0f, 1f)
        translationX = arrival.side * toEnd * 46.dp.toPx() * left
        if (arrival.side == 0f) translationY = 22.dp.toPx() * left
        scaleX = 1f - 0.03f * left
        scaleY = scaleX
    }
}
