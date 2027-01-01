package dev.avery.muon

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.roundToInt

/** What opens in place in Settings, from the top. One at a time. */
enum class SettingsFold { Tauon, Bars, NowPlaying, Volume, Lyrics, Storage }

/** A page a step below Settings. */
enum class SettingsPage { Bars, Player }

/** Where Settings was left. Kept above the page, which goes while another tab or a page below it shows. */
@OptIn(ExperimentalMaterial3Api::class)
internal class SettingsPlace(val scroll: ScrollState, val bar: TopAppBarState, open: MutableState<SettingsFold?>, theme: MutableState<Boolean>) {
    var open by open
    /** The rest of Theme, which opens apart from the folds. */
    var themeOpen by theme
    private val spots = SettingsFold.entries.associateWith { FoldSpot() }
    var viewport: LayoutCoordinates? = null

    fun spot(fold: SettingsFold): FoldSpot = spots.getValue(fold)

    fun toggle(fold: SettingsFold) { open = if (open == fold) null else fold }

    /**
     * Brings what [fold] opened on screen, as far as its header allows. [closed] shuts at the same time.
     * [under] is how much of the page the bars cover, and [grows] how much taller an open fold is about to get.
     */
    suspend fun reveal(fold: SettingsFold, closed: SettingsFold?, under: Int, grows: Int = 0) {
        // A fold's full height is known once it has been laid out open.
        withFrameNanos {}
        val page = viewport?.takeIf { it.isAttached } ?: return
        val spot = spot(fold)
        val header = spot.header?.takeIf { it.isAttached } ?: return
        val shut = if (closed != null && closed < fold) spot(closed).body else 0
        val by = foldReveal(page.localPositionOf(header, Offset.Zero).y.roundToInt(), header.size.height + spot.body + grows,
            shut, scroll.value, page.size.height - under)
        if (by > 0) scroll.animateScrollBy(by.toFloat(), motionSpatialFull())
    }
}

internal class FoldSpot {
    var header: LayoutCoordinates? = null
    /** Full height in pixels of what it holds, however far open it is. */
    var body = 0
}

/**
 * How far to scroll so a fold [height] tall, whose top is at [top] on screen, ends above [room]. Never so far
 * that its own header leaves. [shut] is what a fold above it loses: the page is held still for that, but only
 * as far as it is [scrolled].
 */
internal fun foldReveal(top: Int, height: Int, shut: Int, scrolled: Int, room: Int): Int {
    val lands = top - (shut - scrolled).coerceAtLeast(0)
    return (lands + height - room).coerceIn(0, lands.coerceAtLeast(0))
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun rememberSettingsPlace(): SettingsPlace {
    val scroll = rememberSaveable(saver = ScrollState.Saver) { ScrollState(0) }
    val bar = rememberTopAppBarState()
    val open = rememberSaveable { mutableStateOf<SettingsFold?>(null) }
    val theme = rememberSaveable { mutableStateOf(false) }
    return remember(scroll, bar, open, theme) { SettingsPlace(scroll, bar, open, theme) }
}

/** What rows stand on: the page's own ground inside an open fold, a raised one outside. */
internal val LocalRowGround = compositionLocalOf<Color?> { null }

private class CardCorners(private val top: State<Dp>, private val bottom: State<Dp>) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density) =
        RoundedCornerShape(top.value, top.value, bottom.value, bottom.value).createOutline(size, layoutDirection, density)
}

/**
 * One of a stack of cards that open in place. [first] and [last] are the ends of its run: an open card stands
 * apart, so its neighbours end their runs beside it. [control] sits beside the header as its own target;
 * [badge] is only shown. [always] shows under the header, open or not.
 */
