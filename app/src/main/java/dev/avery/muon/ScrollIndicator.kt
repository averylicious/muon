package dev.avery.muon

import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

internal val INDICATOR_WIDTH = 4.dp
internal val INDICATOR_MIN_LENGTH = 32.dp
internal val INDICATOR_MARGIN = 4.dp

/** Long enough that a glance after a fling still finds it. */
internal const val INDICATOR_LINGER_MS = 900L

/** In pixels along the track. */
internal data class ScrollThumb(val start: Float, val length: Float)

/**
 * Estimated from the average size of the rows on screen, since a lazy list never measures the rows it has
 * not shown. The library's rows are nearly uniform, so the estimate is close; at either end it is exact.
 * Null when the list fits on screen or has nothing measured yet.
 */
internal fun scrollThumb(firstIndex: Int, firstOffset: Int, averageItem: Float, total: Int, viewport: Float,
    minLength: Float, atStart: Boolean, atEnd: Boolean): ScrollThumb? {
    if (total <= 0 || viewport <= 0f || averageItem <= 0f || (atStart && atEnd)) return null
    val content = averageItem * total
    if (content <= viewport) return null
    val length = (viewport * viewport / content).coerceIn(minOf(minLength, viewport), viewport)
    val fraction = when {
        atStart -> 0f
        atEnd -> 1f
        else -> ((firstIndex * averageItem + firstOffset) / (content - viewport)).coerceIn(0f, 1f)
    }
    return ScrollThumb(fraction * (viewport - length), length)
}

/**
 * Takes no touches of its own ([PulledList] does, through [held] and [dragFraction]) and is invisible
 * to TalkBack, which has its own scroll position.
 */
internal class ScrollIndicator(val state: LazyListState) {
    val shown = Animatable(0f)
    /** Stays shown, however still the list is. */
    var held by mutableStateOf(false)
    /** Where a finger holds the thumb, 0 at the top to 1 at the bottom; overrides the estimate. */
    var dragFraction by mutableStateOf<Float?>(null)

    /** In pixels, with the space after it, over the items on screen. */
    fun averageItem(): Float? {
        val info = state.layoutInfo
        val visible = info.visibleItemsInfo
        return if (visible.isEmpty()) null else visible.sumOf { it.size }.toFloat() / visible.size + info.mainAxisItemSpacing
    }

    /** In pixels, relative to a track inset by [margin] at each end of [height]. */
    fun thumb(height: Float, margin: Float, minLength: Float): ScrollThumb? {
        val average = averageItem() ?: return null
        val track = height - 2 * margin
        val thumb = scrollThumb(state.firstVisibleItemIndex, state.firstVisibleItemScrollOffset, average,
            state.layoutInfo.totalItemsCount, track, minLength,
            atStart = !state.canScrollBackward, atEnd = !state.canScrollForward) ?: return null
        val held = dragFraction ?: return thumb
        return ScrollThumb(held.coerceIn(0f, 1f) * (track - thumb.length), thumb.length)
    }
}

@Composable
internal fun rememberScrollIndicator(state: LazyListState): ScrollIndicator {
    val indicator = remember(state) { ScrollIndicator(state) }
    LaunchedEffect(indicator) {
        snapshotFlow { state.isScrollInProgress || indicator.held }.collectLatest { scrolling ->
            if (scrolling) indicator.shown.animateTo(1f, motionShort())
            else {
                delay(INDICATOR_LINGER_MS)
                indicator.shown.animateTo(0f, motionMedium())
            }
        }
    }
    return indicator
}

/** Read in the draw phase, so scrolling redraws the thumb without recomposing the list. */
internal fun Modifier.scrollIndicator(indicator: ScrollIndicator, color: Color,
    width: Dp = INDICATOR_WIDTH, minLength: Dp = INDICATOR_MIN_LENGTH, topInset: Dp = 0.dp, bottomInset: Dp = 0.dp): Modifier = drawWithContent {
    drawContent()
    val alpha = indicator.shown.value
    if (alpha <= 0f) return@drawWithContent
    val margin = INDICATOR_MARGIN.toPx()
    // The insets are the parts of the list behind a page's bar and glass bars (LocalUnderBars).
    val track = (size.height - topInset.toPx() - bottomInset.toPx()).coerceAtLeast(0f)
    val thumb = indicator.thumb(track, margin, minLength.toPx()) ?: return@drawWithContent
    val width = width.toPx()
    val x = if (layoutDirection == LayoutDirection.Rtl) margin else size.width - margin - width
    drawRoundRect(color, topLeft = Offset(x, topInset.toPx() + margin + thumb.start), size = Size(width, thumb.length),
        cornerRadius = CornerRadius(width / 2), alpha = alpha)
}
