package dev.avery.muon

import android.content.SharedPreferences
import androidx.compose.foundation.BorderStroke
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp

internal val BAR_EDGE_DP = 0..28
internal const val BAR_EDGE_STEP_DP = 2
internal val BAR_GAP_DP = 2..20

enum class TabLabels(val label: String) { All("All"), Chosen("Current"), None("None") }

/**
 * The floating bars' shape and motion. [round] and [bounce] run from 0 to 1; at a [round] of 1 a bar's ends
 * are half circles. [edgeDp] is the room under the bars and [gapDp] the room between them.
 */
data class BarLook(val round: Float = 1f, val edgeDp: Int = 12, val gapDp: Int = 8, val labels: TabLabels = TabLabels.All,
    val joined: Boolean = false, val slide: Boolean = true, val bounce: Float = 0.6f) {
    fun bounded() = copy(round = if (round.isNaN()) 1f else round.coerceIn(0f, 1f), edgeDp = edgeDp.coerceIn(BAR_EDGE_DP),
        gapDp = gapDp.coerceIn(BAR_GAP_DP), bounce = if (bounce.isNaN()) 0.6f else bounce.coerceIn(0f, 1f))
}

internal fun SharedPreferences.barLook(): BarLook {
    val usual = BarLook()
    return BarLook(getFloat("bar_round", usual.round), getInt("bar_edge", usual.edgeDp), getInt("bar_gap", usual.gapDp),
        TabLabels.entries.firstOrNull { it.name == getString("bar_labels", null) } ?: usual.labels,
        getBoolean("bar_joined", usual.joined), getBoolean("bar_slide", usual.slide), getFloat("bar_bounce", usual.bounce)).bounded()
}

internal fun SharedPreferences.saveBarLook(look: BarLook) = edit().putFloat("bar_round", look.round).putInt("bar_edge", look.edgeDp)
    .putInt("bar_gap", look.gapDp).putString("bar_labels", look.labels.name).putBoolean("bar_joined", look.joined)
    .putBoolean("bar_slide", look.slide).putFloat("bar_bounce", look.bounce).apply()

internal val LEAST_BAR_CORNER = 12.dp
private val JOINED_CORNER = 24.dp

/** [height] and [least], the radius at a [round] of 0, in the same unit as the result. */
internal fun barRadius(height: Float, round: Float, least: Float): Float = (height / 2f).let { half -> minOf(half, lerp(least, half, round)) }

/** Follows the bar's own corner round, [inset] inside it. */
internal fun innerCorner(barHeight: Dp, inset: Dp, round: Float): Dp =
    maxOf(barRadius(barHeight.value, round, LEAST_BAR_CORNER.value) - inset.value, 8f).dp

/** Joined bars come apart early in the fold, before they pass each other. */
internal fun joinWhile(joined: Float, tuck: Float): Float = joined * (1f - 2.5f * tuck).coerceIn(0f, 1f)

internal enum class BarPart { Upper, Lower }

/** One floating bar. At a [join] of 1 the two bars make a single pane, so the corners where they meet are square. */
internal data class BarShape(val round: Float, val part: BarPart, val join: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(rect(size, density.density))

    fun rect(size: Size, density: Float): RoundRect {
        val own = barRadius(size.height, round, LEAST_BAR_CORNER.value * density)
        val outer = CornerRadius(lerp(own, (LEAST_BAR_CORNER.value + JOINED_CORNER.value * round) * density, join))
        val inner = CornerRadius(lerp(own, 0f, join))
        val (top, bottom) = if (part == BarPart.Upper) outer to inner else inner to outer
        return RoundRect(Rect(0f, 0f, size.width, size.height), top, top, bottom, bottom)
    }
}

/** The bars' heights in pixels, written while placing them and read only while drawing. */
@Stable
internal class BarHeights {
    var upper by mutableIntStateOf(0)
    var lower by mutableIntStateOf(0)
}

/** Clips to [shape], which is read outside composition, so a fold recomposes nothing for it. */
internal fun Modifier.barClip(shape: () -> Shape): Modifier = graphicsLayer {
    this.shape = shape()
    clip = true
}

/**
 * Fills the bar and draws its rim, inside [barClip]. Joined, the rim runs round both bars, so each draws
 * its part of the whole one, and the upper bar's colour melts into [below], the lower one's.
 */
internal fun Modifier.barFace(shape: () -> BarShape, heights: BarHeights, color: Color, below: Color, rim: BorderStroke): Modifier =
    drawWithContent {
        val bar = shape()
        if (bar.part == BarPart.Lower || bar.join == 0f) drawRect(color)
        else drawRect(Brush.verticalGradient(0.45f to color, 1f to androidx.compose.ui.graphics.lerp(color, below, bar.join)))
        drawContent()
        val other = bar.join * if (bar.part == BarPart.Upper) heights.lower else heights.upper
        val whole = Size(size.width, size.height + other)
        translate(top = if (bar.part == BarPart.Lower) -other else 0f) {
            // The outer half of the line is clipped away.
            drawOutline(Outline.Rounded(bar.rect(size, density).stretched(whole, bar)), rim.brush, style = Stroke(rim.width.toPx() * 2f))
        }
    }

private fun RoundRect.stretched(whole: Size, bar: BarShape): RoundRect {
    val outer = if (bar.part == BarPart.Upper) topLeftCornerRadius else bottomLeftCornerRadius
    val inner = if (bar.part == BarPart.Upper) bottomLeftCornerRadius else topLeftCornerRadius
    // Past the other bar's far edge, where that bar draws the corner itself.
    val far = CornerRadius(lerp(inner.x, outer.x, bar.join))
    val (top, bottom) = if (bar.part == BarPart.Upper) outer to far else far to outer
    return RoundRect(Rect(0f, 0f, whole.width, whole.height), top, top, bottom, bottom)
}
