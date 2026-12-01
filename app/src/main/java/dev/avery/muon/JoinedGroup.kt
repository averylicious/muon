package dev.avery.muon

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.RowScope
import androidx.compose.ui.Modifier
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.unit.Dp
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

@Composable
internal fun groupShape(place: GroupPlace, current: Boolean): RoundedCornerShape {
    fun corner(end: Boolean) = if (current || end) GROUP_END else GROUP_JOIN
    val top by animateDpAsState(corner(place.startsGroup), motionSpatial(), label = "row top")
    val bottom by animateDpAsState(corner(place.endsGroup), motionSpatial(), label = "row bottom")
    return RoundedCornerShape(top, top, bottom, bottom)
}

/** [weight] grows by [PRESSED_GROWTH] while pressed, and the row's other weights give way. */
@Composable
internal fun RowScope.pressedWeight(source: MutableInteractionSource, weight: Float): Modifier {
    val pressed by source.collectIsPressedAsState()
    val grown by animateFloatAsState(if (pressed) weight * PRESSED_GROWTH else weight, motionSpatial(), label = "pressed width")
    return Modifier.weight(grown)
}

internal const val PRESSED_GROWTH = 1.25f
