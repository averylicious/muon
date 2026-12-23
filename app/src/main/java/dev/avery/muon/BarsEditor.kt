package dev.avery.muon

import android.os.Build
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.blur.BlurRadiusSpec
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/** The bars as they are being tried out. Nothing is stored until [AppearanceSettings.keepBars]. */
internal data class BarsDraft(val surface: BarSurface, val style: NavBarStyle, val width: Float, val tabHeight: Int, val look: BarLook,
    val glass: LiquidGlass, val tuckIn: Boolean, val systemFloating: Boolean, val systemEdge: Boolean) {
    val floating: Boolean get() = style == NavBarStyle.Floating
    val system: Boolean get() = if (floating) systemFloating else systemEdge

    fun withSystem(on: Boolean) = if (floating) copy(systemFloating = on) else copy(systemEdge = on)
}

/** A size of the floating bars, as a number between [min] and [max] in steps of [step]. */
internal enum class BarDial(val label: String, val min: Float, val max: Float, val step: Float, val unit: String) {
    Width("Width", FLOAT_WIDTH_MIN * 100f, 100f, 1f, "%"),
    Height("Height", FLOAT_TAB_HEIGHT_MIN_DP.toFloat(), FLOAT_TAB_HEIGHT_MAX_DP.toFloat(), 1f, " dp"),
    Corners("Corners", 0f, 100f, 1f, "%"),
    Edge("Edge", BAR_EDGE_DP.first.toFloat(), BAR_EDGE_DP.last.toFloat(), 1f, " dp"),
    Gap("Gap", BAR_GAP_DP.first.toFloat(), BAR_GAP_DP.last.toFloat(), 1f, " dp");

    fun of(draft: BarsDraft): Float = when (this) {
        Width -> draft.width * 100f
        Height -> draft.tabHeight.toFloat()
        Corners -> draft.look.round * 100f
        Edge -> draft.look.edgeDp.toFloat()
        Gap -> draft.look.gapDp.toFloat()
    }

    fun set(draft: BarsDraft, value: Float): BarsDraft {
        val to = ((value / step).roundToInt() * step).coerceIn(min, max)
        return when (this) {
            Width -> draft.copy(width = to / 100f)
            Height -> draft.copy(tabHeight = to.roundToInt())
            Corners -> draft.copy(look = draft.look.copy(round = to / 100f))
            Edge -> draft.copy(look = draft.look.copy(edgeDp = to.roundToInt()))
            Gap -> draft.copy(look = draft.look.copy(gapDp = to.roundToInt()))
        }
    }

    /** What dragging this dial's handle by [dx], [dy] dp adds, where the bars can be [room] dp wide. */
    fun dragged(dx: Float, dy: Float, room: Float): Float = when (this) {
        // The bar is centred, so both its ends move.
        Width -> dx * 2f / room * 100f
        Height, Edge, Gap -> -dy
        Corners -> (dx + dy) * 1.6f
    }
}

internal enum class GlassDial(val label: String, val range: ClosedFloatingPointRange<Float>, val unit: String, private val scale: Float) {
    Bend("Bend", LIQUID_BEND_DP, " dp", 1f), Blur("Blur", LIQUID_BLUR_DP, " dp", 1f), Tint("Tint", LIQUID_TINT, "%", 100f), Shine("Shine", LIQUID_SHINE, "%", 100f);

    fun of(glass: LiquidGlass): Float = when (this) {
        Bend -> glass.bendDp
        Blur -> glass.blurDp
        Tint -> glass.tint
        Shine -> glass.shine
    }

    fun set(glass: LiquidGlass, value: Float): LiquidGlass = when (this) {
        Bend -> glass.copy(bendDp = value)
        Blur -> glass.copy(blurDp = value)
        Tint -> glass.copy(tint = value)
        Shine -> glass.copy(shine = value)
    }

    fun shown(glass: LiquidGlass): String = "${(of(glass) * scale).roundToInt()}$unit"
}

/** The bar surfaces [offered] on this phone, and the one [shown], which is not the chosen one where that can't be drawn. */
internal class BarChoices(val offered: List<BarSurface>, val shown: BarSurface, val frosted: Boolean)

