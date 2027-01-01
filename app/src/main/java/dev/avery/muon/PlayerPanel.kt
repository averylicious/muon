package dev.avery.muon

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.PressInteraction
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.media3.session.MediaController
import kotlinx.coroutines.flow.collectLatest

/** How the panel was left. Kept above it, as it goes while the phone is upright. [width] is in dp. */
@Stable
internal class PlayerPanelState(view: PanelView = PanelView.Cover, slim: Boolean = false) {
    var view by mutableStateOf(view)
        private set
    var slim by mutableStateOf(slim)
        private set
    var width by mutableFloatStateOf(if (slim) PANEL_SLIM else PANEL_WIDE)
    var held by mutableStateOf(false)
        private set
    internal var speed = 0f
        private set

    /** Lyrics and Up next each open their view, widening a slim panel, and close it again. */
    fun toggle(target: PanelView) {
        view = if (view == target && !slim) PanelView.Cover else target
        slim = false
    }

    fun toggleSlim() { slim = !slim }

    fun hold() { held = true; speed = 0f }

    fun pull(narrower: Float) {
        width = (width - narrower).coerceIn(PANEL_SLIM - 6f, PANEL_WIDE + 11f)
        slim = settlesSlim(width, 0f)
    }

    fun letGo(speed: Float) {
        slim = settlesSlim(width, speed)
        this.speed = -speed
        held = false
    }

    companion object {
        val Saver = listSaver<PlayerPanelState, Any>({ listOf(it.view.name, it.slim) }) { PlayerPanelState(PanelView.valueOf(it[0] as String), it[1] as Boolean) }
    }
}

@Composable
internal fun rememberPlayerPanelState(): PlayerPanelState = rememberSaveable(saver = PlayerPanelState.Saver) { PlayerPanelState() }

// Carries every part from where it is to its place in the next arrangement. The place is worked out anew at each
// width, so under a finger nothing lags; only a change of arrangement takes time.
private class PanelMove(look: PanelLook) {
    private var look by mutableStateOf(look)
    private var from by mutableStateOf<Map<PanelPart, PanelPlace>?>(null)
    private var fromSlim = 0f
    private var way by mutableFloatStateOf(1f)
    private var last: Map<PanelPart, PanelPlace>? = null

    fun slimness(): Float = (if (look == PanelLook.Slim) 1f else 0f).let { fromSlim + (it - fromSlim) * way }.coerceIn(0f, 1f)

    suspend fun to(next: PanelLook) {
        if (next == look) return
        val slim = slimness()
        from = last
        fromSlim = slim
        look = next
        way = 0f
        animate(0f, 1f, animationSpec = motionSpatial()) { value, _ -> way = value }
        from = null
    }

    fun places(width: Float, height: Float, title: Float): Map<PanelPart, PanelPlace> {
        val to = panelPlaces(look, width, height, title)
        val start = from
        val now = if (start == null) to else to.mapValues { (part, end) -> start.getValue(part).toward(end, way) }
        last = now
        val part = pressed ?: return now
        return giveWay(now, part, press.value)
    }

    private var pressed by mutableStateOf<PanelPart?>(null)
    private val press = Animatable(0f)

    suspend fun hold(part: PanelPart) {
        if (pressed != part) press.snapTo(0f)
        pressed = part
        press.animateTo(1f, motionSpatial())
    }

    suspend fun release(part: PanelPart) {
        if (pressed != part) return
        press.animateTo(0f, motionSpatial())
        pressed = null
    }
}

private val PanelShape = RoundedCornerShape(SIDE_PANEL_CORNER)
private val PanelGap = 20.dp
// The handle stands in the middle of the gap, and its touch reaches a little over the list and the panel.
private val HandleReach = 26.dp
private val HandleTouch = 32.dp
private val PanelLyrics = OpenLyrics(LyricsLook.Spotlight, textSp = 17f, restScale = 0.9f, restAlpha = 0.5f, restBlurDp = 0f, clear = 0)

