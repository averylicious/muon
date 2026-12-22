package dev.avery.muon

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch

/** Space beside the floating bars at full width. */
internal val FLOAT_MARGIN: Dp = 12.dp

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

// Tabs a second.
private const val DROPLET_FULL_STRETCH = 9f

/** How much of the gap above the tabs is open while they come in: all of it from halfway, so tucking never closes it. */
internal fun tabsGapShare(height: Int, full: Int): Float = if (full <= 0) 0f else (2f * height / full).coerceIn(0f, 1f)

/** The tab under the droplet when it is let go at [place], counted in tabs from the first. */
internal fun droppedTab(place: Float, tabs: Int): Int = place.roundToInt().coerceIn(0, tabs - 1)

/**
 * [tuck] (0 to 1) shortens the tabs and fades their labels away; [only] (0 to 1) also folds every tab
 * but the selected one away. Folded tabs keep their semantics, so TalkBack can still reach them.
 * While mostly folded, activating any tab calls [expand] instead: the one showing is already selected,
 * so selecting it would do nothing. [group] is the glass the bar is part of, which the droplet bends too.
 */
@Composable
internal fun FloatingTabs(labels: List<String>, selected: Int, select: (Int) -> Unit,
    modifier: Modifier = Modifier, look: BarLook = BarLook(), group: BackdropGroup? = null, height: Dp = FLOAT_TAB_HEIGHT_DEFAULT_DP.dp, tuck: Float = 0f, only: Float = 0f,
    expand: () -> Unit = {}, icon: @Composable (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tabHeight = lerp(height, tuckedTabHeight(height), tuck)
    // A weight must stay above zero.
    val folded = (1f - only).coerceAtLeast(0.001f)
    // Counted in tabs, not pixels, so a change of the bar's width moves nothing on its own.
    val place = remember { Animatable(selected.toFloat()) }
    var held by remember { mutableStateOf(false) }
    val settle = motionBounce<Float>(look.bounce)
    LaunchedEffect(selected) { if (!held) place.animateTo(selected.toFloat(), settle) }
    val grip by animateFloatAsState(if (held) 1f else 0f, motionSpatial(), label = "grip")
    val cornerSize = innerCorner(tabHeight + TABS_PADDING * 2, TABS_PADDING, look.round)
    val corner = RoundedCornerShape(cornerSize)
    val dark = colors.background.luminance() < 0.5f
    Surface(color = Color.Transparent, contentColor = colors.onSurface, modifier = modifier.fillMaxWidth()) {
        BoxWithConstraints(Modifier.padding(TABS_PADDING).then(if (look.slide && tuck == 0f) Modifier.slideTabs(labels.size, place, settle,
            hold = { held = it }, select = { if (it != selected) select(it) }) else Modifier)) {
            val width = maxWidth / labels.size
            // A cell's width only while the tabs share the capsule evenly, so it fades as they fold.
            Box(Modifier.offset { IntOffset((width.toPx() * place.value).roundToInt(), 0) }.width(width).height(tabHeight).graphicsLayer {
                alpha = 1f - only
                val stretch = if (place.value == place.targetValue) 0f else (abs(place.velocity) / DROPLET_FULL_STRETCH).coerceAtMost(1f)
                scaleX = 1f + look.bounce * (0.16f * stretch + 0.1f * grip)
                scaleY = 1f + look.bounce * (0.1f * grip - 0.2f * stretch)
            }
                .then(LocalLiquidGlass.current?.let {
                    Modifier.backdropPill(group, cornerSize, 1f - only).background(pillFill(colors.primary, dark), corner).border(pillRim(it, dark), corner)
                } ?: Modifier.background(colors.primary.copy(alpha = 0.16f), corner)))
            Row(Modifier.fillMaxWidth().selectableGroup()) {
                labels.forEachIndexed { index, label ->
                    val chosen = index == selected
                    val labelled = look.labels == TabLabels.All || look.labels == TabLabels.Chosen && chosen
                    val shown by animateFloatAsState(if (labelled) 1f else 0f, motionSpatialFull(), label = "tab label")
                    Column(Modifier.weight(if (chosen) 1f else folded).height(tabHeight)
                        .graphicsLayer { alpha = if (chosen) 1f else 1f - only }.clip(corner)
                        .then(if (labelled) Modifier else Modifier.semantics { contentDescription = label })
                        .selectable(selected = chosen, role = Role.Tab) { if (only > 0.5f) expand() else select(index) },
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        // Over glass the quieter colour is lost on a busy cover; the droplet still marks the chosen tab.
                        val ink = if (chosen || LocalLiquidGlass.current != null) colors.onSurface else colors.onSurfaceVariant
                        CompositionLocalProvider(LocalContentColor provides ink) {
                            icon(index)
                            Text(label, style = MaterialTheme.typography.labelMedium.overGlass(), maxLines = 1, softWrap = false,
                                modifier = (if (labelled) Modifier else Modifier.clearAndSetSemantics {})
                                    .graphicsLayer { alpha = (1f - tuck) * shown }.layout { measurable, constraints ->
                                    val placeable = measurable.measure(constraints)
                                    layout(placeable.width, (placeable.height * (1f - tuck) * shown).roundToInt()) { placeable.place(0, 0) }
                                })
                        }
                    }
                }
            }
        }
    }
}

// Only the tab the droplet is let go on is chosen, as opening every tab it passes would stutter.
@Composable
private fun Modifier.slideTabs(tabs: Int, place: Animatable<Float, AnimationVector1D>, settle: SpringSpec<Float>,
    hold: (Boolean) -> Unit, select: (Int) -> Unit): Modifier {
    val scope = rememberCoroutineScope()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val holding by rememberUpdatedState(hold)
    val choose by rememberUpdatedState(select)
    val spring by rememberUpdatedState(settle)
    return pointerInput(tabs, rtl) {
        val tracker = VelocityTracker()
        var from = 0
        var at = 0f
        fun inTabs(pixels: Float) = (if (rtl) -pixels else pixels) * tabs / size.width.coerceAtLeast(1)
        fun settleOn(tab: Int, speed: Float) {
            holding(false)
            scope.launch { place.animateTo(tab.toFloat(), spring, speed) }
        }
        detectHorizontalDragGestures(
            onDragStart = {
                tracker.resetTracking()
                from = droppedTab(place.targetValue, tabs)
                at = place.value
                holding(true)
            },
            onDragEnd = {
                val tab = droppedTab(at, tabs)
                settleOn(tab, inTabs(tracker.calculateVelocity().x))
                choose(tab)
            },
            onDragCancel = { settleOn(from, 0f) },
        ) { change, amount ->
            tracker.addPosition(change.uptimeMillis, change.position)
            change.consume()
            at = (at + inTabs(amount)).coerceIn(0f, tabs - 1f)
            scope.launch { place.snapTo(at) }
        }
    }
}

/**
 * Tucked without [tuckIn], the tabs narrow under the mini player; with it, they shrink to the current
 * one and the mini player slides down beside them into one row. [tuck] (0 to 1) is read while laying out,
 * and so is [joined] (0 to 1), which closes the [gap] while they are not tucked.
 *
 * Its height stays the untucked stack's, so the lists' end padding ([LocalUnderBars]) never moves while
 * it tucks; the room left above a tucked row has nothing to touch, so taps there reach the list.
 */
@Composable
internal fun FloatingStack(tuck: () -> Float, tuckIn: Boolean, gap: Dp, joined: () -> Float, heights: BarHeights, modifier: Modifier = Modifier,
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
        val apart = gap.roundToPx()
        val gapAtRest = androidx.compose.ui.util.lerp(apart, 0, joined())
        val gapNow = androidx.compose.ui.util.lerp(apart, 0, joinWhile(joined(), t))
        // Square, as it then holds only the current tab's icon.
        val tuckedTabs = tuckedTabHeight(tabHeight) + TABS_PADDING * 2
        val narrowTabs = if (tuckIn) tuckedTabs.toPx() else width * TUCKED_TABS_SHARE
        val tabsWidth = androidx.compose.ui.util.lerp(width.toFloat(), narrowTabs, t).roundToInt()
        val tabsPlaced = measurables.first { it.layoutId == TABS }.measure(Constraints.fixedWidth(tabsWidth))
        val besideTabs = tuckedTabs.roundToPx() + apart
        val miniWidth = if (tuckIn) androidx.compose.ui.util.lerp(width, width - besideTabs, t) else width
        val miniPlaced = measurables.first { it.layoutId == MINI }.measure(Constraints.fixedWidth(miniWidth))
        // No tabs, as on Connect, take no room. Coming in, they take all of it at once, so the lists' end padding settles
        // before they do, while the mini player rides up on the height they have so far.
        val tabsFull = maxOf(tabsPlaced.height, (tabHeight + TABS_PADDING * 2).roundToPx())
        val tabsRoom = if (tabsPlaced.height == 0) 0 else tabsFull
        val gapShare = tabsGapShare(tabsPlaced.height, tabsFull)
        val height = (if (miniPlaced.height > 0) miniPlaced.height + (if (tabsRoom > 0) gapAtRest else 0) else 0) + tabsRoom
        layout(full, height) {
            val tabsY = height - tabsPlaced.height
            tabsPlaced.placeRelative(side + if (tuckIn) 0 else (width - tabsPlaced.width) / 2, tabsY)
            heights.upper = miniPlaced.height
            heights.lower = tabsPlaced.height
            val stackY = tabsY - (gapNow * gapShare).roundToInt() - miniPlaced.height
            val rowY = tabsY + (tabsPlaced.height - miniPlaced.height) / 2
            val miniY = if (tuckIn) androidx.compose.ui.util.lerp(stackY, rowY, t) else stackY
            miniPlaced.placeRelative(side + if (tuckIn) androidx.compose.ui.util.lerp(0, besideTabs, t) else 0, miniY)
            drop?.px = (if (miniPlaced.height > 0) minOf(miniY, tabsY) else tabsY).coerceAtLeast(0)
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