internal fun barChoices(draft: BarsDraft, sdk: Int = Build.VERSION.SDK_INT): BarChoices {
    val liquid = liquidAvailable(draft.style, backdropOnThisPhone)
    return BarChoices(BarSurface.entries.filter { it != BarSurface.Liquid || liquid }, effectiveBarSurface(draft.surface, Expressive.blur, sdk, liquid), frostedAvailable(Expressive.blur, sdk))
}

private enum class LiquidStart(val label: String, val glass: LiquidGlass) {
    Clear("Clear", LiquidGlass.Clear), Soft("Soft", LiquidGlass.Soft), Deep("Deep", LiquidGlass.Deep)
}

private enum class EditorPage(val label: String) { Style("Style"), Shape("Shape"), Glass("Glass"), Behavior("Behavior") }

/** The mini player with the song in it. It fills itself, seen through as much as [tint], and wears what [dress] makes for that colour. */
internal typealias EditedMini = @Composable (tint: Float, floating: Boolean, dress: @Composable (Color) -> Modifier) -> Unit

/** How the editor comes by the app's bars, with their [tab] chosen. They are [taken] from the bottom of the screen about when the page has [arrived], and given back before it closes. */
internal class BarsLoan(val tab: Int, val arrived: Boolean, val taken: Boolean, val take: (Boolean) -> Unit)

/**
 * The bars at their real size, over a stand-in for the library, with their controls. They are the app's own
 * bars, given a [BarsDraft] in place of what is stored. [labels] and [icon] are the tabs', and [mini] is null
 * with no song. With a [loan] they fly here from their place and back; without one, sideways, they are just here.
 */
