package dev.avery.muon

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.SpringSpec
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitHorizontalDragOrCancellation
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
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
import androidx.compose.runtime.derivedStateOf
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
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.launch
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.IconButton
import androidx.compose.runtime.MutableState
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextRange
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.TextFieldValue
import androidx.compose.ui.text.style.TextOverflow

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

/** The untucked tabs capsule's, in pixels. */
internal fun Density.floatingTabsHeight(tab: Dp): Int = tab.roundToPx() + TABS_PADDING.roundToPx() * 2

// Tabs a second.
private const val DROPLET_FULL_STRETCH = 9f

private const val FIELD_FILL = 0.94f

/** How much of the gap above the tabs is open while they come in: all of it from halfway, so tucking never closes it. */
internal fun tabsGapShare(height: Int, full: Int): Float = if (full <= 0) 0f else (2f * height / full).coerceIn(0f, 1f)

/**
 * How wide each tab is. Evenly shared, but the others narrow to [folded] of the [chosen] one's share as the bar tucks.
 * [rest] (0 to 1) shrinks all but tab [field] to an icon's width for a field to stand in it, and [open] (0 to 1)
 * gives that one the whole bar.
 */
internal fun tabWidths(total: Float, tabs: Int, chosen: Int, folded: Float, iconWidth: Float, field: Int, rest: Float, open: Float): List<Float> {
    val shared = total / (1f + (tabs - 1) * folded)
    val even = List(tabs) { if (it == chosen) shared else shared * folded }
    if (rest <= 0f && open <= 0f) return even
    val others = List(tabs) { if (it == field) 0f else androidx.compose.ui.util.lerp(even[it], minOf(iconWidth, total / tabs) * folded, rest) * (1f - open) }
    return List(tabs) { if (it == field) total - others.sum() else others[it] }
}

/** Where the droplet stands at [place], counted in tabs: its start and its width. */
internal fun dropletAt(place: Float, widths: List<Float>): Pair<Float, Float> {
    val from = place.toInt().coerceIn(0, widths.lastIndex)
    val to = (from + 1).coerceAtMost(widths.lastIndex)
    val along = place - from
    val start = widths.take(from).sum() + widths[from] * along
    return start to widths[from] + (widths[to] - widths[from]) * along.coerceIn(0f, 1f)
}

/** The Search tab, which widens into a field when chosen and takes the whole bar once [open]. */
internal class SearchTab(val index: Int, val chosen: Boolean, val open: Boolean, val hint: String, val query: String,
    val onQuery: (String) -> Unit, val submit: (String) -> Unit, val setOpen: (Boolean) -> Unit)

/** The tab under the droplet when it is let go at [place], counted in tabs from the first. */
internal fun droppedTab(place: Float, tabs: Int): Int = place.roundToInt().coerceIn(0, tabs - 1)

// Follows the bar's corner at whatever height the tab has now, so tucking builds no new shape.
private data class TabShape(private val round: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline {
        val tab = with(density) { size.height.toDp() }
        return RoundedCornerShape(innerCorner(tab + TABS_PADDING * 2, TABS_PADDING, round)).createOutline(size, layoutDirection, density)
    }
}

/**
 * [tuck] (0 to 1) shortens the tabs and fades their labels away; with [tuckIn] it also folds every tab
 * but the selected one away. It is read while laying out and drawing only: it moves as a list starts to scroll. Folded tabs keep their semantics, so TalkBack can still reach them.
 * While mostly folded, activating any tab calls [expand] instead: the one showing is already selected,
 * so selecting it would do nothing. [group] is the glass the bar is part of, which the droplet bends too.
 */
