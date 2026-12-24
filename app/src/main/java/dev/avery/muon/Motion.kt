package dev.avery.muon

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.spring
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Predictive Back differs by surface on purpose: the player ([PlayerBackPull]) and its views follow the
 * gesture on this curve, while a page ([BackPeek]) creeps with the finger until the gesture passes a
 * threshold and then plays a whole flat step ([peekStepTransform]).
 *
 * A quadratic ease-out, so a short swipe moves twice its share. Material's predictive Back curve covers half
 * its distance in the first sixth of a gesture, so a few pixels of swipe finish most of the change.
 */
internal val PlayerBackEasing: Easing = object : Easing {
    override fun transform(fraction: Float): Float = 1f - (1f - fraction) * (1f - fraction)
}

/** The player's views change over this long when nothing drives them faster ([PlayerViewSpring] does). */
internal const val PLAYER_VIEW_MILLIS = 400

/**
 * Drives the fraction of a change between the player's views. Critically damped, because the transition
 * clamps the fraction: an overshoot would stop dead at the end instead of bouncing.
 */
internal val PlayerViewSpring: SpringSpec<Float> = spring(dampingRatio = 1f, stiffness = Spring.StiffnessMediumLow)

/** Half the gesture finishes a view's change back to the cover, and the player's into a card: the whole of it read as sluggish. */
internal const val PLAYER_VIEW_BACK_REACH = 0.5f

internal fun playerViewBackFraction(progress: Float): Float =
    PlayerBackEasing.transform((progress / PLAYER_VIEW_BACK_REACH).coerceIn(0f, 1f))

/** Half, so a whole gesture already shows that letting go closes the player. */
internal const val PLAYER_BACK_PULL = 0.5f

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

/** For what fades or changes colour: Material's fast and default effects springs, which never overshoot. */
internal fun <T> motionShort(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 3800f)
internal fun <T> motionMedium(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 1600f)

/** Ambient track-to-track colour and wash melt: ~700 ms critically damped settle with no overshoot. */
internal fun <T> motionAmbient(): FiniteAnimationSpec<T> = spring(dampingRatio = 1f, stiffness = 75f)

/**
 * For what moves or changes size; overshoots a little. Like the effects springs, its values are copied
 * from Material's `ExpressiveMotionTokens`, which are internal.
 */
internal fun <T> motionSpatial(): FiniteAnimationSpec<T> = spring(dampingRatio = 0.8f, stiffness = 380f)

private const val BOUNCE_STIFFNESS = 380f

private fun bounceDamping(bounce: Float) = 1f - 0.55f * bounce

/** The spring [BarLook.bounce] sets: at 0 it settles straight, at 1 it swings well past. */
internal fun <T> motionBounce(bounce: Float): SpringSpec<T> = spring(dampingRatio = bounceDamping(bounce), stiffness = BOUNCE_STIFFNESS)

/** How far [motionBounce] has come after [seconds], from 0 to its rest at 1, for what is drawn by its own clock. */
internal fun bounceTravel(seconds: Float, bounce: Float): Float {
    val damping = bounceDamping(bounce)
    val rate = sqrt(BOUNCE_STIFFNESS)
    val decay = damping * rate
    val left = if (damping >= 1f) 1f + rate * seconds else {
        val swing = rate * sqrt(1f - damping * damping)
        cos(swing * seconds) + decay / swing * sin(swing * seconds)
    }
    return 1f - exp(-decay * seconds) * left
}

/** When [bounceTravel] is within a thousandth of its rest for good. */
internal fun bounceSeconds(bounce: Float): Float = 9.5f / (bounceDamping(bounce) * sqrt(BOUNCE_STIFFNESS))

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