@Composable
internal fun BarsEditor(appearance: AppearanceSettings, labels: List<String>, icon: @Composable (Int) -> Unit, mini: EditedMini?, loan: BarsLoan?, close: () -> Unit) {
    val stored = remember { appearance.barsDraft() }
    var draft by remember { mutableStateOf(stored) }
    var page by remember { mutableStateOf(EditorPage.Style) }
    var dial by remember { mutableStateOf(BarDial.Width) }
    val flight = remember { Animatable(if (loan == null) 1f else 0f) }
    val grounded by remember { derivedStateOf { flight.value == 0f } }
    val scope = rememberCoroutineScope()
    var leaving by remember { mutableStateOf(false) }
    val lender by rememberUpdatedState(loan)
    LaunchedEffect(Unit) {
        if (loan == null) return@LaunchedEffect
        // The page is opaque by then, which the glass needs, though its slide may still be settling.
        withTimeoutOrNull(LIFT_AFTER_MS) { snapshotFlow { lender?.arrived }.first { it == true } }
        lender?.take(true)
        flight.animateTo(1f, motionBounce(draft.look.bounce))
    }
    DisposableEffect(Unit) { onDispose { lender?.take(false) } }
    fun leave(keep: Boolean) {
        if (leaving) return
        leaving = true
        scope.launch {
            // Straight down: past its place there is only the edge of the screen.
            if (loan != null) flight.animateTo(0f, motionSpatialFull())
            if (keep) appearance.keepBars(draft)
            lender?.take(false)
            // Back in place before the page goes, or they would slide in as if new.
            withFrameNanos {}
            close()
        }
    }
    PredictiveBackHandler(!leaving) { events ->
        try {
            events.collect { if (loan != null) flight.snapTo(1f - BACK_LOWERS * it.progress) }
            leave(keep = false)
        } catch (cancelled: CancellationException) {
            scope.launch { flight.animateTo(1f, motionBounce(draft.look.bounce)) }
            throw cancelled
        }
    }
    val stage: @Composable (Modifier) -> Unit = {
        BarsStage(draft, { draft = it }, dial.takeIf { page == EditorPage.Shape && draft.floating && !leaving }, page == EditorPage.Behavior && !leaving, labels, mini,
            here = loan == null || loan.taken, home = (loan?.tab ?: 0).takeIf { grounded || leaving }, { flight.value }, it, icon)
    }
    val controls: @Composable (Modifier) -> Unit = { BarsControls(draft, { draft = it }, page, { page = it }, dial, { dial = it }, it) }
    // Without the bars' own room, which comes and goes with them.
    val under = if (LocalUnderBars.current > 0.dp) WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding() else 0.dp
    Column(Modifier.fillMaxSize().padding(start = 12.dp, end = 12.dp, top = 8.dp, bottom = under + 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        PreviewHeader("Bars", changed = draft != stored && !leaving, { leave(keep = false) }) { leave(keep = true) }
        BoxWithConstraints(Modifier.weight(1f)) {
            if (maxWidth > maxHeight) Row(Modifier.fillMaxSize(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                stage(Modifier.weight(1f).fillMaxHeight())
                controls(Modifier.weight(1f).align(Alignment.CenterVertically))
            } else Column(Modifier.fillMaxSize(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                // Over the controls, which the bars cross on their way.
                stage(Modifier.weight(1f).fillMaxWidth().zIndex(1f))
                controls(Modifier.fillMaxWidth())
            }
        }
    }
}

/** [close] leaves everything as it was; [apply] can only be reached once something has [changed]. */
@Composable
internal fun PreviewHeader(title: String, changed: Boolean, close: () -> Unit, apply: () -> Unit) =
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        FilledTonalIconButton(onClick = close, modifier = Modifier.semantics { contentDescription = "Cancel" }) { MuonIcon("close") }
        Text(title, style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f).padding(horizontal = 14.dp).semantics { heading() })
        Button(onClick = apply, enabled = changed) { Text("Apply", maxLines = 1, softWrap = false) }
    }

@Composable
private fun BarsControls(draft: BarsDraft, change: (BarsDraft) -> Unit, page: EditorPage, turn: (EditorPage) -> Unit, dial: BarDial, pick: (BarDial) -> Unit,
    modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val choices = barChoices(draft)
    PreviewCard(modifier) {
        PreviewTabs(EditorPage.entries, page, { it.label }, turn)
        when (page) {
            EditorPage.Style -> {
                BarSurfacePictures(draft.glass, draft.floating, choices.offered, choices.shown, choices.frosted) { change(draft.copy(surface = it)) }
                Choices(NavBarStyle.entries, draft.style, ::navBarStyleLabel) { change(draft.copy(style = it)) }
            }
            EditorPage.Shape -> if (!draft.floating) PreviewNote("Docked bars keep one shape", "Use floating bars") { change(draft.copy(style = NavBarStyle.Floating)) }
            else {
                Dials(BarDial.entries, dial, { it.label }, { "${it.of(draft).roundToInt()}${it.unit}" }, pick)
                DialSlider(dial.label, dial.of(draft), dial.min..dial.max) { change(dial.set(draft, it)) }
                Choices(listOf(false, true), draft.look.joined, { if (it) "Joined" else "Separate" }) { change(draft.copy(look = draft.look.copy(joined = it))) }
            }
            EditorPage.Glass -> when {
                choices.shown == BarSurface.Liquid -> {
                    var chosen by remember { mutableStateOf(GlassDial.Bend) }
                    Choices(LiquidStart.entries, LiquidStart.entries.firstOrNull { it.glass == draft.glass }, { it?.label.orEmpty() }) { start -> start?.let { change(draft.copy(glass = it.glass)) } }
                    Dials(GlassDial.entries, chosen, { it.label }, { it.shown(draft.glass) }) { chosen = it }
                    DialSlider(chosen.label, chosen.of(draft.glass), chosen.range) { change(draft.copy(glass = chosen.set(draft.glass, it))) }
                }
                choices.shown == BarSurface.Frosted && backdropOnThisPhone -> SettingsGroup {
                    SettingsRow(index = 0, count = 1, headline = "Android 17 backdrop blur", supporting = "System blur for bars; player stays solid while opening",
                        leading = rowIcon("blur"), trailing = { Switch(checked = draft.system, onCheckedChange = null) },
                        toggled = draft.system, onToggle = { change(draft.withSystem(it)) })
                }
                else -> PreviewNote("${barSurfaceLabel(choices.shown)} has nothing to adjust")
            }
            EditorPage.Behavior -> if (!draft.floating) PreviewNote("Docked bars stay put", "Use floating bars") { change(draft.copy(style = NavBarStyle.Floating)) }
            else {
                FoldLabel("Tab labels")
                Choices(TabLabels.entries, draft.look.labels, { it.label }) { change(draft.copy(look = draft.look.copy(labels = it))) }
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    ToggleTile("Tuck in", draft.tuckIn, Modifier.weight(1f)) { change(draft.copy(tuckIn = it)) }
                    ToggleTile("Slide tabs", draft.look.slide, Modifier.weight(1f)) { change(draft.copy(look = draft.look.copy(slide = it))) }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Bounce", style = MaterialTheme.typography.titleSmall, modifier = Modifier.padding(start = 4.dp, end = 14.dp))
                    DialSlider("Bounce", draft.look.bounce, 0f..1f, Modifier.weight(1f)) { change(draft.copy(look = draft.look.copy(bounce = it))) }
                    Text("${(draft.look.bounce * 100).roundToInt()}%", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                        textAlign = androidx.compose.ui.text.style.TextAlign.End, modifier = Modifier.widthIn(min = 48.dp))
                }
            }
        }
    }
}