/**
 * The mini player for a phone held sideways: beside the list rather than under it, so the list keeps the
 * whole height. It shows the cover, lyrics or Up next. Its handle narrows it to a strip one way and opens the
 * player the other. Without [open], on Connect, it has no handle and only plays.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PlayerPanel(p: PlaybackUi, position: () -> Long, revision: () -> Int, player: MediaController?, state: PlayerPanelState,
    sheet: PlayerSheet, morph: PlayerMorph, open: (() -> Unit)?, modifier: Modifier = Modifier) {
    val item = p.item ?: return
    val look = if (state.slim) PanelLook.Slim else if (state.view == PanelView.Cover) PanelLook.Cover else PanelLook.List
    val move = remember { PanelMove(look) }
    LaunchedEffect(look) { move.to(look) }
    LaunchedEffect(state.slim, state.held) {
        if (!state.held) animate(state.width, if (state.slim) PANEL_SLIM else PANEL_WIDE, state.speed, motionSpatial()) { value, _ -> state.width = value }
    }
    Box(modifier.layout { measurable, constraints ->
        val reach = HandleReach.roundToPx()
        val wide = state.width.dp.roundToPx()
        val placeable = measurable.measure(Constraints.fixed(wide + reach, constraints.maxHeight))
        val gap = PanelGap.roundToPx()
        layout(wide + gap, placeable.height) { placeable.placeRelative(gap - reach, 0) }
    }) {
        Box(Modifier.fillMaxSize().padding(start = HandleReach).onGloballyPositioned { morph.panel = it })
        Surface(color = MaterialTheme.colorScheme.surfaceVariant, shape = PanelShape, modifier = Modifier.fillMaxSize().padding(start = HandleReach)
            .graphicsLayer { with(morph) { panelInHand() } }.onGloballyPositioned { morph.panelFace = it }.clip(PanelShape).clickable(enabled = player != null && open != null, onClickLabel = "Open Now Playing", onClick = { open?.invoke() })) {
            PanelLayout(move) {
                Box(Modifier.layoutId(PanelPart.Art).then(morph.panelCoverModifier())) {
                    SwipeableArtwork(p, player, revision, Modifier.fillMaxSize())
                    AnimatedVisibility(look == PanelLook.Cover && open != null, Modifier.align(Alignment.BottomEnd), enter = fadeIn(motionMedium()), exit = fadeOut(motionShort())) {
                        FilledIconButton(onClick = { open?.invoke() }, enabled = player != null, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp).padding(6.dp).semantics { contentDescription = "Open Now Playing" },
                            colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.Black.copy(alpha = 0.55f), contentColor = Color.White)) { MuonIcon("expand", Modifier.size(18.dp)) }
                    }
                }
                Column(Modifier.layoutId(PanelPart.Title)) {
                    Text(item.mediaMetadata.title?.toString().orEmpty(), style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(item.mediaMetadata.artist?.toString().orEmpty(), style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                PanelList(p, position, revision, player, state.view.takeUnless { state.slim })
                Box(Modifier.layoutId(PanelPart.Seek)) {
                    SeekControls(item.mediaId, position, p.duration, p.seekable, p.buffering, player, { p.moving }, SeekLook.Panel,
                        SliderDefaults.colors(inactiveTrackColor = panelTonal()))
                }
                PanelButton(move, PanelPart.Previous, "previous", "Previous track", p.previousOrRestart && player != null) { player?.seekToPrevious() }
                PanelPlay(p, position, player, move)
                PanelButton(move, PanelPart.Next, "next", "Next track", p.next && player != null) { player?.seekToNextMediaItem() }
                PanelToggle(move, PanelPart.Lyrics, "lyrics", "Lyrics", !state.slim && state.view == PanelView.Lyrics) { state.toggle(PanelView.Lyrics) }
                PanelToggle(move, PanelPart.Queue, "queue", "Up next", !state.slim && state.view == PanelView.Queue) { state.toggle(PanelView.Queue) }
            }
        }
        AnimatedVisibility(open != null, Modifier.align(Alignment.CenterStart), enter = fadeIn(motionMedium()), exit = fadeOut(motionShort())) {
            PanelHandle(state, sheet, player != null, { open?.invoke() }, Modifier.graphicsLayer { with(morph) { panelInHand(moves = false) } })
        }
    }
}

@Composable
private fun PanelLayout(move: PanelMove, content: @Composable () -> Unit) = Layout(content, Modifier.fillMaxSize()) { measurables, constraints ->
    val width = constraints.maxWidth.toDp().value
    val height = constraints.maxHeight.toDp().value
    fun PanelPlace.box() = Constraints.fixed(this.width.dp.roundToPx(), this.height.dp.roundToPx())
    val title = measurables.first { it.layoutId == PanelPart.Title }.maxIntrinsicHeight(constraints.maxWidth).toDp().value
    val places = move.places(width, height, title)
    val list = panelListPlace(width, height)
    val placed = measurables.map { part -> (places[part.layoutId as? PanelPart] ?: list).let { it to part.measure(it.box()) } }
    layout(constraints.maxWidth, constraints.maxHeight) {
        // What is not placed cannot be reached by a screen reader either.
        for ((at, part) in placed) if (at.shown > 0.01f) part.placeRelativeWithLayer(at.left.dp.roundToPx(), at.top.dp.roundToPx()) {
            alpha = at.shown
            if (at.corners.any { it > 0f }) {
                shape = RoundedCornerShape(at.corners[0].dp, at.corners[1].dp, at.corners[2].dp, at.corners[3].dp)
                clip = true
            }
        }
    }
}

@Composable
private fun PanelList(p: PlaybackUi, position: () -> Long, revision: () -> Int, player: MediaController?, view: PanelView?) =
    AnimatedContent(view, Modifier.layoutId("list"), transitionSpec = {
        (fadeIn(tween(350, 140)) + slideInVertically(motionSpatial()) { it / 8 }) togetherWith fadeOut(tween(140)) using null
    }, label = "panel list") { shown ->
        when (shown) {
            PanelView.Lyrics -> Box(Modifier.fillMaxSize().softEdges()) {
                LyricsScreen(p.item, embedded = true, position = position, playing = p.moving, seek = { player?.seekTo(it) }, look = PanelLyrics) {}
            }
            PanelView.Queue -> UpNextList(player, revision, Modifier.fillMaxSize().softEdges(top = false))
            PanelView.Cover, null -> Unit
        }
    }

// A button keeps to its [PanelPlace]. Material would make it at least 48 dp each way, and the place then cuts its round ends off.
@Composable
private fun AsPlaced(button: @Composable () -> Unit) = CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified, button)

@Composable
private fun pressedIn(move: PanelMove, part: PanelPart): MutableInteractionSource {
    val source = remember { MutableInteractionSource() }
    LaunchedEffect(source, move, part) {
        source.interactions.collectLatest { if (it is PressInteraction.Press) move.hold(part) else if (it is PressInteraction) move.release(part) }
    }
    return source
}

// On covers without much colour the scheme's own tonal container is lost on the panel.
@Composable
private fun panelTonal(): Color = MaterialTheme.colorScheme.run { lerp(secondaryContainer, primary, if (background.luminance() < 0.5f) 0.06f else 0.16f) }

@Composable
private fun PanelButton(move: PanelMove, part: PanelPart, icon: String, label: String, enabled: Boolean, act: () -> Unit) = AsPlaced {
    FilledTonalIconButton(onClick = act, enabled = enabled, interactionSource = pressedIn(move, part), shape = RectangleShape, colors = IconButtonDefaults.filledTonalIconButtonColors(containerColor = panelTonal()),
        modifier = Modifier.layoutId(part).semantics { contentDescription = label }) { MuonIcon(icon) }
}

@Composable
private fun PanelToggle(move: PanelMove, part: PanelPart, icon: String, label: String, on: Boolean, act: () -> Unit) = AsPlaced {
    val colors = MaterialTheme.colorScheme
    FilledTonalIconToggleButton(checked = on, onCheckedChange = { act() }, shape = RectangleShape, interactionSource = pressedIn(move, part),
        colors = IconButtonDefaults.filledTonalIconToggleButtonColors(containerColor = panelTonal(), contentColor = colors.onSecondaryContainer,
            checkedContainerColor = colors.secondary, checkedContentColor = colors.onSecondary),
        modifier = Modifier.layoutId(part).semantics { contentDescription = label }) { MuonIcon(icon) }
}

// A wide button that becomes a cookie inside a ring of the song's progress as the panel narrows.
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PanelPlay(p: PlaybackUi, position: () -> Long, player: MediaController?, move: PanelMove) {
    val colors = MaterialTheme.colorScheme
    val cookie = MaterialShapes.Cookie9Sided.toShape()
    val ringed by remember(move) { derivedStateOf { move.slimness() > 0f } }
    Box(Modifier.layoutId(PanelPart.Play)) {
        FilledIconButton(onClick = { if (p.playing) player?.pause() else player?.play() }, enabled = player != null, shape = RectangleShape, interactionSource = pressedIn(move, PanelPart.Play),
            colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.Transparent, contentColor = colors.onPrimary),
            modifier = Modifier.fillMaxSize().drawWithCache {
                val side = COOKIE.toPx()
                val outline = cookie.createOutline(Size(side, side), layoutDirection, this)
                onDrawBehind {
                    val slim = move.slimness()
                    drawRect(colors.primary, alpha = 1f - slim)
                    if (slim > 0f) rotate(COOKIE_TURN * slim) {
                        translate((size.width - side) / 2f, (size.height - side) / 2f) { drawOutline(outline, colors.primary, alpha = slim) }
                    }
                }
            }.semantics { contentDescription = if (p.playing) "Pause" else "Play" }) { MuonIcon(if (p.playing) "pause" else "play") }
        if (ringed) PanelRing(position, p.duration, Modifier.fillMaxSize().graphicsLayer { alpha = move.slimness() })
    }
}

private val COOKIE = 46.dp
private const val COOKIE_TURN = 80f

/** Only this reads the ticking position. */
@Composable
private fun PanelRing(position: () -> Long, duration: Long, modifier: Modifier) =
    CircularProgressIndicator(progress = { progressFraction(position(), duration) }, modifier = modifier, strokeWidth = 5.dp, trackColor = panelTonal(), gapSize = 0.dp)

