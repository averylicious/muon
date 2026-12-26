package dev.avery.muon

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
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
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import java.text.Normalizer
import kotlin.math.roundToInt

/** The A–Z thumb is wider and longer than the passive one, because it is meant to be grabbed. */
internal val SCROLLER_WIDTH = 6.dp
internal val SCROLLER_MIN_LENGTH = 48.dp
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

internal fun scrollerIndex(fraction: Float, count: Int): Int =
    if (count <= 0) 0 else (fraction.coerceIn(0f, 1f) * (count - 1)).roundToInt()

/** A resized viewport can be shorter than the handle/bubble; pin it at zero in that case. */
internal fun scrollerOffset(center: Float, element: Float, viewport: Float): Float =
    (center - element / 2).coerceIn(0f, (viewport - element).coerceAtLeast(0f))

/** Enough of the lens's colour over the blur to read the letter. */
private const val LENS_TINT = 0.5f
private val LENS_BLUR = 9.dp
private const val LENS_SATURATION = 2f

/**
 * The handle exists only while the list's thumb is showing, so the rest of the time it takes no touches
 * from the rows beneath it. While a finger holds it, it stays where the drag began, because a target that
 * moved with the finger would shrink the finger's own movement; the drawn thumb and the bubble follow the
 * finger instead. TalkBack already scrolls the list, so it is left out of the accessibility tree.
 */
@Composable
internal fun BoxScope.AlphabetScroller(indicator: ScrollIndicator, count: Int, section: (Int) -> String) {
    val active by remember(indicator) { derivedStateOf { indicator.held || indicator.shown.value > 0.01f } }
    if (!active || count <= 0) return
    val density = LocalDensity.current
    val margin = with(density) { INDICATOR_MARGIN.toPx() }
    val minLength = with(density) { SCROLLER_MIN_LENGTH.toPx() }
    val touch = with(density) { SCROLLER_TOUCH.toPx() }
    val heightHolder = remember { FloatArray(1) }
    var frozenCenter by remember { mutableStateOf<Float?>(null) }
    var letter by remember { mutableStateOf("") }
    val haptics = LocalHapticFeedback.current
    val currentCount by rememberUpdatedState(count)
    val currentSection by rememberUpdatedState(section)
    fun center(h: Float): Float? = indicator.thumb(h, margin, minLength)?.let { margin + it.start + it.length / 2 }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val end = if (rtl) Alignment.TopStart else Alignment.TopEnd
    // Measured directly instead of BoxWithConstraints so greeting-fold height changes skip subcomposition.
    Box(Modifier.matchParentSize().layout { measurable, constraints ->
        heightHolder[0] = constraints.maxHeight.toFloat()
        val placed = measurable.measure(constraints)
        layout(placed.width, placed.height) { placed.place(0, 0) }
    }) {
        Box(Modifier.align(end)
            .offset {
                val h = heightHolder[0]
                IntOffset(0, scrollerOffset(frozenCenter ?: center(h) ?: 0f, touch, h).roundToInt())
            }
            .size(SCROLLER_TOUCH)
            .clearAndSetSemantics {}
            .pointerInput(indicator) {
                var fraction = 0f
                fun release() { indicator.held = false; indicator.dragFraction = null; frozenCenter = null }
                detectVerticalDragGestures(
                    onDragStart = {
                        val h = heightHolder[0]
                        val thumb = indicator.thumb(h, margin, minLength)
                        val range = (h - 2 * margin - (thumb?.length ?: 0f)).coerceAtLeast(1f)
                        fraction = ((thumb?.start ?: 0f) / range).coerceIn(0f, 1f)
                        frozenCenter = center(h)
                        indicator.held = true
                        indicator.dragFraction = fraction
                        letter = currentSection(scrollerIndex(fraction, currentCount))
                    },
                    onDragEnd = { release() },
                    onDragCancel = { release() },
                ) { change, dy ->
                    change.consume()
                    val h = heightHolder[0]
                    val thumb = indicator.thumb(h, margin, minLength)
                    val range = (h - 2 * margin - (thumb?.length ?: 0f)).coerceAtLeast(1f)
                    fraction = (fraction + dy / range).coerceIn(0f, 1f)
                    indicator.dragFraction = fraction
                    val index = scrollerIndex(fraction, currentCount)
                    indicator.state.requestScrollToItem(index)
                    val next = currentSection(index)
                    if (next != letter && next.isNotEmpty()) haptics.performHapticFeedback(HapticFeedbackType.SegmentFrequentTick)
                    letter = next
                }
            })
        if (indicator.held && letter.isNotEmpty()) {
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
                    val h = heightHolder[0]
                    val x = if (end == Alignment.TopStart) gap else -gap
                    IntOffset(x.roundToInt(), scrollerOffset(center(h) ?: 0f, bubble, h).roundToInt())
                }
                .size(BUBBLE)
                .backdropBlur(BlurRadiusSpec.uniform(LENS_BLUR), CircleShape, enabled = look == GlassLook.Glass, saturation = LENS_SATURATION)
                .clip(CircleShape).background(colors.primaryContainer.copy(alpha = tint))
                .clearAndSetSemantics {},
                contentAlignment = Alignment.Center) {
                Text(letter, style = MaterialTheme.typography.headlineSmall, color = colors.onPrimaryContainer)
            }
        }
    }
}
