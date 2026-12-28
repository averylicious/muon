package dev.avery.muon

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.GenericShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.TopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.blur.BlurRadiusSpec
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

private const val BACK_TO_TOP = "Back to top"
private val TAB = DpSize(112.dp, 42.dp)

/** More than a screen down: the first item showing against how many fit. */
internal fun farDown(first: Int, onScreen: Int): Boolean = first > onScreen

/** To be read where it is shown, so passing the first screen doesn't recompose the app. False with no [list]. */
@Composable
internal fun rememberFarDown(list: LazyListState?): () -> Boolean {
    val far = remember(list) { derivedStateOf { list != null && farDown(list.firstVisibleItemIndex, list.layoutInfo.visibleItemsInfo.size) } }
    return remember(far) { { far.value } }
}

/** Takes [list] to its start and unfolds [bar] above it, which only a finger on the list does by itself. */
@OptIn(ExperimentalMaterial3Api::class)
internal suspend fun backToTop(list: LazyListState, bar: TopAppBarState) = coroutineScope {
    launch { list.animateScrollToItem(0) }
    launch { animate(bar.heightOffset, 0f, animationSpec = motionSpatialFull()) { at, _ -> bar.heightOffset = at } }
    bar.contentOffset = 0f
}

/** Stands on the top edge of what follows it, [end] in from the side and [gap] above, taking no height of its own. */
internal fun Modifier.standingOn(end: Dp, gap: Dp, drop: () -> Int = { 0 }): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(Constraints())
    layout(constraints.maxWidth, 0) {
        placeable.placeRelative(constraints.maxWidth - placeable.width - end.roundToPx(), drop() - placeable.height - gap.roundToPx())
    }
}

@Composable
internal fun TopButton(shown: () -> Boolean, modifier: Modifier, up: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    AnimatedVisibility(shown(), modifier, enter = fadeIn(motionShort()) + scaleIn(motionSpatial(), 0.6f),
        exit = fadeOut(motionShort()) + scaleOut(motionShort(), 0.6f), label = "back to top") {
        SmallFloatingActionButton(up, Modifier.size(48.dp).semantics { contentDescription = BACK_TO_TOP }, shape = CircleShape,
            containerColor = colors.primaryContainer, contentColor = colors.onPrimaryContainer) { MuonIcon("back", Modifier.rotate(90f)) }
    }
}

// Upright in the middle, with feet that run out into the edge it stands on.
private val TabShape = GenericShape { size, _ ->
    val x = size.width / 112f; val y = size.height / 42f
    moveTo(0f, size.height)
    cubicTo(15f * x, 42f * y, 17f * x, 34f * y, 20f * x, 22f * y)
    cubicTo(23f * x, 8f * y, 30f * x, 0f, 44f * x, 0f)
    lineTo(68f * x, 0f)
    cubicTo(82f * x, 0f, 89f * x, 8f * y, 92f * x, 22f * y)
    cubicTo(95f * x, 34f * y, 97f * x, 42f * y, 112f * x, 42f * y)
    close()
}

/**
 * For the bar across the whole width: a tab of its own [color] and glass that rises out of its top edge. The box
 * cuts off what has not risen, or it would show through the see-through bar.
 */
@Composable
internal fun TopTab(shown: () -> Boolean, color: Color, frost: Frost?, systemBlur: Boolean, modifier: Modifier, up: () -> Unit) {
    val risen = animateFloatAsState(if (shown()) 1f else 0f, motionSpatialFull(), label = "back to top")
    val out by remember { derivedStateOf { risen.value > 0f } }
    if (!out) return
    Box(modifier.size(TAB).clipToBounds()) {
        Box(Modifier.offset { IntOffset(0, ((1f - risen.value) * TAB.height.toPx()).roundToInt()) }.size(TAB)
            .backdropBlur(BlurRadiusSpec.uniform(GLASS_BLUR), TabShape, enabled = systemBlur)
            .clip(TabShape)
            // Read here so the frost is drawn anew for each place on the way up.
            .drawBehind { risen.value }
            .frostedBehind(frost, frost?.tab, MaterialTheme.colorScheme.background)
            .background(color)
            .clickable(role = Role.Button, onClick = up)
            .semantics { contentDescription = BACK_TO_TOP }, contentAlignment = Alignment.Center) {
            CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) { MuonIcon("back", Modifier.rotate(90f)) }
        }
    }
}
