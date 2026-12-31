package dev.avery.muon

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animate
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SmallFloatingActionButton
import androidx.compose.material3.TopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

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

/** In the corner above the bars that follow it, taking no height of its own. [drop] is how far they have tucked. */
internal fun Modifier.aboveBars(drop: () -> Int): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(Constraints())
    layout(constraints.maxWidth, 0) {
        placeable.placeRelative(constraints.maxWidth - placeable.width - 20.dp.roundToPx(), drop() - placeable.height - 12.dp.roundToPx())
    }
}

@Composable
internal fun TopButton(shown: () -> Boolean, modifier: Modifier, up: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    AnimatedVisibility(shown(), modifier, enter = fadeIn(motionShort()) + scaleIn(motionSpatial(), 0.6f),
        exit = fadeOut(motionShort()) + scaleOut(motionShort(), 0.6f), label = "back to top") {
        val press = remember { MutableInteractionSource() }
        SmallFloatingActionButton(up, Modifier.size(48.dp).semantics { contentDescription = "Back to top" }, shape = heldShape(press), interactionSource = press,
            containerColor = colors.primaryContainer, contentColor = colors.onPrimaryContainer) { MuonIcon("back", Modifier.rotate(90f)) }
    }
}