// A finger pulling the handle outwards: the panel gets its whole width first, and what is left of the pull opens the player.
private class PanelPull(private val state: PlayerPanelState, private val sheet: PlayerSheet, private val density: Density) {
    private var out = 0f
    private var baseline = 1f
    private var startedAt = -1

    private fun owned() = playerPreviewOwned(sheet.previewing, startedAt, sheet.generation)

    fun begin() { state.hold(); out = 0f; startedAt = -1 }

    /** [outwards] is in pixels. */
    fun move(outwards: Float, canOpen: Boolean) = with(density) {
        val room = (PANEL_WIDE - state.width).coerceAtLeast(0f).dp.toPx()
        if (out <= 0f && (outwards <= room || !canOpen)) return@with state.pull(-outwards.toDp().value)
        if (out <= 0f) state.pull(-room.toDp().value)
        out += if (out <= 0f) outwards - room else outwards
        if (startedAt < 0) { baseline = sheet.position.value; startedAt = sheet.beginPreview() }
        if (owned()) sheet.moveTo(playerSheetDragged(baseline, -out.coerceAtLeast(0f), sheet.travel))
        Unit
    }

    /** [speed] is in pixels a second, outwards. */
    fun end(speed: Float, canOpen: Boolean, open: () -> Unit) = with(density) {
        if (startedAt < 0) return@with state.letGo(-speed.toDp().value)
        val opens = playerPreviewOpens(sheet.previewing, startedAt, sheet.generation, -out, sheetReleaseDistance(sheet.travel, MINI_DRAG_OPEN.toPx()),
            canOpen, -speed, SheetFlick(SHEET_FLICK_DP_PER_SECOND.toPx(), SHEET_FLICK_TRAVEL.toPx()))
        val mine = owned()
        if (mine) sheet.settleTo(if (opens) 0f else 1f, sheetFractionVelocity(-speed, sheet.travel))
        if (opens) open()
        if (mine) sheet.endPreview()
        state.letGo(0f)
    }
}

@Composable
private fun PanelHandle(state: PlayerPanelState, sheet: PlayerSheet, canOpen: Boolean, open: () -> Unit, modifier: Modifier) {
    val density = LocalDensity.current
    val source = remember { MutableInteractionSource() }
    val pull = remember(state, sheet, density) { PanelPull(state, sheet, density) }
    val outwards = if (LocalLayoutDirection.current == LayoutDirection.Rtl) 1f else -1f
    Box(modifier.size(HandleTouch, 72.dp)
        .clickable(interactionSource = null, indication = null, onClickLabel = if (state.slim) "Widen" else "Narrow") { state.toggleSlim() }
        .draggable(rememberDraggableState { pull.move(it * outwards, canOpen) }, Orientation.Horizontal, interactionSource = source,
            onDragStarted = { pull.begin() }, onDragStopped = { pull.end(it * outwards, canOpen, open) })
        .semantics { contentDescription = if (state.slim) "Expand player panel" else "Collapse player panel" }, contentAlignment = Alignment.Center) {
        // The box around it is what is touched.
        CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) { VerticalDragHandle(interactionSource = source) }
    }
}