@Composable
internal fun PreviewCard(modifier: Modifier, body: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(modifier, shape = RoundedCornerShape(30.dp), color = colors.surfaceContainerHigh) {
        CompositionLocalProvider(LocalRowGround provides colors.surface) {
            Column(Modifier.heightIn(min = CONTROLS_HEIGHT).padding(14.dp), verticalArrangement = Arrangement.spacedBy(12.dp), content = body)
        }
    }
}

// The tallest page's at the usual text size, so the bars above stay where they are from page to page.
private val CONTROLS_HEIGHT = 300.dp

/** Shares the width evenly, up to where wide screens would leave the labels lost. */
@Composable
internal fun <T> PreviewTabs(pages: List<T>, page: T, label: (T) -> String, turn: (T) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Row(Modifier.widthIn(max = 480.dp).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
            pages.forEach {
                ToggleButton(checked = it == page, onCheckedChange = { _ -> turn(it) }, contentPadding = PaddingValues(horizontal = 6.dp),
                    colors = ToggleButtonDefaults.colors(containerColor = Color.Transparent, contentColor = colors.onSurfaceVariant,
                        checkedContainerColor = colors.secondaryContainer, checkedContentColor = colors.onSecondaryContainer),
                    modifier = Modifier.weight(1f).semantics { role = Role.Tab }) { Text(label(it), maxLines = 1, softWrap = false) }
            }
        }
    }
}

