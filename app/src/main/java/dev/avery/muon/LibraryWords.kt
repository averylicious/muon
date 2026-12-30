package dev.avery.muon

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsFocusedAsState
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** An unchosen word's share of its full size. */
internal const val WORD_SMALL = 2f / 3f
private const val WORD_QUIET = 0.7f
private const val WORD_SQUEEZE = 0.84f
private val WORD_GAP = 17.dp
private val WORD_HEIGHT = 48.dp

// In line with the greeting above, which Material's bar insets this much.
private val WORD_INSET = 16.dp

// Each word moves this much later than the one nearer the tap, so a nudge runs along the row.
private const val WORD_NUDGE_MILLIS = 38L

private val WordMove = spring<Float>(dampingRatio = 0.55f, stiffness = 300f)
// Looser across than up, so a word stretches as it lands.
private val WordStretch = spring<Float>(dampingRatio = 0.38f, stiffness = 250f)
private val WordGrow = spring<Float>(dampingRatio = 0.5f, stiffness = 520f)

/** Where each word starts, from the first one's edge, with [chosen] at its full width and the others at [WORD_SMALL] of theirs. */
internal fun wordStarts(widths: List<Float>, chosen: Int, gap: Float): List<Float> =
    widths.indices.runningFold(0f) { at, i -> at + shownWidth(widths, i, chosen) + gap }.dropLast(1)

internal fun wordsWidth(widths: List<Float>, chosen: Int, gap: Float): Float =
    widths.indices.sumOf { shownWidth(widths, it, chosen).toDouble() }.toFloat() + gap * (widths.size - 1)

private fun shownWidth(widths: List<Float>, i: Int, chosen: Int) = if (i == chosen) widths[i] else widths[i] * WORD_SMALL

private class Word(val chosen: TextLayoutResult, val quiet: TextLayoutResult, at: Float, on: Boolean) {
    val at = Animatable(at)
    val wide = Animatable(if (on) 1f else 0f)
    val tall = Animatable(if (on) 1f else 0f)
    val ink = Animatable(if (on) 1f else 0f)
}

/**
 * The Library's views as words, the chosen one largest. Each word is laid out once and only scaled and moved,
 * so a tap costs no text layout while it plays. Words that don't fit scroll, with the chosen one kept in view.
 */
@Composable
internal fun LibraryWords(view: LibraryView, views: List<LibraryView>, choose: (LibraryView) -> Unit, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val measurer = rememberTextMeasurer()
    val style = MaterialTheme.typography.headlineLarge.copy(fontSize = 30.sp, fontWeight = FontWeight.Bold)
    val gap = with(density) { WORD_GAP.toPx() }
    val inset = with(density) { WORD_INSET.toPx() }
    val chosen = views.indexOf(view).coerceAtLeast(0)
    val words = remember(views, style, density) {
        val layouts = views.map { measurer.measure(it.name, style, softWrap = false, maxLines = 1) }
        val starts = wordStarts(layouts.map { it.size.width.toFloat() }, chosen, gap)
        views.mapIndexed { i, word ->
            Word(layouts[i], measurer.measure(word.name, style.copy(fontWeight = FontWeight.SemiBold), softWrap = false, maxLines = 1),
                starts[i], i == chosen)
        }
    }
    val widths = remember(words) { words.map { it.chosen.size.width.toFloat() } }
    BoxWithConstraints(modifier) {
        val scroll = rememberScrollState()
        // The widest of all choices, so the row's end doesn't jump when the choice changes.
        val content = views.indices.maxOf { wordsWidth(widths, it, gap) } + inset * 2
        val room = constraints.maxWidth.toFloat()
        LaunchedEffect(words, chosen, room) {
            val starts = wordStarts(widths, chosen, gap)
            words.forEachIndexed { i, word ->
                val on = if (i == chosen) 1f else 0f
                launch { delay(abs(i - chosen) * WORD_NUDGE_MILLIS); word.at.animateTo(starts[i], WordMove) }
                launch { word.wide.animateTo(on, WordStretch) }
                launch { word.tall.animateTo(on, WordGrow) }
                launch { word.ink.animateTo(on, tween(200)) }
            }
            scroll.animateScrollTo((inset + starts[chosen] + widths[chosen] / 2 - room / 2).roundToInt().coerceAtLeast(0), WordMove)
        }
        Box(Modifier.horizontalScroll(scroll, enabled = content > room).width(with(density) { content.toDp() }).height(WORD_HEIGHT).selectableGroup()) {
            views.forEachIndexed { i, choice ->
                val shown = with(density) { (shownWidth(widths, i, chosen) + gap).toDp() }
                // The offline songs have no playlists.
                WordButton(words[i], choice.name, selected = i == chosen, gap, (if (choice == LibraryView.Playlists) Modifier.swapOwn() else Modifier.swapShared())
                    .offset { IntOffset((inset + words[i].at.value - gap / 2).roundToInt(), 0) }.width(shown)) { choose(choice) }
            }
        }
    }
}

@Composable
private fun WordButton(word: Word, name: String, selected: Boolean, gap: Float, modifier: Modifier, choose: () -> Unit) {
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    val focused by press.collectIsFocusedAsState()
    val squeeze by animateFloatAsState(if (pressed) WORD_SQUEEZE else 1f, if (pressed) tween(110) else WordGrow, label = "word press")
    val color = MaterialTheme.colorScheme.onSurface
    val ring = MaterialTheme.colorScheme.secondary
    Box(modifier.height(WORD_HEIGHT)
        // One choice of several, so it reads as a radio button. The squeeze stands in for a ripple.
        .selectable(selected, press, indication = null, role = Role.RadioButton, onClick = choose)
        .semantics { text = AnnotatedString(name) }
        .drawBehind {
            if (focused) drawRoundRect(ring, cornerRadius = CornerRadius(12.dp.toPx()), style = Stroke(2.dp.toPx()))
            val mirrored = layoutDirection == LayoutDirection.Rtl
            val across = lerp(WORD_SMALL, 1f, word.wide.value)
            val up = lerp(WORD_SMALL, 1f, word.tall.value)
            val full = word.chosen.size
            val left = if (mirrored) size.width - gap / 2 - full.width else gap / 2
            val edge = if (mirrored) full.width.toFloat() else 0f
            val baseline = word.chosen.firstBaseline
            translate(left, (size.height - full.height) / 2) {
                // From the shown word's own middle, for the finger; then from its baseline and leading edge, for its size.
                scale(squeeze, Offset(lerp(edge, full.width - edge, across / 2), baseline * 0.7f)) {
                    scale(across, up, Offset(edge, baseline)) {
                        val ink = word.ink.value
                        // The two weights differ in width. Both are drawn as wide as each other on the way, or the word is seen double.
                        val wide = lerp(word.quiet.size.width.toFloat(), full.width.toFloat(), ink)
                        if (ink < 1f) scale(wide / word.quiet.size.width, 1f, Offset(edge, baseline)) {
                            val start = if (mirrored) (full.width - word.quiet.size.width).toFloat() else 0f
                            drawText(word.quiet, color, Offset(start, 0f), alpha = WORD_QUIET * (1f - ink))
                        }
                        if (ink > 0f) scale(wide / full.width, 1f, Offset(edge, baseline)) { drawText(word.chosen, color, alpha = ink) }
                    }
                }
            }
        })
}