@Composable
internal fun FoldCard(icon: String, title: String, supporting: String, open: Boolean, first: Boolean, last: Boolean,
    toggle: () -> Unit, modifier: Modifier = Modifier, spot: FoldSpot? = null, apart: Dp = 0.dp,
    control: (@Composable () -> Unit)? = null, badge: (@Composable () -> Unit)? = null, always: (@Composable () -> Unit)? = null, body: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    val lit = open && always == null
    val gap by animateDpAsState(if (open) apart else 0.dp, motionSpatialFull(), label = "fold gap")
    val top = animateDpAsState(if (first || open) FoldCorner else FoldInnerCorner, motionSpatialFull(), label = "fold top")
    val bottom = animateDpAsState(if (last || open) FoldCorner else FoldInnerCorner, motionSpatialFull(), label = "fold bottom")
    val ground by animateColorAsState(if (lit) colors.secondaryContainer else colors.surfaceContainerHigh, motionMedium(), label = "fold ground")
    val ink = if (lit) colors.onSecondaryContainer else colors.onSurface
    val soft = if (lit) colors.onSecondaryContainer else colors.onSurfaceVariant
    // Beside a badge, large text leaves the title too little room for its words.
    val crowded = LocalDensity.current.fontScale > 1.3f
    Surface(modifier.fillMaxWidth().padding(vertical = gap), shape = remember(top, bottom) { CardCorners(top, bottom) }, color = ground, contentColor = ink) {
        Column {
            Row(Modifier.onPlaced { spot?.header = it }.height(IntrinsicSize.Min), verticalAlignment = Alignment.CenterVertically) {
                Row(Modifier.weight(1f).clickable(role = Role.Button, onClick = toggle)
                    .semantics { stateDescription = if (open) "Open" else "Closed" }
                    .heightIn(min = 76.dp).padding(start = 14.dp, end = 12.dp, top = 12.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    FoldIcon(icon, lit)
                    Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                        Text(title, style = MaterialTheme.typography.titleMedium)
                        Text(supporting, style = MaterialTheme.typography.bodyMedium, color = soft)
                        if (badge != null && crowded) Box(Modifier.padding(top = 4.dp)) { badge() }
                    }
                    if (badge != null && !crowded) badge()
                    else if (badge == null && control == null) {
                        val turn by animateFloatAsState(if (open) 180f else 0f, motionSpatial(), label = "fold arrow")
                        MuonIcon("collapse", Modifier.graphicsLayer { rotationZ = turn })
                    }
                }
                if (control != null) {
                    VerticalDivider(Modifier.padding(vertical = 22.dp), color = colors.outlineVariant)
                    Box(Modifier.padding(horizontal = 14.dp)) { control() }
                }
            }
            if (always != null) CompositionLocalProvider(LocalRowGround provides colors.surface) {
                Box(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp)) { always() }
            }
            AnimatedVisibility(open, enter = expandVertically(motionSpatialFull(), Alignment.Top) + fadeIn(motionMedium()),
                exit = shrinkVertically(motionSpatialFull(), Alignment.Top) + fadeOut(motionMedium())) {
                CompositionLocalProvider(LocalRowGround provides colors.surface) {
                    Column(Modifier.onSizeChanged { spot?.body = it.height }.padding(start = 14.dp, end = 14.dp, top = 2.dp, bottom = 16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp), content = body)
                }
            }
        }
    }
}

@Composable
private fun FoldIcon(icon: String, open: Boolean) {
    val colors = MaterialTheme.colorScheme
    val corner by animateDpAsState(if (open) 15.dp else 22.dp, motionSpatial(), label = "fold icon")
    val ground by animateColorAsState(if (open) colors.primary else colors.surface, motionMedium(), label = "fold icon ground")
    val ink by animateColorAsState(if (open) colors.onPrimary else colors.primary, motionMedium(), label = "fold icon ink")
    CompositionLocalProvider(LocalContentColor provides ink) {
        Box(Modifier.size(44.dp).clip(RoundedCornerShape(corner)).background(ground), contentAlignment = Alignment.Center) { MuonIcon(icon, Modifier.size(22.dp)) }
    }
}

/** Folds of Settings, each kept where the finger is while one above it shuts. */
@Composable
internal fun SettingsFoldCard(place: SettingsPlace, fold: SettingsFold, icon: String, title: String, supporting: String,
    control: (@Composable () -> Unit)? = null, badge: (@Composable () -> Unit)? = null, body: @Composable ColumnScope.() -> Unit) {
    val open = place.open
    val at = SettingsFold.entries.indexOf(fold)
    FoldCard(icon, title, supporting, open == fold, first = at == 0 || open?.ordinal == at - 1,
        last = at == SettingsFold.entries.lastIndex || open?.ordinal == at + 1, toggle = { place.toggle(fold) },
        modifier = Modifier.holdsPage(place, fold), spot = place.spot(fold), apart = FoldGap, control = control, badge = badge, body = body)
}

// In the measure pass, so the page moves in the same frame as the card shrinks: a frame later the fold just
// tapped would shake under the finger.
@Composable
private fun Modifier.holdsPage(place: SettingsPlace, fold: SettingsFold): Modifier {
    val last = remember { intArrayOf(-1) }
    return layout { measurable, constraints ->
        val placed = measurable.measure(constraints)
        val lost = last[0] - placed.height
        last[0] = placed.height
        if (lost > 0) Snapshot.withoutReadObservation {
            if (place.open?.let { it > fold } == true) place.scroll.dispatchRawDelta(-lost.toFloat())
        }
        layout(placed.width, placed.height) { placed.place(0, 0) }
    }
}

@Composable
internal fun coveredByBars(): Int = with(LocalDensity.current) { (LocalUnderBars.current + FoldGap).roundToPx() }

/** Scrolls to what a tap opened. A fold already open when the page appears is left where it was. */
@Composable
internal fun RevealFolds(place: SettingsPlace) {
    val covered by rememberUpdatedState(coveredByBars())
    LaunchedEffect(place) {
        var before = place.open
        snapshotFlow { place.open }.collectLatest { now ->
            val closed = before
            before = now
            if (now != null && now != closed) place.reveal(now, closed, covered)
        }
    }
}

internal val FoldCorner = 26.dp
internal val FoldInnerCorner = 6.dp
internal val FoldGap = 7.dp