@Composable
private fun ColumnScope.PreviewNote(text: String, action: String? = null, act: () -> Unit = {}) =
    Column(Modifier.fillMaxWidth().weight(1f, fill = false).padding(vertical = 28.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text(text, style = MaterialTheme.typography.bodyLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (action != null) FoldButton(action, onClick = act)
    }

// Every value at a glance; the chosen one is what the slider under them, or a handle, changes.
@Composable
private fun <T> Dials(dials: List<T>, chosen: T, label: (T) -> String, value: (T) -> String, pick: (T) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        dials.forEach {
            val on = it == chosen
            Surface(color = if (on) colors.primary else colors.surface, contentColor = if (on) colors.onPrimary else colors.onSurface, shape = RoundedCornerShape(18.dp), modifier = Modifier.weight(1f)) {
                Column(Modifier.selectable(on, role = Role.RadioButton) { pick(it) }.heightIn(min = 58.dp).padding(horizontal = 2.dp), horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                    Text(value(it), style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
                    Text(label(it), style = MaterialTheme.typography.labelMedium, maxLines = 1, softWrap = false)
                }
            }
        }
    }
}

@Composable
private fun DialSlider(name: String, value: Float, range: ClosedFloatingPointRange<Float>, modifier: Modifier = Modifier, change: (Float) -> Unit) =
    Slider(value = value, onValueChange = change, valueRange = range, modifier = modifier.semantics { contentDescription = name })

@Composable
private fun ToggleTile(label: String, on: Boolean, modifier: Modifier, toggle: (Boolean) -> Unit) =
    Surface(color = MaterialTheme.colorScheme.surface, shape = RoundedCornerShape(18.dp), modifier = modifier) {
        Row(Modifier.toggleable(on, role = Role.Switch, onValueChange = toggle).heightIn(min = 58.dp).padding(start = 14.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically) {
            Text(label, style = MaterialTheme.typography.titleSmall, modifier = Modifier.weight(1f))
            Switch(checked = on, onCheckedChange = null)
        }
    }

// [dial] can be dragged on the bars; with [acts] they play what they do on their own. [home] is the tab to have chosen while they come and go.
@Composable
private fun BarsStage(draft: BarsDraft, change: (BarsDraft) -> Unit, dial: BarDial?, acts: Boolean, labels: List<String>, mini: EditedMini?, here: Boolean, home: Int?, flight: () -> Float,
    modifier: Modifier, icon: @Composable (Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val surface = barChoices(draft).shown
    val frosted = frostedGlassOn(surface, sideways = false)
    val liquid = draft.glass.takeIf { surface == BarSurface.Liquid }
    val systemBlur = frosted && (liquid != null || draft.system) && backdropOnThisPhone
    val glass = rememberFrost()
    val frost = glass.takeIf { frosted && !systemBlur }
    val tint = barTint(surface, draft.glass)
    val group = remember { BackdropGroup() }
    val merged = group.takeIf { draft.floating && systemBlur }
    var selected by remember { mutableIntStateOf(home ?: 0) }
    LaunchedEffect(home) { if (home != null) selected = home }
    var tucked by remember { mutableStateOf(false) }
    LaunchedEffect(acts, draft.floating, draft.look.bounce, draft.tuckIn) {
        tucked = false
        while (acts && draft.floating) {
            repeat(labels.size) { delay(ACT_MS); selected = (selected + 1) % labels.size }
            tucked = true
            delay(ACT_MS * 2)
            tucked = false
        }
    }
    val tuck by animateFloatAsState(if (tucked) 1f else 0f, motionSpatialFull(), label = "preview tuck")
    val joined by animateFloatAsState(if (draft.floating && draft.look.joined) 1f else 0f, motionSpatialFull(), label = "preview joined")
    val heights = remember { BarHeights() }
    val round = draft.look.round
    val miniShape = remember(round) { { BarShape(round, BarPart.Upper, joinWhile(joined, tuck)) } }
    val tabsShape = remember(round) { { BarShape(round, BarPart.Lower, joinWhile(joined, tuck)) } }
    val shape = RoundedCornerShape(36.dp)
    val screen = LocalWindowInfo.current.containerSize
    val inset = WindowInsets.navigationBars.getBottom(LocalDensity.current)
    var place by remember { mutableStateOf<Rect?>(null) }
    Box(modifier.onGloballyPositioned { place = it.boundsInWindow() }) {
        LibraryStandIn(Modifier.fillMaxSize().clip(shape).frostSource(frost).border(1.5.dp, colors.outlineVariant, shape))
        // Moved without a fade, which would blank the glass.
        if (here) Box(Modifier.fillMaxSize().graphicsLayer {
            val to = place ?: return@graphicsLayer
            val away = 1f - flight()
            val margins = if (draft.floating) FLOAT_MARGIN.toPx() * 2f else 0f
            translationY = away * (screen.height - inset - to.bottom)
            val grown = 1f + away * ((screen.width - margins) / (to.width - margins) - 1f)
            scaleX = grown
            scaleY = grown
            transformOrigin = TransformOrigin(0.5f, 1f)
        }) { CompositionLocalProvider(LocalLiquidGlass provides liquid) {
            val standIn: EditedMini = { seen, _, dress -> MiniStandIn(dress(colors.surfaceVariant.copy(alpha = seen))) }
            val song = mini ?: standIn
            val tabsColor = colors.surfaceContainer.copy(alpha = tint)
            if (draft.floating) FloatingStack({ tuck }, draft.tuckIn, draft.look.gapDp.dp, { joined }, heights,
                Modifier.align(Alignment.BottomCenter).padding(start = FLOAT_MARGIN, end = FLOAT_MARGIN, bottom = draft.look.edgeDp.dp).backdropGroup(merged, GLASS_BLUR, glass = liquid, dark = dark),
                draft.width, draft.tabHeight.dp,
                mini = {
                    song(tint, true) { color ->
                        Modifier.barClip(miniShape).frostedBehind(frost, frost?.bars, colors.background).backdropMember(merged, miniShape)
                            .barFace(miniShape, heights, color, tabsColor, capsuleEdge())
                    }
                }, tabs = {
                    FloatingTabs(labels, selected, { selected = it }, Modifier.barClip(tabsShape).frostedBehind(frost, frost?.tabs, colors.background).backdropMember(merged, tabsShape)
                        .barFace(tabsShape, heights, tabsColor, tabsColor, capsuleEdge()),
                        look = draft.look, group = merged, height = draft.tabHeight.dp, tuck = tuck, only = if (draft.tuckIn) tuck else 0f, icon = icon)
                })
            else Column(Modifier.align(Alignment.BottomCenter).clip(RoundedCornerShape(bottomStart = 36.dp, bottomEnd = 36.dp)).frostedBehind(frost, frost?.bars, colors.background).backdropBlur(BlurRadiusSpec.uniform(GLASS_BLUR), RectangleShape, enabled = systemBlur)) {
                song(tint, false) { color -> Modifier.background(color, RoundedCornerShape(topStart = MINI_PLAYER_CORNER, topEnd = MINI_PLAYER_CORNER)) }
                ShortNavigationBar(containerColor = colors.background.copy(alpha = tint), windowInsets = WindowInsets(0, 0, 0, 0)) {
                    labels.forEachIndexed { i, label -> ShortNavigationBarItem(selected = i == selected, onClick = { selected = i }, icon = { icon(i) }, label = { Text(label) }) }
                }
            }
        } }
        if (dial != null && here) BarHandle(dial, draft, change, heights)
    }
}

private const val ACT_MS = 900L
private const val LIFT_AFTER_MS = 260L

// How far a Back gesture held to its end lowers the bars towards their place.
private const val BACK_LOWERS = 0.3f

// On the bar where the size it changes shows. The slider does the same for a screen reader.
@Composable
private fun BoxScope.BarHandle(dial: BarDial, draft: BarsDraft, change: (BarsDraft) -> Unit, heights: BarHeights) {
    val colors = MaterialTheme.colorScheme
    val now by rememberUpdatedState(draft)
    val send by rememberUpdatedState(change)
    BoxWithConstraints(Modifier.matchParentSize().clearAndSetSemantics {}) {
        val room = maxWidth - FLOAT_MARGIN * 2
        val across = dial == BarDial.Width
        val grip = if (dial == BarDial.Corners) Modifier.size(16.dp) else if (across) Modifier.size(8.dp, 30.dp) else Modifier.size(30.dp, 8.dp)
        Box(Modifier.align(Alignment.BottomCenter).offset {
            val gap = if (draft.look.joined) 0 else draft.look.gapDp.dp.roundToPx()
            val half = (room * draft.width).roundToPx() / 2
            val edge = draft.look.edgeDp.dp.roundToPx()
            val (x, up) = when (dial) {
                BarDial.Width -> half to edge + heights.lower / 2
                BarDial.Height -> 0 to edge + heights.lower
                BarDial.Corners -> 18.dp.roundToPx() - half to edge + heights.lower + (if (draft.look.joined) heights.upper else 0) - 12.dp.roundToPx()
                BarDial.Edge -> 0 to edge
                BarDial.Gap -> 0 to edge + heights.lower + gap
            }
            IntOffset(x, 24.dp.roundToPx() - up)
        }.size(48.dp).pointerInput(dial) {
            var at = 0f
            detectDragGestures(onDragStart = { at = dial.of(now) }) { event, by ->
                event.consume()
                at = (at + dial.dragged(by.x / density, by.y / density, room.value)).coerceIn(dial.min, dial.max)
                send(dial.set(now, at))
            }
        }, contentAlignment = Alignment.Center) {
            Box(grip.background(colors.primary, RoundedCornerShape(8.dp)).border(2.dp, colors.background, RoundedCornerShape(8.dp)))
        }
        Text("${dial.label} ${dial.of(draft).roundToInt()}${dial.unit}", style = MaterialTheme.typography.labelLarge, color = colors.onPrimary,
            modifier = Modifier.align(Alignment.BottomCenter).offset {
                IntOffset(0, -(draft.look.edgeDp.dp.roundToPx() + heights.lower + draft.look.gapDp.dp.roundToPx() + heights.upper + 18.dp.roundToPx()))
            }.background(colors.primary, RoundedCornerShape(50)).padding(horizontal = 14.dp, vertical = 6.dp))
    }
}

/** A line of text that is not there: placeholders are for what differs from song to song. */
@Composable
internal fun PlaceholderLine(width: Dp, height: Dp, alpha: Float, modifier: Modifier = Modifier) =
    Box(modifier.widthIn(max = width).fillMaxWidth().height(height).background(LocalContentColor.current.copy(alpha = alpha), RoundedCornerShape(50)))

@Composable
private fun MiniStandIn(modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val hills = rememberHillColors()
    CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
        Row(modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp, top = 9.dp, bottom = 9.dp), verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(48.dp).clip(RoundedCornerShape(MINI_COVER_CORNER))) { drawHills(hills, seed = 3, missing = 1f) }
            Column(Modifier.weight(1f).padding(horizontal = 12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                PlaceholderLine(110.dp, 12.dp, 0.85f)
                PlaceholderLine(72.dp, 9.dp, 0.5f)
            }
            Box(Modifier.size(42.dp).background(colors.onSurface, playButtonShape(false)), contentAlignment = Alignment.Center) {
                CompositionLocalProvider(LocalContentColor provides colors.surface) { MuonIcon("play", Modifier.size(20.dp)) }
            }
            Box(Modifier.size(48.dp), contentAlignment = Alignment.Center) { MuonIcon("next") }
        }
    }
}

// Rows until the covers repeat, so the scroll has no seam.
private const val SHELF_ROWS = 4
private const val SHELF_SEC = 40f

// Albums scrolling past under the bars, in Muon's own covers.
@Composable
private fun LibraryStandIn(modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val hills = rememberHillColors()
    val clock = pictureClock()
    Canvas(modifier) {
        drawRect(colors.background)
        val gap = 10.dp.toPx()
        val side = (size.width - 3 * gap) / 2f
        val row = side + 52.dp.toPx()
        val corner = CornerRadius(22.dp.toPx())
        val rolled = clock.value / SHELF_SEC % 1f * SHELF_ROWS * row
        var n = (rolled / row).toInt()
        var y = gap + n * row - rolled
        while (y < size.height) {
            for (column in 0..1) {
                val x = gap + column * (side + gap)
                val cover = Rect(Offset(x, y), Size(side, side))
                clipPath(Path().apply { addRoundRect(RoundRect(cover, corner)) }) {
                    inset(cover.left, cover.top, size.width - cover.right, size.height - cover.bottom) { drawHills(hills, seed = (n % SHELF_ROWS) * 2 + column, missing = 1f) }
                }
                for ((width, height, down, alpha) in CAPTION) drawRoundRect(colors.onSurface, Offset(x + 4.dp.toPx(), cover.bottom + down.dp.toPx()), Size(width.dp.toPx(), height.dp.toPx()),
                    CornerRadius(height.dp.toPx() / 2f), alpha = alpha)
            }
            n++
            y += row
        }
    }
}

private data class Line(val width: Float, val height: Float, val down: Float, val alpha: Float)

private val CAPTION = listOf(Line(104f, 13f, 10f, 0.75f), Line(66f, 9f, 30f, 0.4f))
