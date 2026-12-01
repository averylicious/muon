package dev.avery.muon

internal enum class SwipeAction { None, Next, Previous }

/** Of the artwork's width, so the distance that commits a swipe scales with the image. */
internal const val SWIPE_FRACTION = 0.25f

/**
 * Decided on how far the finger travelled, not on how far the artwork moved, so the resistance applied
 * by [swipeOffset] cannot change what a drag means.
 */
internal fun swipeAction(drag: Float, width: Int, minimum: Float,
    hasNext: Boolean, hasPrevious: Boolean): SwipeAction {
    val threshold = maxOf(width * SWIPE_FRACTION, minimum)
    return when {
        drag <= -threshold && hasNext -> SwipeAction.Next
        drag >= threshold && hasPrevious -> SwipeAction.Previous
        else -> SwipeAction.None
    }
}

/** Drags heavily towards a track that does not exist, which says "nothing that way" without freezing. */
internal fun swipeOffset(drag: Float, hasNext: Boolean, hasPrevious: Boolean): Float =
    if ((drag < 0f && !hasNext) || (drag > 0f && !hasPrevious)) drag / 3f else drag

/**
 * What the player was showing when a drag began, and what it would have done on release.
 *
 * Repeated tracks share a media ID, so the index is part of the identity, and a queue can be
 * replaced by one of the same length, so [revision] carries the player's own event history. The
 * neighbour indices are the player's answers rather than index arithmetic, so shuffle and repeat
 * are already accounted for.
 */
internal data class SwipeTarget(
    val revision: Int,
    val mediaId: String?,
    val index: Int,
    val queueSize: Int,
    val nextIndex: Int,
    val previousIndex: Int,
    val canNext: Boolean,
    val canPrevious: Boolean,
)

/**
 * A drag belongs to the track it started on and to the neighbours it was showing, so any change
 * cancels it. Being conservative costs a spring-back; being permissive skips a track the user never
 * asked to skip, or commits to a cover they were never shown.
 */
internal fun swipeTargetUnchanged(start: SwipeTarget?, now: SwipeTarget?): Boolean =
    start != null && start == now

/**
 * Stops a long drag pushing every cover out of the viewport. For drawing only: the finger's raw
 * distance still decides what a release does.
 */
internal fun clampedSwipeOffset(offset: Float, width: Int): Float =
    offset.coerceIn(-width.toFloat(), width.toFloat())

/**
 * [swipeAction], or a quick flick that falls short of it. [drag] and [velocity] must already be mirrored
 * for right-to-left layouts.
 */
internal fun miniSwipeAction(drag: Float, velocity: Float, width: Int, minimum: Float, flick: Float,
    hasNext: Boolean, hasPrevious: Boolean): SwipeAction {
    val byDistance = swipeAction(drag, width, minimum, hasNext, hasPrevious)
    if (byDistance != SwipeAction.None) return byDistance
    return when {
        velocity <= -flick && drag < 0f && hasNext -> SwipeAction.Next
        velocity >= flick && drag > 0f && hasPrevious -> SwipeAction.Previous
        else -> SwipeAction.None
    }
}

internal data class StackPose(val cardScale: Float, val cardTilt: Float, val underScale: Float, val underAlpha: Float)

/**
 * [fraction] is the top card's offset as a share of its width, negative towards the next track. The card
 * beneath fades in from nothing, so at rest nothing peeks out.
 */
internal fun stackPose(fraction: Float): StackPose {
    val f = fraction.coerceIn(-1f, 1f)
    val reach = kotlin.math.abs(f)
    return StackPose(cardScale = 1f - 0.06f * reach, cardTilt = STACK_TILT * f,
        underScale = 0.88f + 0.12f * reach, underAlpha = (reach * 3f).coerceAtMost(1f))
}

/** Degrees, at a full card-width of travel. */
internal const val STACK_TILT = 8f
