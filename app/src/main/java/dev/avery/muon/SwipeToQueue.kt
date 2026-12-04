package dev.avery.muon

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animate
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Null without a connected player. */
internal val LocalQueueSong = compositionLocalOf<((TauonTrack, next: Boolean) -> Unit)?> { null }

/** Of the row's width. */
internal const val SWIPE_QUEUE_AT = 0.28f

/** Of the row's width, so the row never leaves the screen. */
internal const val SWIPE_QUEUE_MAX = 0.45f

/** Null for nothing, true for Play next, false for Add to queue. */
internal fun swipeQueueAction(offset: Float, width: Float): Boolean? = when {
    width <= 0f || abs(offset) < width * SWIPE_QUEUE_AT -> null
    else -> offset > 0f
}

/** Pointer [dx] is physical, but the offset runs toward the layout's end, which is the left in RTL. */
internal fun swipeQueueDelta(dx: Float, rtl: Boolean): Float = if (rtl) -dx else dx

internal fun swipeQueueOffset(offset: Float, delta: Float, width: Float): Float {
    val at = width * SWIPE_QUEUE_AT
    val resisted = if (abs(offset) >= at && (offset > 0f) == (delta > 0f)) delta * 0.35f else delta
    return (offset + resisted).coerceIn(-width * SWIPE_QUEUE_MAX, width * SWIPE_QUEUE_MAX)
}

/** TalkBack reaches both actions through the row's long-press song actions. */
@Composable
internal fun SwipeToQueue(track: TauonTrack, enabled: Boolean, modifier: Modifier = Modifier,
    shape: Shape = RoundedCornerShape(16.dp), inset: Dp = 12.dp, content: @Composable () -> Unit) {
    val queue = LocalQueueSong.current
    if (queue == null || !enabled) { Box(modifier) { content() }; return }
    var width by remember { mutableFloatStateOf(0f) }
    var offset by remember { mutableFloatStateOf(0f) }
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    var returning by remember { mutableStateOf<Job?>(null) }
    val currentQueue by rememberUpdatedState(queue)
    val currentTrack by rememberUpdatedState(track)
    val rtl by rememberUpdatedState(LocalLayoutDirection.current == LayoutDirection.Rtl)
    // Read in the Initial pass, before the row sees the touch: in the Main pass a quick swipe reaches the
    // row's own tap and plays the song. Once the finger has gone past the touch slop sideways, consuming
    // every event cancels that tap and keeps the list from scrolling; a finger that goes vertical first
    // is left to the list.
    Box(modifier.onSizeChanged { width = it.width.toFloat() }
        .pointerInput(Unit) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val slop = viewConfiguration.touchSlop
                var dx = 0f
                var dy = 0f
                var swiping = false
                while (true) {
                    val change = awaitPointerEvent(PointerEventPass.Initial).changes
                        .firstOrNull { it.id == down.id } ?: break
                    if (!change.pressed) {
                        if (swiping) {
                            change.consume()
                            swipeQueueAction(offset, width)?.let { currentQueue?.invoke(currentTrack, it) }
                        }
                        break
                    }
                    val moved = change.positionChange()
                    if (!swiping) {
                        dx += moved.x
                        dy += moved.y
                        if (abs(dy) > slop && abs(dy) >= abs(dx)) break
                        if (abs(dx) <= slop) continue
                        // The return spring is a separate job, and would keep writing offsets
                        // underneath this finger.
                        returning?.cancel()
                        returning = null
                        swiping = true
                        change.consume()
                        continue
                    }
                    change.consume()
                    val was = swipeQueueAction(offset, width) != null
                    offset = swipeQueueOffset(offset, swipeQueueDelta(moved.x, rtl), width)
                    // Compose has no deactivate feedback, so backing off is silent.
                    if (swipeQueueAction(offset, width) != null && !was)
                        haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                }
                // Also when the pointer was lost rather than lifted.
                if (swiping) returning = scope.launch {
                    animate(offset, 0f, animationSpec = motionSpatial()) { value, _ -> offset = value }
                }
            }
        }) {
        // Composed only while the row is out of place: most rows are never swiped.
        if (offset != 0f) SwipeQueueAction(next = offset > 0f, armed = swipeQueueAction(offset, width) != null,
            Modifier.matchParentSize().padding(horizontal = inset).clip(shape))
        Box(Modifier.offset { IntOffset(offset.roundToInt(), 0) }) { content() }
    }
}

@Composable
private fun SwipeQueueAction(next: Boolean, armed: Boolean, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val ground by animateColorAsState(if (armed) colors.primaryContainer else colors.surfaceContainerHigh,
        motionShort(), label = "swipe action")
    Row(modifier.background(ground).padding(horizontal = 20.dp),
        horizontalArrangement = if (next) Arrangement.Start else Arrangement.End,
        verticalAlignment = Alignment.CenterVertically) {
        CompositionLocalProvider(LocalContentColor provides if (armed) colors.onPrimaryContainer else colors.onSurfaceVariant) {
            MuonIcon(if (next) "play-next" else "add-queue")
        }
    }
}
