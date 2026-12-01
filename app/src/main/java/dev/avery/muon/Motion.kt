package dev.avery.muon

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/**
 * Predictive Back differs by surface on purpose: the open player ([Modifier.playerBackPreview]) shrinks
 * by a fixed distance on Material's curve for a back gesture's progress, while cards ([peekCard]) shrink
 * to a fraction on the decelerating curve of Android's guidance for a detached surface. The distances,
 * scale, corners and dimming below are reached at the end of the gesture.
 */
internal val PredictiveBackEasing: Easing = CubicBezierEasing(0.1f, 0.1f, 0f, 1f)
internal val PageBackEasing: Easing = CubicBezierEasing(0f, 0f, 0f, 1f)

internal val PLAYER_BACK_SHRINK: Dp = 48.dp
internal val PLAYER_BACK_SLIDE: Dp = 24.dp
internal val PLAYER_BACK_CORNER: Dp = 28.dp

internal const val PAGE_BACK_SCALE = 0.9f
internal val PAGE_BACK_CORNER: Dp = 32.dp
internal const val PAGE_BACK_DIM = 0.22f

/**
 * From −1 (up) to 1 (down) of whatever distance the surface may follow the finger: [drag] is the vertical
 * travel since the gesture's first event, decelerating over half the surface's [height]. Zero for a Back
 * with no finger behind it, which reports NaN, and for an unmeasured surface.
 */
internal fun backFollow(drag: Float, height: Float): Float {
    if (drag.isNaN() || height.isNaN() || height <= 0f) return 0f
    val left = 1f - (abs(drag) / (height / 2f)).coerceIn(0f, 1f)
    val eased = 1f - left * left
    return if (drag < 0f) -eased else eased
}

/** For what fades or changes colour: Material's fast and default effects springs, which never overshoot. */
internal fun <T> motionShort(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 3800f)
internal fun <T> motionMedium(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 1600f)

/**
 * For what moves or changes size; overshoots a little. Like the effects springs, its values are copied
 * from Material's `ExpressiveMotionTokens`, which are internal.
 */
internal fun <T> motionSpatial(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.8f, stiffness = 380f)

/**
 * [motionSpatial] without the overshoot, for motion that must not pass its target: a surface that covers
 * the whole screen, whose far edge would lift off and show a strip of what it covers, and any size,
 * padding or progress that settles at zero, where an overshoot goes negative. Negative padding throws.
 */
internal fun <T> motionSpatialFull(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 380f)

/**
 * A spring rather than a fixed curve, so a release hands on the finger's speed instead of restarting from
 * rest. The threshold is a fraction of the sheet's travel, about a pixel on a phone, so the spring runs
 * until it has arrived instead of ending with a visible jump.
 */
internal val SheetSpring: SpringSpec<Float> = spring(dampingRatio = Spring.DampingRatioNoBouncy,
    stiffness = Spring.StiffnessMediumLow, visibilityThreshold = 0.0005f)