@Composable
internal fun FloatingTabs(labels: List<String>, selected: Int, select: (Int) -> Unit,
    modifier: Modifier = Modifier, look: BarLook = BarLook(), group: BackdropGroup? = null, height: Dp = FLOAT_TAB_HEIGHT_DEFAULT_DP.dp, tuck: () -> Float = { 0f }, tuckIn: Boolean = false,
    expand: () -> Unit = {}, search: SearchTab? = null, icon: @Composable (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val tabHeight = { lerp(height, tuckedTabHeight(height), tuck()) }
    val only = { if (tuckIn) tuck() else 0f }
    // Counted in tabs, not pixels, so a change of the bar's width moves nothing on its own.
    val place = remember { Animatable(selected.toFloat()) }
    var held by remember { mutableStateOf(false) }
    val settle = motionBounce<Float>(look.bounce)
    LaunchedEffect(selected) { if (!held) place.animateTo(selected.toFloat(), settle) }
    val grip = animateFloatAsState(if (held) 1f else 0f, motionSpatial(), label = "grip")
    val corner = TabShape(look.round)
    val dark = colors.background.luminance() < 0.5f
    val typing = search?.open == true
    // Opened by a tap on it, so to be typed in, rather than by a shortcut that brings its own words.
    val tapped = remember { mutableStateOf(false) }
    val restUntucked = animateFloatAsState(if (search?.chosen == true) 1f else 0f, motionSpatialFull(), label = "search rest")
    val rest = { restUntucked.value.coerceIn(0f, 1f) * (1f - tuck()) }
    val fieldless by remember(tuck, restUntucked) { derivedStateOf { restUntucked.value.coerceIn(0f, 1f) * (1f - tuck()) == 0f } }
    val openState = animateFloatAsState(if (typing) 1f else 0f, motionSpatialFull(), label = "search open")
    val open = { openState.value.coerceIn(0f, 1f) }
    // What is typed must stay readable over a list, however clear the glass is.
    Surface(color = Color.Transparent, contentColor = colors.onSurface,
        modifier = modifier.fillMaxWidth().drawBehind {
            val alpha = FIELD_FILL * open()
            if (alpha > 0f) drawRect(colors.surfaceContainerHigh, alpha = alpha)
        }) {
        Box(Modifier.padding(TABS_PADDING).then(if (look.slide && !typing) Modifier.slideTabs(labels.size, place, settle,
            enabled = { tuck() == 0f }, hold = { held = it }, select = { if (it != selected) select(it) }) else Modifier)) {
            fun widths(total: Dp, folded: Float) = tabWidths(total.value, labels.size, selected, folded, tabHeight().value, search?.index ?: 0, rest(), open())
            // A cell's width only while the tabs share the capsule evenly, so it fades as they fold.
            Box(Modifier.layout { measurable, constraints ->
                val (start, width) = dropletAt(place.value, widths(constraints.maxWidth.toDp(), 1f))
                val droplet = measurable.measure(Constraints.fixed(width.dp.roundToPx().coerceAtLeast(0), tabHeight().roundToPx()))
                layout(droplet.width, droplet.height) { droplet.placeRelative(start.dp.roundToPx(), 0) }
            }.graphicsLayer {
                // Open, the bar itself is the field.
                alpha = (1f - only()) * (1f - open())
                val stretch = if (place.value == place.targetValue) 0f else (abs(place.velocity) / DROPLET_FULL_STRETCH).coerceAtMost(1f)
                scaleX = 1f + look.bounce * (0.16f * stretch + 0.1f * grip.value)
                scaleY = 1f + look.bounce * (0.1f * grip.value - 0.2f * stretch)
            }
                .then(LocalLiquidGlass.current?.let {
                    Modifier.backdropPill(group, { innerCorner(tabHeight() + TABS_PADDING * 2, TABS_PADDING, look.round) }, { 1f - only() }).background(pillFill(colors.primary, dark), corner).border(pillRim(it, dark), corner)
                } ?: Modifier.background(colors.primary.copy(alpha = 0.16f), corner)))
            Layout({
                labels.forEachIndexed { index, label ->
                    val chosen = index == selected
                    val labelled = look.labels == TabLabels.All || look.labels == TabLabels.Chosen && chosen
                    val shown = animateFloatAsState(if (labelled) 1f else 0f, motionSpatialFull(), label = "tab label")
                    val asField = { if (index == search?.index) rest() else 0f }
                    // Outside the fades: a fully faded part has no name for a screen reader.
                    Box(Modifier.clip(corner)
                        .then(if (typing || labelled && fieldless) Modifier else Modifier.semantics { contentDescription = label })
                        .then(when {
                            typing -> Modifier
                            // A chosen tab offers a screen reader nothing to tap, but this one opens.
                            chosen && index == search?.index -> Modifier.semantics { this.selected = true }.clickable(onClickLabel = "Type a search") {
                                if (only() > 0.5f) expand() else { tapped.value = true; search.setOpen(true) }
                            }
                            else -> Modifier.selectable(selected = chosen, role = Role.Tab) { if (only() > 0.5f) expand() else select(index) }
                        })) {
                    Column(Modifier.fillMaxSize().graphicsLayer { alpha = if (chosen) 1f - asField() else (1f - only()) * (1f - open()) },
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        // Over glass the quieter colour is lost on a busy cover; the droplet still marks the chosen tab.
                        val ink = if (chosen || LocalLiquidGlass.current != null) colors.onSurface else colors.onSurfaceVariant
                        CompositionLocalProvider(LocalContentColor provides ink) {
                            icon(index)
                            Text(label, style = MaterialTheme.typography.labelMedium.overGlass(), maxLines = 1, softWrap = false,
                                modifier = (if (labelled && fieldless) Modifier else Modifier.clearAndSetSemantics {})
                                    .graphicsLayer { alpha = (1f - tuck()) * shown.value * (1f - rest()) }.layout { measurable, constraints ->
                                    val placeable = measurable.measure(constraints)
                                    layout(placeable.width, (placeable.height * (1f - tuck()) * shown.value * (1f - rest())).roundToInt()) { placeable.place(0, 0) }
                                })
                        }
                    }
                    if (search != null && index == search.index && !fieldless) SearchField(search, open, tapped, Modifier.fillMaxSize().graphicsLayer { alpha = asField() })
                    }
                }
            }, Modifier.fillMaxWidth().selectableGroup()) { tabs, constraints ->
                val cells = widths(constraints.maxWidth.toDp(), (1f - only()).coerceAtLeast(0f))
                val high = tabHeight().roundToPx()
                val placed = tabs.mapIndexed { i, tab -> tab.measure(Constraints.fixed(cells[i].dp.roundToPx().coerceAtLeast(0), high)) }
                layout(constraints.maxWidth, high) {
                    var x = 0
                    placed.forEach { it.placeRelative(x, 0); x += it.width }
                }
            }
        }
    }
}

@Composable
private fun SearchField(search: SearchTab, open: () -> Float, tapped: MutableState<Boolean>, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val focus = remember { FocusRequester() }
    val style = MaterialTheme.typography.bodyLarge.copy(color = colors.onSurface).overGlass()
    CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
        Row(modifier, verticalAlignment = Alignment.CenterVertically) {
            if (!search.open) {
                // The tab under it takes the tap.
                Box(Modifier.padding(start = 18.dp, end = 12.dp)) { MuonIcon("search", Modifier.size(22.dp)) }
                Text(search.query.ifBlank { "Search" }, Modifier.weight(1f).padding(end = 18.dp).clearAndSetSemantics {}, style = style, maxLines = 1,
                    overflow = TextOverflow.Ellipsis)
                return@Row
            }
            IconButton(onClick = { search.setOpen(false) }, modifier = Modifier.semantics { contentDescription = "Back" }) { MuonIcon("back") }
            // Reopened with words in it, the cursor stands after them.
            var typed by remember { mutableStateOf(TextFieldValue(search.query, TextRange(search.query.length))) }
            if (typed.text != search.query) typed = TextFieldValue(search.query, TextRange(search.query.length))
            BasicTextField(typed, { typed = it; if (it.text != search.query) search.onQuery(it.text) }, Modifier.weight(1f).focusRequester(focus).semantics { contentDescription = search.hint },
                singleLine = true, textStyle = style, cursorBrush = SolidColor(colors.primary),
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search), keyboardActions = KeyboardActions(onSearch = { search.submit(search.query) }),
                decorationBox = { field ->
                    Box(contentAlignment = Alignment.CenterStart) {
                        if (search.query.isEmpty()) Text(search.hint, Modifier.clearAndSetSemantics {}.graphicsLayer { alpha = open() },
                            style = style.copy(color = colors.onSurfaceVariant), maxLines = 1, overflow = TextOverflow.Ellipsis)
                        field()
                    }
                })
            if (search.query.isNotEmpty()) IconButton(onClick = { search.onQuery("") },
                modifier = Modifier.semantics { contentDescription = "Clear search" }) { MuonIcon("close") }
        }
    }
    LaunchedEffect(search.open) { if (search.open && tapped.value) focus.requestFocus(); tapped.value = false }
}

