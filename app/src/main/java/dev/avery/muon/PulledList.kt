package dev.avery.muon

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.graphics.blur.BlurRadiusSpec
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.text.Normalizer
import kotlin.math.roundToInt

// Wider and longer than the passive thumb, because this one is meant to be grabbed.
private val SCROLLER_WIDTH = 6.dp
private val SCROLLER_MIN_LENGTH = 48.dp
private val SCROLLER_TOUCH = 48.dp
private val BUBBLE = 56.dp

/**
 * The letter a title files under: its first letter, uppercased without accents ("élan" is E), or
 * `#` for a title that starts with a digit or a symbol. Scripts without case, such as CJK, give their
 * first character. A blank title files under `#`.
 */
internal fun sectionLetter(title: String): String {
    val trimmed = title.trim()
    if (trimmed.isEmpty()) return "#"
    val first = String(Character.toChars(trimmed.codePointAt(0)))
    if (!Character.isLetter(first.codePointAt(0))) return "#"
    val base = Normalizer.normalize(first, Normalizer.Form.NFD).filter { Character.getType(it) != Character.NON_SPACING_MARK.toInt() }
    return base.ifEmpty { first }.uppercase(java.util.Locale.ROOT)
}

/** For a list in no alphabetical order: the row's place in it, from 1. */
internal fun placeIn(row: Int): String = (row + 1).toString()

/** The item to put at the top, and how much of it is already past, for a thumb at [fraction] with [visible] items on screen. */
internal fun pulledTo(fraction: Float, total: Int, visible: Float): Float = when {
    fraction >= 1f -> (total - 1).toFloat()
    else -> fraction.coerceAtLeast(0f) * (total - visible)
}.coerceAtLeast(0f)

/** A resized viewport can be shorter than the handle/bubble; pin it at zero in that case. */
internal fun scrollerOffset(center: Float, element: Float, viewport: Float): Float =
    (center - element / 2).coerceIn(0f, (viewport - element).coerceAtLeast(0f))

/** Enough of the lens's colour over the blur to read the letter. */
private const val LENS_TINT = 0.5f
private val LENS_BLUR = 9.dp
private const val LENS_SATURATION = 2f

/**
 * A list with a thumb to pull. Its last [rows] items are what it lists, below any header, and [label] says
 * where a row is: a letter, or a place in the list. [top] is what a bar covers of it.
 */
@Composable
internal fun PulledList(state: LazyListState, rows: Int, label: (Int) -> String, top: Dp = 0.dp, list: @Composable (Modifier) -> Unit) {
    val indicator = rememberScrollIndicator(state)
    // Under see-through bars the list runs on behind them; its thumb stops above.
    val under = LocalUnderBars.current
    Box {
        list(Modifier.scrollIndicator(indicator, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
            width = SCROLLER_WIDTH, minLength = SCROLLER_MIN_LENGTH, topInset = top, bottomInset = under))
        Box(Modifier.matchParentSize().padding(top = top, bottom = under)) { ThumbHandle(indicator, rows, label) }
    }
}

