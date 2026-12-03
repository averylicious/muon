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
 * by a fixed distance on Material's curve for a back gesture's progress, while a page ([BackPeek]) creeps
 * with the finger until the gesture passes a threshold and then plays a whole flat step ([peekStepTransform]).
 */
internal val PredictiveBackEasing: Easing = CubicBezierEasing(0.1f, 0.1f, 0f, 1f)

internal val PLAYER_BACK_SHRINK: Dp = 48.dp
internal val PLAYER_BACK_SLIDE: Dp = 24.dp
internal val PLAYER_BACK_CORNER: Dp = 28.dp

/**
 * Of the system's gesture progress: the step to the destination starts at the first, right after the
 * system's chevron arms, and goes back at the second. The small gap only filters finger jitter.
 */
internal const val PAGE_BACK_TRIGGER = 0.05f
internal const val PAGE_BACK_CANCEL = 0.04f

/** Before the step, the origin page creeps this share of the gesture's progress toward the layout's end. */
internal const val PAGE_BACK_CREEP = 0.6f

/** Fractions of the page's width that a gesture's step moves the leaving and the entering page. */
internal const val PAGE_BACK_LEAVE_SHIFT = 0.35f
internal const val PAGE_BACK_ENTER_SHIFT = 0.22f

/** The destination's poised spot while the gesture is held over it, settling to rest on release. */
internal const val PAGE_BACK_HELD_ALPHA = 0.90f
internal const val PAGE_BACK_HELD_SHIFT = 0.06f
/** Pulling on from the trigger to the gesture's end eases the held pose this share of the way to rest. */
internal const val PAGE_BACK_HELD_PULL = 0.8f

internal const val PAGE_BACK_STEP_MILLIS = 280
internal const val PAGE_BACK_FADE_OUT_MILLIS = 150
internal const val PAGE_BACK_FADE_IN_MILLIS = 220
internal const val PAGE_BACK_FADE_IN_DELAY_MILLIS = 40

/** Material's standard easing: launches promptly without spending almost all of its travel on frame 1. */
internal val PageBackEasing: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)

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
