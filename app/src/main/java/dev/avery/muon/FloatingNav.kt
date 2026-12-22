package dev.avery.muon

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.Stable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import kotlin.math.roundToInt

/** Space around the floating capsules at the sides and bottom, and between the mini player and the tabs. */
internal val FLOAT_MARGIN: Dp = 12.dp
internal val FLOAT_GAP: Dp = 8.dp

internal val CAPSULE = RoundedCornerShape(50)

/** A see-through capsule over rows of the same colour has nothing else to tell where it ends. */
@Composable
internal fun capsuleEdge(): BorderStroke = LocalLiquidGlass.current?.let { liquidRim(it, MaterialTheme.colorScheme.background.luminance() < 0.5f) }
    ?: BorderStroke(0.5.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.1f))

/** The capsule's rounded ends would otherwise cut the progress line off. */
internal val FLOAT_PROGRESS_INSET: Dp = 36.dp

private val TABS_PADDING = 6.dp

private val TUCK_SHRINK = 8.dp

private fun tuckedTabHeight(tab: Dp): Dp = maxOf(tab - TUCK_SHRINK, FLOAT_TAB_HEIGHT_MIN_DP.dp)

/** The tabs capsule's share of the width when tucked with Tuck in off. */
private const val TUCKED_TABS_SHARE = 0.62f

/**
 * Unbroken scroll needed to tuck the bars, then to bring them back: well past a resting finger's nudges,
 * under one row. Back is shorter, as hiding the tabs costs more than showing them.
 */
internal val TUCK_DISTANCE: Dp = 48.dp
internal val UNTUCK_DISTANCE: Dp = 32.dp

/**
 * Counts scroll toward the bars' other state; turning back starts the count again. Plain fields, not
 * snapshot state, so a scroll step recomposes nothing unless the bars actually change.
 */
internal class TuckScroll(private val tuckPx: Float, private val untuckPx: Float) {
    /** Pixels scrolled toward the other state so far. */
    var travel = 0f
        private set

    fun reset() { travel = 0f }

    /**
     * [consumedY] and [availableY] are one nested-scroll step in pixels; negative is content moving up,
     * so scrolling down. A threshold of zero or less flips on any step that way.
     */
    fun after(tucked: Boolean, consumedY: Float, availableY: Float): Boolean {
        // Pulled on past the top, where there is nothing left to tuck for.
        if (availableY > 0f) { travel = 0f; return false }
        val toward = if (tucked) consumedY else -consumedY
        if (toward <= 0f) {
            if (consumedY != 0f) travel = 0f
            return tucked
        }
        travel += toward
        if (travel < if (tucked) untuckPx else tuckPx) return tucked
        travel = 0f
        return !tucked
    }
}

/**
 * [tuck] (0 to 1) shortens the tabs and fades their labels away; [only] (0 to 1) also folds every tab
 * but the selected one away. Folded tabs keep their semantics, so TalkBack can still reach them.
 * While mostly folded, activating any tab calls [expand] instead: the one showing is already selected,
 * so selecting it would do nothing.
 */
@Composable
internal fun FloatingTabs(labels: List<String>, selected: Int, color: Color, select: (Int) -> Unit,
    modifier: Modifier = Modifier, height: Dp = FLOAT_TAB_HEIGHT_DEFAULT_DP.dp, tuck: Float = 0f, only: Float = 0f,
    expand: () -> Unit = {}, icon: @Composable (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tabHeight = lerp(height, tuckedTabHeight(height), tuck)
    // A weight must stay above zero.
    val folded = (1f - only).coerceAtLeast(0.001f)
    Surface(color = color, shape = CAPSULE, border = capsuleEdge(), modifier = modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.padding(TABS_PADDING)) {
            val width = maxWidth / labels.size
            val at by animateDpAsState(width * selected, motionSpatial(), label = "droplet")
            // A cell's width only while the tabs share the capsule evenly, so it fades as they fold.
            Box(Modifier.offset(x = at).width(width).height(tabHeight).graphicsLayer { alpha = 1f - only }
                .background(colors.primary.copy(alpha = 0.16f), CAPSULE)
                .then(LocalLiquidGlass.current?.let { Modifier.border(liquidRim(it, colors.background.luminance() < 0.5f), CAPSULE) } ?: Modifier))
            Row(Modifier.fillMaxWidth().selectableGroup()) {
                labels.forEachIndexed { index, label ->
                    val chosen = index == selected
                    Column(Modifier.weight(if (chosen) 1f else folded).height(tabHeight)
                        .graphicsLayer { alpha = if (chosen) 1f else 1f - only }.clip(CAPSULE)
                        .selectable(selected = chosen, role = Role.Tab) { if (only > 0.5f) expand() else select(index) },
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        // Over glass the quieter colour is lost on a busy cover; the droplet still marks the chosen tab.
                        val ink = if (chosen || LocalLiquidGlass.current != null) colors.onSurface else colors.onSurfaceVariant
                        CompositionLocalProvider(LocalContentColor provides ink) {
                            icon(index)
                            Text(label, style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false,
                                modifier = Modifier.graphicsLayer { alpha = 1f - tuck }.layout { measurable, constraints ->
                                    val placeable = measurable.measure(constraints)
                                    layout(placeable.width, (placeable.height * (1f - tuck)).roundToInt()) { placeable.place(0, 0) }
                                })
                        }
                    }
                }
            }
        }
    }
}

