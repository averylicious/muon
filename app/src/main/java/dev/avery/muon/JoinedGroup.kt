package dev.avery.muon

import androidx.compose.animation.core.AnimationVector2D
import androidx.compose.animation.core.TwoWayConverter
import androidx.compose.animation.core.animateValueAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.RowScope
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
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
    val corners by animateValueAsState(DpSize(corner(place.startsGroup), corner(place.endsGroup)),
        TopAndBottom, motionSpatial(), label = "row corners")
    return RoundedCornerShape(corners.width, corners.width, corners.height, corners.height)
}

/** [weight] grows by [PRESSED_GROWTH] while pressed, and the row's other weights give way. */
@Composable
internal fun RowScope.pressedWeight(source: MutableInteractionSource, weight: Float): Modifier {
    val pressed by source.collectIsPressedAsState()
    val grown by animateFloatAsState(if (pressed) weight * PRESSED_GROWTH else weight, motionSpatial(), label = "pressed width")
    return Modifier.weight(grown)
}

internal const val PRESSED_GROWTH = 1.25f
