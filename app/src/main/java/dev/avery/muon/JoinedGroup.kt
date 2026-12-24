package dev.avery.muon

import androidx.compose.animation.VectorConverter
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationSpec
import androidx.compose.animation.core.AnimationVector
import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.RowScope
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp

internal enum class GroupPlace { Only, First, Middle, Last }

internal fun groupPlace(index: Int, size: Int): GroupPlace = when {
    size <= 1 -> GroupPlace.Only
    index == 0 -> GroupPlace.First
    index == size - 1 -> GroupPlace.Last
    else -> GroupPlace.Middle
}

internal val GroupPlace.startsGroup: Boolean get() = this == GroupPlace.First || this == GroupPlace.Only
internal val GroupPlace.endsGroup: Boolean get() = this == GroupPlace.Last || this == GroupPlace.Only

internal val GROUP_END: Dp = 22.dp
internal val GROUP_JOIN: Dp = 6.dp
/** Between rows of a group: Material's segmented list gap. */
internal val GROUP_GAP: Dp = 2.dp
internal val GROUP_INSET: Dp = 10.dp

// Width is the top corners' radius, height the bottom's. Compose has no DpSize converter.
private val TopAndBottom = TwoWayConverter<DpSize, AnimationVector2D>(
    { AnimationVector2D(it.width.value, it.height.value) }, { DpSize(it.v1.dp, it.v2.dp) })

/** Top and bottom corners in one animation: every row of a long list composes one, and each costs. */
@Composable
internal fun groupShape(place: GroupPlace, current: Boolean): RoundedCornerShape {
    fun corner(end: Boolean) = if (current || end) GROUP_END else GROUP_JOIN
    val target = DpSize(corner(place.startsGroup), corner(place.endsGroup))
    val gate = rememberChangeGate(target, target)
    val corners = if (gate.moved) animatedFrom(gate.settled, target, TopAndBottom, motionSpatial()) else target
    return RoundedCornerShape(corners.width, corners.width, corners.height, corners.height)
}

@Composable
internal fun rowGround(current: Boolean, ground: Color): Color {
    val gate = rememberChangeGate(current, ground)
    return if (gate.moved) animatedFrom(gate.settled, ground, Color.VectorConverter(ground.colorSpace), motionMedium()) else ground
}

/** [target], animated only from the first time it changes, as [groupShape]. */
@Composable
internal fun settledFloat(target: Float, spec: AnimationSpec<Float>): Float {
    val gate = rememberChangeGate(target, target)
    return if (gate.moved) animatedFrom(gate.settled, target, Float.VectorConverter, spec) else target
}

// Plain fields: the composition that sees the change acts on it at once, and it never reverts.
private class ChangeGate<T>(val key: Any?, var settled: T) {
    var moved = false
}

/**
 * Rows animate only after [key] changes while they are on screen: a row scrolling in is already settled,
 * and an animation per row costs every fling. Until then `settled` follows [value] (a theme change), so the
 * first animation starts from what the row showed.
 */
@Composable
private fun <T> rememberChangeGate(key: Any?, value: T): ChangeGate<T> {
    val gate = remember { ChangeGate(key, value) }
    if (!gate.moved) { if (key == gate.key) gate.settled = value else gate.moved = true }
    return gate
}

@Composable
private fun <T, V : AnimationVector> animatedFrom(start: T, target: T, converter: TwoWayConverter<T, V>, spec: AnimationSpec<T>): T {
    val animatable = remember { Animatable(start, converter) }
    LaunchedEffect(target) { animatable.animateTo(target, spec) }
    return animatable.value
}

/** [weight] grows by [PRESSED_GROWTH] while pressed, and the row's other weights give way. */
@Composable
internal fun RowScope.pressedWeight(source: MutableInteractionSource, weight: Float): Modifier {
    val pressed by source.collectIsPressedAsState()
    val grown by animateFloatAsState(if (pressed) weight * PRESSED_GROWTH else weight, motionSpatial(), label = "pressed width")
    return Modifier.weight(grown)
}

internal const val PRESSED_GROWTH = 1.25f