// Only the tab the droplet is let go on is chosen, as opening every tab it passes would stutter.
@Composable
private fun Modifier.slideTabs(tabs: Int, place: Animatable<Float, AnimationVector1D>, settle: SpringSpec<Float>,
    enabled: () -> Boolean, hold: (Boolean) -> Unit, select: (Int) -> Unit): Modifier {
    val scope = rememberCoroutineScope()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val canSlide by rememberUpdatedState(enabled)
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
        awaitEachGesture {
            val down = awaitFirstDown(requireUnconsumed = false)
            if (!canSlide()) return@awaitEachGesture
            var overSlop = 0f
            val start = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                change.consume()
                overSlop = over
            } ?: return@awaitEachGesture
            tracker.resetTracking()
            tracker.addPosition(down.uptimeMillis, down.position)
            from = droppedTab(place.targetValue, tabs)
            at = place.value
            holding(true)
            tracker.addPosition(start.uptimeMillis, start.position)
            at = (at + inTabs(overSlop)).coerceIn(0f, tabs - 1f)
            scope.launch { place.snapTo(at) }
            var lifted = false
            while (true) {
                val change = awaitHorizontalDragOrCancellation(start.id) ?: break
                tracker.addPosition(change.uptimeMillis, change.position)
                if (change.changedToUpIgnoreConsumed()) { lifted = true; break }
                val dx = change.positionChange().x
                change.consume()
                at = (at + inTabs(dx)).coerceIn(0f, tabs - 1f)
                scope.launch { place.snapTo(at) }
            }
            if (lifted) {
                val tab = droppedTab(at, tabs)
                settleOn(tab, inTabs(tracker.calculateVelocity().x))
                choose(tab)
            } else {
                settleOn(from, 0f)
            }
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
        // Rounded as the tabs' own padding is. A pixel less than they stand at rest, and starting to tuck would change the lists' end
        // padding, which composes the whole page again.
        val tabsFull = maxOf(tabsPlaced.height, floatingTabsHeight(tabHeight))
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