/**
 * Tucked without [tuckIn], the tabs narrow under the mini player; with it, they shrink to the current
 * one and the mini player slides down beside them into one row. [tuck] (0 to 1) is read while laying out.
 *
 * Its height stays the untucked stack's, so the lists' end padding ([LocalUnderBars]) never moves while
 * it tucks; the room left above a tucked row has nothing to touch, so taps there reach the list.
 */
@Composable
internal fun FloatingStack(tuck: () -> Float, tuckIn: Boolean, modifier: Modifier = Modifier,
    widthShare: Float = 1f, tabHeight: Dp = FLOAT_TAB_HEIGHT_DEFAULT_DP.dp, drop: BarsDrop? = null,
    mini: @Composable () -> Unit, tabs: @Composable () -> Unit) {
    Layout({
        Box(Modifier.layoutId(MINI)) { mini() }
        Box(Modifier.layoutId(TABS)) { tabs() }
    }, modifier) { measurables, constraints ->
        val full = constraints.maxWidth
        val width = (full * widthShare).roundToInt()
        val side = (full - width) / 2
        val t = tuck().coerceIn(0f, 1f)
        val gap = FLOAT_GAP.roundToPx()
        // Square, as it then holds only the current tab's icon.
        val tuckedTabs = tuckedTabHeight(tabHeight) + TABS_PADDING * 2
        val narrowTabs = if (tuckIn) tuckedTabs.toPx() else width * TUCKED_TABS_SHARE
        val tabsWidth = androidx.compose.ui.util.lerp(width.toFloat(), narrowTabs, t).roundToInt()
        val tabsPlaced = measurables.first { it.layoutId == TABS }.measure(Constraints.fixedWidth(tabsWidth))
        val besideTabs = tuckedTabs.roundToPx() + gap
        val miniWidth = if (tuckIn) androidx.compose.ui.util.lerp(width, width - besideTabs, t) else width
        val miniPlaced = measurables.first { it.layoutId == MINI }.measure(Constraints.fixedWidth(miniWidth))
        val tabsRoom = maxOf(tabsPlaced.height, (tabHeight + TABS_PADDING * 2).roundToPx())
        val height = (if (miniPlaced.height > 0) miniPlaced.height + gap else 0) + tabsRoom
        layout(full, height) {
            val tabsY = height - tabsPlaced.height
            tabsPlaced.placeRelative(side + if (tuckIn) 0 else (width - tabsPlaced.width) / 2, tabsY)
            val stackY = tabsY - gap - miniPlaced.height
            val rowY = tabsY + (tabsPlaced.height - miniPlaced.height) / 2
            val miniY = if (tuckIn) androidx.compose.ui.util.lerp(stackY, rowY, t) else stackY
            miniPlaced.placeRelative(side + if (tuckIn) androidx.compose.ui.util.lerp(0, besideTabs, t) else 0, miniY)
            drop?.px = if (miniPlaced.height > 0) minOf(miniY, tabsY) else tabsY
        }
    }
}

/**
 * How far the floating bars' visible top sits below the top of the room they keep, in pixels. Read only
 * while placing what floats above them, so tucking does not recompose it.
 */
@Stable
internal class BarsDrop { var px by mutableIntStateOf(0) }

internal val LocalBarsDrop = staticCompositionLocalOf { BarsDrop() }

private const val MINI = "mini"
private const val TABS = "tabs"