// The handle exists only while the list's thumb is showing, so the rest of the time it takes no touches
// from the rows beneath it. While a finger holds it, it stays where the drag began, because a target that
// moved with the finger would shrink the finger's own movement; the drawn thumb and the bubble follow the
// finger instead. TalkBack already scrolls the list, so it is left out of the accessibility tree.
@Composable
private fun BoxScope.ThumbHandle(indicator: ScrollIndicator, rows: Int, label: (Int) -> String) {
    val active by remember(indicator) { derivedStateOf { indicator.held || indicator.shown.value > 0.01f } }
    if (!active || rows <= 0) return
    BoxWithConstraints(Modifier.matchParentSize()) {
        val density = LocalDensity.current
        val height = constraints.maxHeight.toFloat()
        val margin = with(density) { INDICATOR_MARGIN.toPx() }
        val minLength = with(density) { SCROLLER_MIN_LENGTH.toPx() }
        val touch = with(density) { SCROLLER_TOUCH.toPx() }
        var frozenCenter by remember { mutableStateOf<Float?>(null) }
        var shown by remember { mutableStateOf("") }
        val haptics = LocalHapticFeedback.current
        // The gesture outlives the composition that started it: a rotation changes the height, and a
        // refresh the rows, while a finger may be down.
        val currentHeight by rememberUpdatedState(height)
        val currentRows by rememberUpdatedState(rows)
        val currentLabel by rememberUpdatedState(label)
        fun center(h: Float): Float? = indicator.thumb(h, margin, minLength)?.let { margin + it.start + it.length / 2 }
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        val end = if (rtl) Alignment.TopStart else Alignment.TopEnd
        Box(Modifier.align(end)
            .offset { IntOffset(0, scrollerOffset(frozenCenter ?: center(height) ?: 0f, touch, height).roundToInt()) }
            .size(SCROLLER_TOUCH)
            .clearAndSetSemantics {}
            .pointerInput(indicator) {
                var fraction = 0f
                // Kept through a drag: rows of other heights coming by would move the list under a still finger.
                var average = 1f
                fun top(): Float {
                    val info = indicator.state.layoutInfo
                    return pulledTo(fraction, info.totalItemsCount, (info.viewportEndOffset - info.viewportStartOffset) / average)
                }
                fun labelAt(top: Float) = if (currentRows <= 0) "" else
                    currentLabel((top.toInt() - (indicator.state.layoutInfo.totalItemsCount - currentRows)).coerceIn(0, currentRows - 1))
                fun release() { indicator.held = false; indicator.dragFraction = null; frozenCenter = null }
                detectVerticalDragGestures(
                    onDragStart = {
                        val h = currentHeight
                        val thumb = indicator.thumb(h, margin, minLength)
                        val range = (h - 2 * margin - (thumb?.length ?: 0f)).coerceAtLeast(1f)
                        fraction = ((thumb?.start ?: 0f) / range).coerceIn(0f, 1f)
                        frozenCenter = center(h)
                        average = (indicator.averageItem() ?: 1f).coerceAtLeast(1f)
                        indicator.held = true
                        indicator.dragFraction = fraction
                        shown = labelAt(top())
                    },
                    onDragEnd = { release() },
                    onDragCancel = { release() },
                ) { change, dy ->
                    change.consume()
                    val h = currentHeight
                    val thumb = indicator.thumb(h, margin, minLength)
                    val range = (h - 2 * margin - (thumb?.length ?: 0f)).coerceAtLeast(1f)
                    fraction = (fraction + dy / range).coerceIn(0f, 1f)
                    indicator.dragFraction = fraction
                    val at = top()
                    indicator.state.requestScrollToItem(at.toInt(), ((at - at.toInt()) * average).roundToInt())
                    val next = labelAt(at)
                    // A place changes with every row, too often to feel.
                    if (next != shown && next.isNotEmpty() && !next[0].isDigit()) haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                    shown = next
                }
            })
        if (indicator.held && shown.isNotEmpty()) {
            val colors = MaterialTheme.colorScheme
            val look = glassLook(LocalBarSurface.current, backdropOnThisPhone)
            val tint = when (look) {
                GlassLook.Glass -> LENS_TINT
                GlassLook.Tinted -> TINTED_TINT
                GlassLook.Solid -> 1f
            }
            val bubble = with(density) { BUBBLE.toPx() }
            val gap = with(density) { (SCROLLER_TOUCH + 8.dp).toPx() }
            Box(Modifier.align(end)
                .offset {
                    val x = if (end == Alignment.TopStart) gap else -gap
                    IntOffset(x.roundToInt(), scrollerOffset(center(height) ?: 0f, bubble, height).roundToInt())
                }
                .height(BUBBLE).widthIn(min = BUBBLE)
                .backdropBlur(BlurRadiusSpec.uniform(LENS_BLUR), CircleShape, enabled = look == GlassLook.Glass, saturation = LENS_SATURATION)
                .clip(CircleShape).background(colors.primaryContainer.copy(alpha = tint))
                .padding(horizontal = 12.dp)
                .clearAndSetSemantics {},
                contentAlignment = Alignment.Center) {
                Text(shown, style = MaterialTheme.typography.headlineSmall, color = colors.onPrimaryContainer)
            }
        }
    }
}
