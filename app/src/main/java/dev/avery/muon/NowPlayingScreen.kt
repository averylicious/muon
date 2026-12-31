package dev.avery.muon

import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.width
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.PointerInputScope
import androidx.compose.ui.input.pointer.positionChange
import kotlin.math.abs
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.sp
import androidx.media3.common.MediaItem
import kotlinx.coroutines.CoroutineScope
import androidx.compose.runtime.snapshotFlow
import androidx.compose.material3.FilledTonalIconButton
import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.BoundsTransform
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.GraphicsContext
import androidx.compose.ui.graphics.RenderEffect
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.CompositingStrategy as LayerCompositing
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireGraphicsContext
import androidx.compose.ui.unit.IntSize
import kotlin.math.ceil
import kotlin.math.roundToInt
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlinx.coroutines.CancellationException
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.blur.BlurRadiusSpec
import androidx.compose.ui.graphics.blur.BlurStop
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.Dp
import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.LinearEasing
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.unit.offset
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

enum class PlayerView { Cover, Lyrics, Queue }

/** Room at each end of a view's body for its soft edge, so its first and last lines start clear of it. */
internal val PLAYER_VIEW_EDGE: Dp = 24.dp

/**
 * No empty state: the host closes this when the queue is emptied, and pausing and reaching the end
 * both keep the current track.
 */
@Composable
internal fun NowPlayingOverlay(p: PlaybackUi, position: () -> Long, revision: () -> Int,
    player: MediaController?, dismiss: PlayerSheet?, collapse: () -> Unit,
    morph: PlayerMorph? = null, lyricsAvailable: Boolean = false, more: (() -> Unit)? = null, songMenu: PlayerMenu? = null,
    tune: (() -> Unit)? = null, glassControls: Boolean = false,
    view: PlayerView = PlayerView.Cover, setView: (PlayerView) -> Unit = {}, viewBack: Boolean = false,
    lab: PlayerLab = PlayerLab(layout = PlayerLayout.Today),
    playing: () -> Boolean = { p.playing },
    moving: () -> Boolean = { p.moving },
    errorBanner: PlaybackBannerState = p.error?.let { PlaybackBannerState.Error(it, 0L) } ?: PlaybackBannerState.Hidden,
    canPlaySavedCopy: Boolean = false,
    playSavedCopy: () -> Unit = {},
    onRetryStream: () -> Unit = { player?.prepare(); player?.play() },
    onRecoveryPlay: () -> Unit = { player?.play() },
    lyricsBody: @Composable () -> Unit = {}, queueBody: @Composable () -> Unit = {}) {
    var asideOpen by rememberSaveable { mutableStateOf(false) }
    // Set where the cover has the room; elsewhere the menu is a sheet.
    var asideHere by remember { mutableStateOf(false) }
    LaunchedEffect(view, dismiss == null, asideHere, songMenu == null) { if (view != PlayerView.Cover || dismiss == null || !asideHere || songMenu == null) asideOpen = false }
    val menu: (@Composable RowScope.() -> Unit)? = if (more != null || tune != null) ({
        if (tune != null) IconButton(onClick = tune, shapes = IconButtonDefaults.shapes(), modifier = Modifier.semantics { contentDescription = "Now Playing lab" }) {
            MuonIcon("tune", Modifier.size(20.dp))
        }
        if (more != null) PlayerMenuButton(asideOpen) { if (asideHere && songMenu != null && view == PlayerView.Cover) asideOpen = !asideOpen else more() }
    }) else null
    if (p.item == null) return
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale
        // Taken here: down inside the column and a density block, this scope's receiver is no longer
        // resolvable.
        val tall = maxHeight
        val dragHeight = with(LocalDensity.current) { tall.toPx() }
        val away by rememberUpdatedState(collapse)
        val sideways = sidewaysLayout(maxWidth.value, maxHeight.value)
        val narrow = maxWidth < 360.dp
        // Keep the compact portrait design, but allow every control to remain reachable in
        // split screen, large text, or when an error needs additional space.
        val scrollable = maxHeight < 600.dp * fontScale || narrow || errorBanner !is PlaybackBannerState.Hidden
        val sidewaysCoverSize = minOf(maxHeight - 24.dp, maxWidth * 0.45f).coerceAtLeast(0.dp)
        val sidewaysCardWidth = minOf(sidewaysCoverSize * 1.44f, maxWidth * 0.55f)
        // Seekable, so a held Back gesture from a view scrubs the way back to the cover. Its parts are linear
        // (PLAYER_VIEW_MILLIS), so a fraction shows as that much of the change; the fraction carries the spring.
        val layouts = remember { SeekableTransitionState(view) }
        val scope = rememberCoroutineScope()
        val scrub = remember { ViewScrub(layouts, scope) }
        LaunchedEffect(view) {
            if (!scrub.bringing(view)) layouts.animateTo(view, PlayerViewSpring)
        }
        PredictiveBackHandler(viewBack && view != PlayerView.Cover) { events ->
            val from = view
            scrub.begin(PlayerView.Cover)
            try {
                events.collect { scrub.toward(playerViewBackFraction(it.progress)) }
                scrub.finish(1f, PlayerView.Cover)
                setView(PlayerView.Cover)
            } catch (cancelled: CancellationException) {
                scrub.finish(0f, from)
                throw cancelled
            }
        }
        val synced = if (lab.new) rememberSyncedLines(p.item) else null
        var coverTapped by rememberSaveable { mutableStateOf(false) }
        val coverTap: (() -> Unit)? = if (lab.new && lab.tapsCover(sideways) && synced != null) ({ coverTapped = !coverTapped }) else null
        val coverLyrics: (@Composable (() -> Float) -> Unit)? = if (synced != null && lab.lyricsOnCover(coverTapped, sideways)) ({ offset ->
            val now by rememberCurrentLine(synced, position, moving())
            CoverLyrics(synced, now, lab, offset)
        }) else null
        // Sideways there is no room for the capsule: Lyrics and Up next join the bar.
        val sideActions: @Composable RowScope.() -> Unit = {
            ViewToggle("lyrics", "Lyrics", view == PlayerView.Lyrics, if (lyricsAvailable) "Lyrics available" else null) {
                setView(if (view == PlayerView.Lyrics) PlayerView.Cover else PlayerView.Lyrics)
            }
            ViewToggle("queue", "Up next", view == PlayerView.Queue, null) {
                setView(if (view == PlayerView.Queue) PlayerView.Cover else PlayerView.Queue)
            }
            menu?.invoke(this)
        }
        val shares = PlayerView.entries.associateWith { animateFloatAsState(if (it == view) CHOSEN_SHARE else 1f, motionSpatialFull(), label = "view share") }
        val places = remember { TrayPlaces() }
        val ground = remember { TrayRoot() }
        val flight = remember { LyricFlight({ layouts.lyricsWay() }, root = ground::at,
            trayRide = { places.trayRide(layouts.openness()) }, openRide = { places.openRide(layouts.openness()) }) }
        SideEffect { flight.lines = synced }
        if (lab.new && !sideways) TrayGround(places, layouts)
        val header = remember { TrayHeader() }
        CompositionLocalProvider(LocalLyricFlight provides flight.takeIf { lab.new && !sideways }, LocalTrayHeader provides header) {
        SharedTransitionLayout(Modifier.fillMaxSize().onGloballyPositioned { ground.at = it }) {
            val shareScope = this
            rememberTransition(layouts, label = "player view").AnimatedContent(Modifier.fillMaxSize(),
                contentKey = { it == PlayerView.Cover },
                transitionSpec = { fadeIn(playerViewTween(PLAYER_VIEW_MILLIS / 2, PLAYER_VIEW_MILLIS / 4)) togetherWith
                    fadeOut(playerViewTween(PLAYER_VIEW_MILLIS / 2)) using null },
            ) { shown ->
                val shared = PlayerShared(shareScope, this)
                // From the view being drawn, not the chosen one, so a view on its way out keeps its own layout.
                // A playback error needs room the full-screen layout does not have.
                val open = lab.open(shown).takeUnless { it == OpenLayout.Full && errorBanner !is PlaybackBannerState.Hidden } ?: OpenLayout.NoVolume
                val glass = glassControls && backdropOnThisPhone && Expressive.blur
                // Bottom-only BackdropGroup keeps the copy+blur strictly over transport + capsule (~190 dp),
                // never spanning up to the top Collapse button (which blurs itself as a single small node).
                val bottomGlass = remember(glass) { if (glass) BackdropGroup() else null }
                val body: @Composable () -> Unit = {
                    AnimatedContent(shown, transitionSpec = { fadeIn(motionMedium()) togetherWith fadeOut(motionShort()) using null },
                        label = "player view body") { v -> if (v == PlayerView.Lyrics) lyricsBody() else queueBody() }
                }
                when {
                    sideways && lab.new -> Row(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(20.dp), verticalAlignment = Alignment.CenterVertically) {
                        val covered = shown == PlayerView.Cover
                        // The card under the cover widens into the view's own ground as the cover leaves it.
                        Box(Modifier.size(if (covered) sidewaysCoverSize else sidewaysCardWidth, sidewaysCoverSize)) {
                            Surface(shape = SidewaysCard, color = trayColor(), contentColor = MaterialTheme.colorScheme.onSurface,
                                // At rest it would show beside a cover that is being swiped away.
                                modifier = sharedFold("card", shared, zIndex = -1f).fillMaxSize().graphicsLayer { alpha = if (covered && layouts.openness() == 0f) 0f else 1f }) {
                                if (!covered) Box(Modifier.fillMaxSize().softEdges()) { body() }
                            }
                            if (covered) SwipeableArtwork(p, player, revision, sharedPart("cover", shared).fillMaxSize().then(morph?.run { placed(big = true).then(coverModifier()) } ?: Modifier),
                                overlay = coverLyrics, tap = coverTap)
                        }
                        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                            val tight = maxWidth < 360.dp
                            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight),
                                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
                                Row(sharedPart("bar", shared).fillMaxWidth().dismissDrag(dismiss, dragHeight, side = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1) { away() }, verticalAlignment = Alignment.CenterVertically) {
                                    CollapseButton(collapse, glass, icon = "forward")
                                    ViewSwitch(view, { shares.getValue(it).value }, lyricsAvailable, setView, Modifier.weight(1f).padding(horizontal = 6.dp))
                                    menu?.invoke(this)
                                }
                                if (covered) PlayerTitles(p, shared, modifier = (morph?.titlesModifier() ?: Modifier).fillMaxWidth()) else SongRow(p, Modifier, shared, morph)
                                Column(Modifier.fillMaxWidth().backdropGroup(bottomGlass, GlassControlBlur, GLASS_CONTROL_SATURATION),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    PlayerControls(p, position, player, tight, toggles = covered, gap = 8.dp, shared = shared,
                                        playing = playing, moving = moving,
                                        errorBanner = errorBanner, canPlaySavedCopy = canPlaySavedCopy,
                                        playSavedCopy = playSavedCopy, onRetryStream = onRetryStream, onRecoveryPlay = onRecoveryPlay,
                                        glassGroup = bottomGlass, new = true)
                                }
                            }
                        }
                    }
                    sideways && shown == PlayerView.Cover -> Row(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                        SwipeableArtwork(p, player, revision, sharedPart("cover", shared).size(sidewaysCoverSize).then(morph?.placed(big = true) ?: Modifier),
                            overlay = coverLyrics, tap = coverTap)
                        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                            val tight = maxWidth < 360.dp
                            // At least the pane's height, so the controls are centred beside the cover
                            // whenever they fit, and scroll from the top when they do not.
                            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight),
                                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
                                PlayerBar(dismiss, dragHeight, collapse, actions = sideActions, glass = glass,
                                    modifier = sharedPart("bar", shared)) { away() }
                                // One line, scrolling when it is long: a second would push the volume row off the pane.
                                PlayerTitles(p, shared)
                                Column(Modifier.fillMaxWidth().backdropGroup(bottomGlass, GlassControlBlur, GLASS_CONTROL_SATURATION),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    PlayerControls(p, position, player, tight, gap = 8.dp, shared = shared,
                                        playing = playing, moving = moving,
                                        errorBanner = errorBanner, canPlaySavedCopy = canPlaySavedCopy,
                                        playSavedCopy = playSavedCopy, onRetryStream = onRetryStream, onRecoveryPlay = onRecoveryPlay,
                                        glassGroup = bottomGlass)
                                }
                            }
                        }
                    }
                    sideways -> Row(Modifier.fillMaxSize().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.padding(start = 16.dp).width(sidewaysCoverSize).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            // In half the width its icons reach the middle, where the handle would be.
                            PlayerBar(dismiss, dragHeight, collapse, actions = sideActions, glass = glass,
                                modifier = sharedPart("bar", shared), handle = false) { away() }
                            SongRow(p, Modifier, shared, morph)
                            Spacer(Modifier.weight(1f))
                            Column(Modifier.fillMaxWidth().backdropGroup(bottomGlass, GlassControlBlur, GLASS_CONTROL_SATURATION),
                                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                PlayerControls(p, position, player, narrow = true, volume = false, toggles = false, gap = 8.dp,
                                    shared = shared, playing = playing, moving = moving,
                                    errorBanner = errorBanner, canPlaySavedCopy = canPlaySavedCopy,
                                    playSavedCopy = playSavedCopy, onRetryStream = onRetryStream, onRecoveryPlay = onRecoveryPlay,
                                    glassGroup = bottomGlass)
                            }
                        }
                        Box(Modifier.weight(1f).fillMaxHeight().softEdges()) { body() }
                    }
                    shown == PlayerView.Cover -> {
                        val scroll = rememberScrollState()
                        Column(Modifier.fillMaxSize()
                            .then(if (scrollable) Modifier.verticalScroll(scroll) else Modifier)
                            .padding(start = 16.dp, end = 16.dp, top = PlayerTop, bottom = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            PlayerBar(dismiss, dragHeight, collapse, actions = menu, glass = glass,
                                modifier = sharedPart("bar", shared)) { away() }
                            Box((if (scrollable) Modifier.height(160.dp) else Modifier.weight(1f)).fillMaxWidth(),
                                contentAlignment = Alignment.Center) {
                                BoxWithConstraints(Modifier.widthIn(max = 400.dp).aspectRatio(1f)) {
                                    val fits = !scrollable && asideFits(maxWidth.value, fontScale)
                                    DisposableEffect(fits) { asideHere = fits; onDispose { asideHere = false } }
                                    CoverAside(songMenu, asideOpen, { asideOpen = false }, Modifier.fillMaxSize()) {
                                        // The cover the mini player's flies to while the player grows (PlayerMorph).
                                        SwipeableArtwork(p, player, revision, sharedPart("cover", shared)
                                            .fillMaxSize().then(morph?.run { placed(big = true).then(coverModifier()) } ?: Modifier),
                                            overlay = coverLyrics.takeIf { !asideOpen }, tap = if (asideOpen) ({ asideOpen = false }) else coverTap,
                                            tapLabel = if (asideOpen) "Close menu" else COVER_TAP_LABEL)
                                    }
                                }
                            }
                            PlayerTitles(p, shared, modifier = (morph?.titlesModifier() ?: Modifier).fillMaxWidth())
                            Column(Modifier.fillMaxWidth().backdropGroup(bottomGlass, GlassControlBlur, GLASS_CONTROL_SATURATION),
                                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                PlayerControls(p, position, player, narrow, shared = shared,
                                    playing = playing, moving = moving,
                                    errorBanner = errorBanner, canPlaySavedCopy = canPlaySavedCopy,
                                    playSavedCopy = playSavedCopy, onRetryStream = onRetryStream, onRecoveryPlay = onRecoveryPlay,
                                    glassGroup = bottomGlass, new = lab.new, dissolve = lab.new && lab.opensFull) {
                                    if (!lab.new) ViewCapsule(view, setView, lyricsAvailable, shared, glassGroup = bottomGlass)
                                    else {
                                        val lyric = synced.takeIf { lab.lyricsInTray(coverTapped) && !rememberSungOut(it, position, moving) }
                                        val opens = if (lyric != null) PlayerView.Lyrics else PlayerView.Queue
                                        PlayerTray(p, position, player, revision, lyric, moving, setView, Modifier.onGloballyPositioned { places.closed = ground.topOf(it) },
                                            Modifier.viewPull(scrub, PlayerView.Cover, opens, places, dragHeight, setView)
                                                .graphicsLayer { translationY = places.trayRide(layouts.openness()) }, flight)
                                    }
                                }
                            }
                        }
                    }
                    lab.new -> Column(Modifier.fillMaxSize().padding(top = PlayerTop, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.padding(horizontal = 16.dp)) {
                            PlayerBar(dismiss, dragHeight, collapse, actions = menu, glass = glass, modifier = sharedPart("bar", shared)) { away() }
                        }
                        SongRow(p, Modifier.padding(horizontal = 16.dp), shared, morph)
                        // The pull is outside the ride: measured inside, it would move along with the finger.
                        Box(Modifier.weight(1f).fillMaxWidth().onGloballyPositioned { places.open = ground.topOf(it) }
                            .viewPull(scrub, shown, PlayerView.Cover, places, dragHeight, setView) { TrayHandleHeight.toPx() + (header.bottom() ?: PLAYER_VIEW_EDGE.toPx()) }) {
                            // The view rides up inside the tray, so nothing of it shows above the tray's edge.
                            val ride = Modifier.graphicsLayer { translationY = places.openRide(layouts.openness()) }
                            Column(Modifier.fillMaxSize()) {
                                Box(Modifier.fillMaxWidth().height(TrayHandleHeight).then(ride),
                                    contentAlignment = Alignment.Center) { TrayHandle() }
                                Box(Modifier.weight(1f).fillMaxWidth().softEdges()) { Box(ride.fillMaxSize()) { body() } }
                                Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                    if (open == OpenLayout.Full) FullControls(p, position, player, view, setView, playing, moving,
                                        (if (lab.opensFull) sharedText("controls", shared, Alignment.BottomCenter) else Modifier).fillMaxWidth(), shared.takeIf { lab.opensFull })
                                    else PlayerControls(p, position, player, narrow, volume = open == OpenLayout.Volume, shared = shared,
                                        playing = playing, moving = moving,
                                        errorBanner = errorBanner, canPlaySavedCopy = canPlaySavedCopy,
                                        playSavedCopy = playSavedCopy, onRetryStream = onRetryStream, onRecoveryPlay = onRecoveryPlay,
                                        new = true) {
                                        ViewCapsule(view, setView, lyricsAvailable, shared)
                                    }
                                }
                            }
                        }
                    }
                    // The body runs edge to edge so the queue's rows keep their own insets; the rest keeps the player's.
                    else -> Column(Modifier.fillMaxSize().padding(top = PlayerTop, bottom = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.padding(horizontal = 16.dp)) {
                            PlayerBar(dismiss, dragHeight, collapse, actions = menu, glass = glass,
                                modifier = sharedPart("bar", shared)) { away() }
                        }
                        SongRow(p, Modifier.padding(horizontal = 16.dp), shared, morph)
                        Box(Modifier.weight(1f).fillMaxWidth().softEdges()) { body() }
                        Column(Modifier.padding(horizontal = 16.dp)
                            .backdropGroup(bottomGlass, GlassControlBlur, GLASS_CONTROL_SATURATION),
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            PlayerControls(p, position, player, narrow, volume = false, shared = shared,
                                playing = playing, moving = moving,
                                errorBanner = errorBanner, canPlaySavedCopy = canPlaySavedCopy,
                                playSavedCopy = playSavedCopy, onRetryStream = onRetryStream, onRecoveryPlay = onRecoveryPlay,
                                glassGroup = bottomGlass) {
                                ViewCapsule(view, setView, lyricsAvailable, shared, glassGroup = bottomGlass)
                            }
                        }
                    }
                }
            }
        }
        }
        if (lab.new && !sideways && synced != null) {
            val line by rememberCurrentLine(synced, position, moving())
            synced.getOrNull(line)?.let {
                FlyingLyric(flight, line, it.text.ifBlank { "♪" }, openLyricStyle(lab.opened))
            }
        }
    }
}

// Moves the player between its views under a gesture, and settles it on release at the gesture's speed.
// Choosing another view meanwhile takes over.
private class ViewScrub(private val layouts: SeekableTransitionState<PlayerView>, private val scope: CoroutineScope) {
    private val follow = Animatable(0f)
    private var seeking: Job? = null
    private var settle: Pair<Job, PlayerView>? = null

    /** Whether a gesture's own settle is already bringing [view] in; a settle to any other view is stopped. */
    fun bringing(view: PlayerView): Boolean {
        val (job, end) = settle ?: return false
        if (!job.isActive) return false
        if (end != view) job.cancel()
        return end == view
    }

    fun begin(target: PlayerView) {
        settle?.first?.cancel()
        seeking?.cancel()
        seeking = scope.launch {
            // From wherever a cancelled gesture's settle had got to on its way back.
            follow.snapTo(if (layouts.targetState == target) layouts.fraction else 0f)
            snapshotFlow { follow.value }.collect { layouts.seekTo(it.coerceIn(0f, 1f), target) }
        }
    }

    /** Retargeted on every event, so the change trails the finger and keeps its speed. */
    fun toward(fraction: Float): Job = scope.launch { follow.animateTo(fraction, PlayerViewSpring) }

    fun finish(fraction: Float, end: PlayerView) {
        val scrubbed = seeking
        settle = scope.launch {
            try { toward(fraction).join() } finally { scrubbed?.cancel() }
            layouts.snapTo(end)
        } to end
    }
}

// Of the player's height: how far the tray is pulled for the whole change of view.
private const val TRAY_TRAVEL = 0.6f
// Of that travel: let go beyond this, the change finishes.
private const val TRAY_COMMIT = 0.25f
private val TrayFlick = 600.dp

// Pulls the player from view [from] to [to]: up towards Lyrics or Up next, down towards the cover. With [reach], in px,
// only a pull down that starts above it counts.
private fun Modifier.viewPull(scrub: ViewScrub, from: PlayerView, to: PlayerView, places: TrayPlaces, height: Float, setView: (PlayerView) -> Unit,
    reach: (Density.() -> Float)? = null): Modifier =
    pointerInput(from, to, places, height) {
        // Until an open view has been laid out, the way there is a guess.
        fun travel() = places.travel() ?: (height * TRAY_TRAVEL)
        val towards = if (to == PlayerView.Cover) 1f else -1f
        val speed = VelocityTracker()
        var pulled = 0f
        val start = { pulled = 0f; speed.resetTracking(); scrub.begin(to) }
        val cancel = { scrub.finish(0f, from) }
        val end = {
            val flick = speed.calculateVelocity().y * towards > TrayFlick.toPx()
            val commits = flick || pulled / travel() > TRAY_COMMIT
            scrub.finish(if (commits) 1f else 0f, if (commits) to else from)
            if (commits) setView(to)
        }
        val drag = { change: PointerInputChange, dy: Float ->
            change.consume()
            speed.addPosition(change.uptimeMillis, change.position)
            pulled += dy * towards
            scrub.toward((pulled / travel()).coerceIn(0f, 1f))
            Unit
        }
        if (reach == null) detectVerticalDragGestures(onDragStart = { start() }, onDragEnd = end, onDragCancel = cancel, onVerticalDrag = drag)
        else detectPullDown(reach, start, end, cancel, drag)
    }

// Seen before the list below sees it, which would otherwise take the pull even at its top, where it can't scroll any further.
private suspend fun PointerInputScope.detectPullDown(reach: Density.() -> Float, start: () -> Unit, end: () -> Unit, cancel: () -> Unit,
    drag: (PointerInputChange, Float) -> Unit) = awaitEachGesture {
    val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
    if (down.position.y > reach()) return@awaitEachGesture
    var pulling = false
    while (true) {
        val change = awaitPointerEvent(PointerEventPass.Initial).changes.firstOrNull { it.id == down.id }
        if (change == null || !change.pressed) {
            if (pulling) { if (change == null) cancel() else end() }
            return@awaitEachGesture
        }
        if (pulling) { drag(change, change.positionChange().y); continue }
        val moved = change.position - down.position
        if (moved.y < -viewConfiguration.touchSlop || abs(moved.x) > viewConfiguration.touchSlop) return@awaitEachGesture
        if (moved.y > viewConfiguration.touchSlop) {
            pulling = true
            start()
            drag(change, moved.y - viewConfiguration.touchSlop)
        }
    }
}

private val TrayHandleHeight = 24.dp

/** The list in the open tray, whose first item is its header. */
internal class TrayHeader {
    var list: LazyListState? = null

    /** In px from the list's top; null without a list. 0 once the list is scrolled, when a pull down there scrolls it back. */
    fun bottom(): Float? {
        val list = list ?: return null
        if (list.canScrollBackward) return 0f
        val header = list.layoutInfo.visibleItemsInfo.firstOrNull() ?: return 0f
        return (header.offset + header.size - list.layoutInfo.viewportStartOffset).toFloat()
    }
}

internal val LocalTrayHeader = staticCompositionLocalOf<TrayHeader?> { null }

@Composable
private fun TrayHandle() = Box(Modifier.size(width = 32.dp, height = 4.dp)
    .background(MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), CircleShape))

private class TrayRoot {
    var at: LayoutCoordinates? = null
    fun topOf(part: LayoutCoordinates): Float = at?.takeIf { it.isAttached }?.localPositionOf(part, Offset.Zero)?.y ?: Float.NaN
}

private class TrayPlaces {
    var closed by mutableFloatStateOf(Float.NaN)
    var open by mutableFloatStateOf(Float.NaN)

    // Whichever of the two has not been laid out yet has the other's place until it has.
    fun top(openness: Float): Float {
        val from = if (closed.isNaN()) open else closed
        val to = if (open.isNaN()) closed else open
        return from + (to - from) * openness
    }

    fun travel(): Float? = (closed - open).takeIf { it > 0f }

    // How far each view's contents are from their own places while the sheet is on its way.
    fun trayRide(openness: Float): Float = (top(openness) - closed).takeUnless(Float::isNaN) ?: 0f
    fun openRide(openness: Float): Float = (top(openness) - open).takeUnless(Float::isNaN) ?: 0f
}

// Between the cover and the lyrics, either way; null at rest and on the way to or from Up next.
private fun SeekableTransitionState<PlayerView>.lyricsWay(): Float? {
    val ends = setOf(currentState, targetState)
    return if (PlayerView.Cover in ends && PlayerView.Lyrics in ends) openness().takeIf { it > 0f && it < 1f } else null
}

private fun SeekableTransitionState<PlayerView>.openness(): Float {
    fun open(view: PlayerView) = if (view == PlayerView.Cover) 0f else 1f
    return open(currentState) + (open(targetState) - open(currentState)) * fraction
}

// The tray's plain ground, from the top of the closed tray to the top of an open view. It is drawn once, under
// both views, so it stays solid while they fade across each other. Nothing is blurred: the backdrop moves behind
// it, so a blur would be drawn again on every frame.
@Composable
private fun TrayGround(places: TrayPlaces, layouts: SeekableTransitionState<PlayerView>) {
    val color = trayColor()
    val below = WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding()
    Box(Modifier.fillMaxSize().drawBehind {
        val top = places.top(layouts.openness())
        if (top.isNaN()) return@drawBehind
        val corner = 28.dp.toPx()
        drawRoundRect(color, Offset(0f, top), Size(size.width, size.height - top + below.toPx() + corner), CornerRadius(corner))
    })
}

@Composable
private fun trayColor() = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f)

// Whether the words are over, so the tray can turn to the next song.
@Composable
private fun rememberSungOut(lines: List<LyricLine>?, position: () -> Long, moving: () -> Boolean): Boolean {
    if (lines == null) return false
    val now = rememberCurrentLine(lines, position, moving())
    val over by remember(lines, now) { derivedStateOf { now.value > lastWords(lines) } }
    return over
}

private fun nextSong(player: MediaController): MediaItem? =
    if (!player.isCommandAvailable(Player.COMMAND_GET_TIMELINE)) null
    else player.nextMediaItemIndex.takeIf { it in 0 until player.mediaItemCount }?.let(player::getMediaItemAt)

// Under the closed player: the line being sung when there is a [lyric] to show, else the next song. A tap or a pull opens it.
@Composable
private fun PlayerTray(p: PlaybackUi, position: () -> Long, player: MediaController?, revision: () -> Int, lyric: List<LyricLine>?,
    moving: () -> Boolean, setView: (PlayerView) -> Unit, modifier: Modifier, pull: Modifier, flight: LyricFlight) {
    val colors = MaterialTheme.colorScheme
    val rev = revision()
    val next = remember(player, rev) { player?.let(::nextSong) }
    Box(modifier.fillMaxWidth()) {
        Column(pull.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
            Spacer(Modifier.height(8.dp))
            TrayHandle()
            Row(Modifier.fillMaxWidth().padding(top = 6.dp), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                AnimatedContent(lyric, Modifier.weight(1f).height(56.dp).clip(RoundedCornerShape(16.dp))
                    .clickable(onClickLabel = "Open", role = Role.Button) { setView(if (lyric != null) PlayerView.Lyrics else PlayerView.Queue) }
                    .semantics { contentDescription = if (lyric != null) "Lyrics" else "Up next" },
                    contentKey = { it != null }, transitionSpec = {
                        val up = if (targetState != null) -1 else 1
                        (slideInVertically(motionSpatialFull()) { it / 2 * up } + fadeIn(motionMedium())) togetherWith
                            (slideOutVertically(motionSpatialFull()) { -it / 2 * up } + fadeOut(motionMedium())) using null
                    }, label = "tray") { lines ->
                    if (lines != null) {
                        val now by rememberCurrentLine(lines, position, moving())
                        LyricStack(lines, now, count = 2, style = MaterialTheme.typography.titleLarge.copy(fontSize = 19.sp, lineHeight = 26.sp,
                            fontWeight = FontWeight.SemiBold), nextScale = 0.8f, gap = 2.dp, color = colors.primary,
                            nextColor = colors.onSurfaceVariant, maxLines = 1, centred = true, wrapInPlace = true, flight = flight,
                            modifier = Modifier.fillMaxSize().padding(start = 4.dp))
                    } else AnimatedContent(next, transitionSpec = {
                        (slideInVertically(motionSpatialFull()) { it / 2 } + fadeIn(motionMedium())) togetherWith
                            (slideOutVertically(motionSpatialFull()) { -it / 2 } + fadeOut(motionMedium())) using null
                    }, contentKey = { it?.mediaId }, label = "next song") { song -> NextSong(song, repeats = p.repeatMode != Player.REPEAT_MODE_OFF) }
                }
                FilledTonalIconButton(onClick = { setView(if (lyric != null) PlayerView.Queue else PlayerView.Lyrics) }, shapes = IconButtonDefaults.shapes(),
                    modifier = Modifier.size(48.dp).semantics { contentDescription = if (lyric != null) "Up next" else "Lyrics" }) {
                    MuonIcon(if (lyric != null) "queue" else "lyrics", Modifier.size(20.dp))
                }
            }
        }
    }
}

@Composable
private fun NextSong(item: MediaItem?, repeats: Boolean) {
    val colors = MaterialTheme.colorScheme
    Row(Modifier.fillMaxSize(), verticalAlignment = Alignment.CenterVertically) {
        if (item == null) {
            Text(if (repeats) "Repeats after this song" else "End of queue", color = colors.onSurfaceVariant)
            return@Row
        }
        Artwork(item.mediaMetadata.artworkUri?.toString(), Modifier.size(46.dp).clip(RoundedCornerShape(10.dp)), item.coverSeed())
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            Text(item.mediaMetadata.title?.toString().orEmpty().ifBlank { "Untitled" }, style = MaterialTheme.typography.titleMedium,
                color = colors.primary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(listOfNotNull("Up next", item.mediaMetadata.artist?.toString()?.takeIf(String::isNotBlank)).joinToString(" · "),
                style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

// What is left under a full-screen view: a slim seek bar and one row of buttons that give way to the one pressed. The
// volume bar is folded into the first of them, and unfolds over the others.
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun FullControls(p: PlaybackUi, position: () -> Long, player: MediaController?, view: PlayerView, setView: (PlayerView) -> Unit,
    playing: () -> Boolean, moving: () -> Boolean, modifier: Modifier, shared: PlayerShared? = null) {
    val item = p.item ?: return
    var volumeOpen by rememberSaveable { mutableStateOf(false) }
    val other = if (view == PlayerView.Lyrics) PlayerView.Queue else PlayerView.Lyrics
    val volume = rememberMediaVolumeController().state
    val unfolded = animateFloatAsState(if (volumeOpen) 1f else 0f, motionSpatialFull(), label = "volume")
    val buttons by remember { derivedStateOf { unfolded.value < 0.5f } }
    val bar by remember { derivedStateOf { unfolded.value > 0f } }
    var folded by remember { mutableIntStateOf(0) }
    val folds = sharedFold("volume", shared)
    Column(modifier) {
        SeekControls(item.mediaId, position, p.duration, p.seekable, p.buffering, player, moving, look = SeekLook.Slim)
        // No wider than upright, or the buttons would stretch and play lose its shape.
        Box(Modifier.align(Alignment.CenterHorizontally).widthIn(max = 380.dp).fillMaxWidth().height(PlaySide), contentAlignment = Alignment.Center) {
            if (buttons) ButtonGroup(overflowIndicator = {}, modifier = Modifier.fillMaxWidth().graphicsLayer {
                alpha = 1f - 2f * unfolded.value
                translationX = VolumeSlide.toPx() * unfolded.value
            }, horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                fullSideItem("Media volume", "${volume.percent} percent", (if (volumeOpen) Modifier else folds).onSizeChanged { folded = it.width }
                    .graphicsLayer { alpha = if (bar) 0f else 1f }, { volumeOpen = true }) { MuonIcon(volumeIcon(volume), Modifier.size(20.dp)) }
                transportItems(p, player, playing, Modifier.weight(64f).height(TransportHeight), Modifier.weight(78f).height(PlaySide))
                fullSideItem(if (other == PlayerView.Queue) "Up next" else "Lyrics", null, Modifier, { setView(other) }) {
                    AnimatedContent(other, transitionSpec = { (slideInVertically(motionSpatialFull()) { it } + fadeIn(motionMedium())) togetherWith
                        (slideOutVertically(motionSpatialFull()) { -it } + fadeOut(motionMedium())) }, label = "other view") { shown ->
                        MuonIcon(if (shown == PlayerView.Queue) "queue" else "lyrics", Modifier.size(20.dp))
                    }
                }
            }
            if (bar) Row((if (volumeOpen) folds else Modifier).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                VolumeRow(Modifier.weight(1f).unfolding({ unfolded.value }, { folded }))
                FilledTonalIconButton(onClick = { volumeOpen = false }, shapes = IconButtonDefaults.shapes(), modifier = Modifier.size(48.dp).graphicsLayer {
                    alpha = unfolded.value
                    translationX = VolumeSlide.toPx() * (1f - unfolded.value)
                }.semantics { contentDescription = "Hide volume" }) { MuonIcon("close", Modifier.size(20.dp)) }
            }
        }
    }
}

private val VolumeSlide = 40.dp

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun ButtonGroupScope.fullSideItem(label: String, state: String?, modifier: Modifier, act: () -> Unit, icon: @Composable () -> Unit) = customItem({
    val press = remember { MutableInteractionSource() }
    FilledTonalIconButton(onClick = act, shapes = IconButtonDefaults.shapes(), interactionSource = press,
        modifier = Modifier.weight(52f).animateWidth(press).height(56.dp).then(modifier).semantics { contentDescription = label; if (state != null) stateDescription = state },
        content = icon)
}, { menu -> DropdownMenuItem(text = { Text(label) }, onClick = { menu.dismiss(); act() }) })

// Shows the volume bar from its speaker outwards, out of a button [folded] px wide. Only drawn: the bar keeps its size.
@Composable
private fun Modifier.unfolding(share: () -> Float, folded: () -> Int): Modifier {
    val ground = MaterialTheme.colorScheme.secondaryContainer
    val speaker = volumeOverhang() + VolumeIconSize / 2
    return drawWithContent {
        val at = share()
        if (at >= 1f) return@drawWithContent drawContent()
        val edge = lerp(folded().toFloat(), size.width, at)
        val tall = 56.dp.toPx()
        drawRoundRect(ground, Offset(0f, (size.height - tall) / 2f), Size(edge, tall), CornerRadius(tall / 2f), alpha = 1f - at)
        // The bar itself ends at the speaker, or its thumb would still show in the button.
        clipRect(right = lerp(folded() / 2f + VolumeIconSize.toPx() / 2f, size.width, at)) { translate(left = (folded() / 2f - speaker.toPx()) * (1f - at)) { this@drawWithContent.drawContent() } }
    }
}

@Composable
private fun ViewToggle(icon: String, label: String, chosen: Boolean, state: String?, choose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    IconToggleButton(checked = chosen, onCheckedChange = { choose() }, shapes = IconButtonDefaults.toggleableShapes(),
        colors = IconButtonDefaults.iconToggleButtonColors(checkedContainerColor = colors.secondaryContainer,
            checkedContentColor = colors.onSecondaryContainer),
        modifier = Modifier.semantics { contentDescription = label; if (state != null && !chosen) stateDescription = state }) {
        MuonIcon(icon, Modifier.size(20.dp))
    }
}

internal class PlayerShared(val scope: SharedTransitionScope, val visibility: AnimatedVisibilityScope)

private val PlayerBounds = BoundsTransform { _, _ -> playerViewTween(PLAYER_VIEW_MILLIS) }

private fun <T> playerViewTween(millis: Int, delay: Int = 0) = tween<T>(millis, delay, LinearEasing)

@Composable
private fun sharedPart(key: String, shared: PlayerShared?): Modifier {
    if (shared == null) return Modifier
    return with(shared.scope) {
        Modifier.sharedElement(rememberSharedContentState(key), shared.visibility, boundsTransform = PlayerBounds)
    }
}

// Bounds rather than an element: the part looks different in the two views.
@Composable
private fun sharedText(key: String, shared: PlayerShared?, alignment: Alignment = Alignment.Center): Modifier {
    if (shared == null) return Modifier
    return with(shared.scope) {
        Modifier.sharedBounds(rememberSharedContentState(key), shared.visibility,
            enter = fadeIn(playerViewTween(PLAYER_VIEW_MILLIS / 2, PLAYER_VIEW_MILLIS / 4)),
            exit = fadeOut(playerViewTween(PLAYER_VIEW_MILLIS / 2)), boundsTransform = PlayerBounds,
            resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(ContentScale.FillWidth, alignment))
    }
}

// Between the closed player's volume bar and its button in full screen: neither is scaled, the bar is cut off towards its speaker.
@Composable
private fun sharedFold(key: String, shared: PlayerShared?, zIndex: Float = 0f): Modifier {
    if (shared == null) return Modifier
    return with(shared.scope) {
        Modifier.sharedBounds(rememberSharedContentState(key), shared.visibility,
            enter = fadeIn(playerViewTween(PLAYER_VIEW_MILLIS / 2, PLAYER_VIEW_MILLIS / 4)),
            exit = fadeOut(playerViewTween(PLAYER_VIEW_MILLIS / 2)), boundsTransform = PlayerBounds,
            resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds(ContentScale.None, Alignment.CenterStart),
            zIndexInOverlay = zIndex, clipInOverlayDuringTransition = OverlayClip(RoundedCornerShape(28.dp)))
    }
}

// 14 dp lets moving backdrop contours read as soft smears through the pills instead of vanishing into flat tint.
private val GlassControlBlur = 14.dp
private const val GLASS_CONTROL_SATURATION = 1.4f

private fun glassRimBrush(colors: ColorScheme): Brush {
    val dark = colors.background.luminance() < 0.5f
    return Brush.verticalGradient(listOf(
        Color.White.copy(alpha = if (dark) 0.16f else 0.55f),
        colors.outlineVariant.copy(alpha = if (dark) 0.25f else 0.35f),
    ))
}

/**
 * A visible way out, so a gesture is never the only exit. The bar is also the one place the player can
 * be dragged away from, which leaves the content below it free to scroll, swipe and seek.
 */
// Small, as the bar's buttons have room of their own: a taller one costs the cover the last of its width on a Pixel 8.
private val PlayerTop = 2.dp

@Composable
private fun PlayerBar(dismiss: PlayerSheet?, dragHeight: Float, collapse: () -> Unit,
    actions: (@Composable RowScope.() -> Unit)? = null, glass: Boolean = false,
    modifier: Modifier = Modifier, handle: Boolean = true, away: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(modifier.fillMaxWidth().dismissDrag(dismiss, dragHeight) { away() },
        contentAlignment = Alignment.Center) {
        // Decorative, and centred on the player, not the space left beside the collapse button.
        // Painted rather than a Surface, which would add an empty node for a screen reader
        // to land on and a touch target of its own.
        if (handle) Box(Modifier.size(width = 32.dp, height = 4.dp)
            .background(colors.onSurfaceVariant, RoundedCornerShape(50)))
        CollapseButton(collapse, glass, Modifier.align(Alignment.CenterStart))
        if (actions != null) Row(Modifier.align(Alignment.CenterEnd), content = actions)
    }
}

@Composable
private fun CollapseButton(collapse: () -> Unit, glass: Boolean, modifier: Modifier = Modifier, icon: String = "collapse") {
    val colors = MaterialTheme.colorScheme
    if (glass) {
        // Surface keeps the 40 dp glass fill and rim aligned while minimumInteractiveComponentSize keeps the 48 dp hit target.
        val press = remember { MutableInteractionSource() }
        val shape = heldShape(press)
        Surface(onClick = collapse, shape = shape, interactionSource = press,
            color = colors.surfaceContainerHigh.copy(alpha = if (colors.background.luminance() < 0.5f) 0.50f else 0.55f),
            contentColor = colors.onSurface,
            border = BorderStroke(0.75.dp, glassRimBrush(colors)),
            modifier = modifier.minimumInteractiveComponentSize().size(40.dp)
                .backdropBlur(BlurRadiusSpec.uniform(GlassControlBlur), shape, enabled = true,
                    saturation = GLASS_CONTROL_SATURATION)
                .semantics { contentDescription = "Close Now Playing" }) {
            Box(contentAlignment = Alignment.Center) { MuonIcon(icon, Modifier.size(20.dp)) }
        }
    } else {
        FilledTonalIconButton(onClick = collapse, shapes = IconButtonDefaults.shapes(),
            modifier = modifier
                .semantics { contentDescription = "Close Now Playing" }) {
            MuonIcon(icon, Modifier.size(20.dp))
        }
    }
}

private val SidewaysCard = RoundedCornerShape(28.dp)
// The view on show has this many times the width of another, for its name.
private const val CHOSEN_SHARE = 2f

// The player's three views, for a phone held sideways. [share] is each one's part of the width.
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun ViewSwitch(view: PlayerView, share: (PlayerView) -> Float, lyricsAvailable: Boolean, setView: (PlayerView) -> Unit, modifier: Modifier) =
    Row(modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        PlayerView.entries.forEachIndexed { i, option ->
            val chosen = option == view
            val (icon, label) = when (option) {
                PlayerView.Cover -> "album" to "Cover"
                PlayerView.Lyrics -> "lyrics" to "Lyrics"
                PlayerView.Queue -> "queue" to "Up next"
            }
            ToggleButton(checked = chosen, onCheckedChange = { setView(option) },
                shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    PlayerView.entries.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                colors = ToggleButtonDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer, contentColor = MaterialTheme.colorScheme.onSecondaryContainer),
                contentPadding = PaddingValues(horizontal = 4.dp),
                modifier = Modifier.weight(share(option)).height(44.dp).semantics {
                    role = Role.RadioButton
                    contentDescription = label
                    if (option == PlayerView.Lyrics && lyricsAvailable && !chosen) stateDescription = "Lyrics available"
                }) {
                MuonIcon(icon, Modifier.size(20.dp))
                if (chosen) Text(label, maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 6.dp).clearAndSetSemantics {})
            }
        }
    }

/** Always as tall, whatever the song is called: the cover has the room that is left, and would change size from song to song. */
@Composable
internal fun PlayerTitles(p: PlaybackUi, shared: PlayerShared? = null, modifier: Modifier = Modifier.fillMaxWidth()) {
    val item = p.item ?: return
    val soft = MaterialTheme.colorScheme.onSurfaceVariant
    Column(modifier) {
        Text(item.mediaMetadata.title?.toString().orEmpty(), sharedText("title", shared).runningLine(),
            style = MaterialTheme.typography.headlineSmall, fontWeight = androidx.compose.ui.text.font.FontWeight.Medium, maxLines = 1, softWrap = false)
        Row {
            val artist = item.mediaMetadata.artist?.toString().orEmpty()
            Text(artist, sharedText("artist", shared), color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
            // Left out for singles, whose album is usually the title again.
            albumLine(item.mediaMetadata.title?.toString(), item.mediaMetadata.albumTitle?.toString())?.let { album ->
                Text(if (artist.isBlank()) album else " · $album", Modifier.weight(1f, fill = false).semantics { contentDescription = album },
                    color = soft, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

private val RunningEdge = 12.dp

// One line that waits, runs past a few times and rests if it is too long for its room. Its ends fade in the margin at either side.
private fun Modifier.runningLine(): Modifier = layout { measurable, constraints ->
    val edge = RunningEdge.roundToPx()
    val line = measurable.measure(constraints.offset(horizontal = edge * 2).copy(minWidth = 0))
    layout(line.width - edge * 2, line.height) { line.place(-edge, 0) }
}.graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
    drawContent()
    val edge = RunningEdge.toPx() / size.width
    drawRect(Brush.horizontalGradient(0f to Color.Transparent, edge to Color.Black, 1f - edge to Color.Black, 1f to Color.Transparent), blendMode = BlendMode.DstIn)
}.basicMarquee().padding(horizontal = RunningEdge)

/** Everything under the titles, [gap] apart. Shuffle and repeat sit beside the transport, or under it when [narrow]. */
@Composable
private fun ColumnScope.PlayerControls(p: PlaybackUi, position: () -> Long, player: MediaController?,
    narrow: Boolean, volume: Boolean = true, toggles: Boolean = true, gap: Dp = 12.dp, shared: PlayerShared? = null,
    playing: () -> Boolean = { p.playing },
    moving: () -> Boolean = { p.moving },
    errorBanner: PlaybackBannerState = PlaybackBannerState.Hidden,
    canPlaySavedCopy: Boolean = false,
    playSavedCopy: () -> Unit = {},
    onRetryStream: () -> Unit = { player?.prepare(); player?.play() },
    onRecoveryPlay: () -> Unit = { player?.play() },
    glassGroup: BackdropGroup? = null, new: Boolean = false, dissolve: Boolean = false,
    bottom: @Composable () -> Unit = {}) {
    val item = p.item ?: return
    if (errorBanner !is PlaybackBannerState.Hidden) {
        PlaybackNote(errorBanner, canPlaySavedCopy, onRetryStream, playSavedCopy, onRecoveryPlay)
    }
    Column((if (dissolve) sharedText("controls", shared, Alignment.BottomCenter) else sharedPart("controls", shared)).fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(gap)) {
        SeekControls(item.mediaId, position, p.duration, p.seekable, p.buffering, player, moving,
            look = if (new) SeekLook.Thick else SeekLook.Wavy)
        ExpressiveTransport(p, player, toggles = toggles && !narrow, playing = playing, glassGroup = glassGroup, new = new)
        if (toggles && narrow) Row(Modifier.align(Alignment.CenterHorizontally), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            ShuffleControl(p, player, filled = new)
            RepeatControl(p, player, filled = new)
        }
    }
    if (volume) VolumeRow(if (!new) Modifier else if (dissolve) sharedFold("volume", shared) else sharedPart("volume", shared))
    bottom()
}

// Dashed while Tauon or the card is away, as in the Library, and filled for anything else.
@Composable
private fun PlaybackNote(banner: PlaybackBannerState, canPlaySaved: Boolean, retry: () -> Unit, playSaved: () -> Unit, playRecovered: () -> Unit) {
    var details by remember { mutableStateOf<PlaybackErrorInfo?>(null) }
    when (banner) {
        is PlaybackBannerState.Error -> {
            val info = banner.info
            val away = info.kind == PlaybackErrorKind.Network || info.kind == PlaybackErrorKind.CardOut
            NoteRow(errorIcon(info), info.title.removeSuffix("."), dashed = away, details = { details = info }) {
                if (canPlaySaved) Button(onClick = playSaved, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.ContentPadding) { Text("Play offline", maxLines = 1, softWrap = false) }
                // An unreadable file fails again the same way.
                else if (info.kind != PlaybackErrorKind.Unreadable && info.kind != PlaybackErrorKind.CardOut) TextButton(onClick = retry, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.TextButtonContentPadding) { Text("Retry", maxLines = 1, softWrap = false) }
            }
        }
        is PlaybackBannerState.Recovered -> NoteRow("check", BACK_ON_TAUON, dashed = false, details = null) {
            Button(onClick = playRecovered, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.ContentPadding) { Text("Play", maxLines = 1, softWrap = false) }
        }
        is PlaybackBannerState.Streaming -> NoteRow("sd-card", STREAMING_INSTEAD, dashed = false, details = null, line = CARD_OUT) {}
        PlaybackBannerState.Hidden -> Unit
    }
    val context = LocalContext.current
    details?.let { info ->
        if (info.kind == PlaybackErrorKind.CardOut) MuonDialog("sd-card", info.title, info.supporting.orEmpty(), close = { details = null },
            confirm = "Got it", onConfirm = { details = null })
        else MuonDialog(errorIcon(info), info.title.removeSuffix("."),
            info.supporting ?: "Try again, or play another song.", close = { details = null },
            confirm = "Retry", onConfirm = { details = null; retry() },
            other = "Copy", onOther = {
                context.getSystemService(ClipboardManager::class.java)?.setPrimaryClip(ClipData.newPlainText("Playback error", info.details))
                details = null
            }, raw = info.details)
    }
}

private fun errorIcon(info: PlaybackErrorInfo): String = when (info.kind) {
    PlaybackErrorKind.Network -> "desktop-off"
    PlaybackErrorKind.CardOut -> "sd-card"
    else -> "info"
}

@Composable
private fun NoteRow(icon: String, title: String, dashed: Boolean, details: (() -> Unit)?, line: String? = null, action: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val rim = colors.outline
    val ground = if (dashed) Modifier.drawBehind { dashedRim(rim, CornerRadius(29.dp.toPx())) }
        else Modifier.background(colors.secondaryContainer, RoundedCornerShape(29.dp))
    CompositionLocalProvider(LocalContentColor provides if (dashed) colors.onBackground else colors.onSecondaryContainer) {
        Row(Modifier.fillMaxWidth().then(ground).heightIn(min = 58.dp).padding(start = 16.dp, end = 7.dp), verticalAlignment = Alignment.CenterVertically) {
            MuonIcon(icon, Modifier.size(22.dp))
            Column(Modifier.weight(1f).padding(start = 4.dp).clip(RoundedCornerShape(16.dp))
                .then(if (details != null) Modifier.clickable(onClickLabel = "Show details", onClick = details) else Modifier)
                .heightIn(min = 48.dp).padding(horizontal = 8.dp, vertical = 4.dp), verticalArrangement = Arrangement.Center) {
                Text(title, style = MaterialTheme.typography.titleSmall, modifier = Modifier.announced())
                if (line != null) Text(line, style = MaterialTheme.typography.bodySmall)
                if (details != null) CompositionLocalProvider(LocalContentColor provides colors.primary) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text("Details", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.SemiBold)
                        MuonIcon("forward", Modifier.size(14.dp))
                    }
                }
            }
            action()
        }
    }
}

@Composable
private fun SongRow(p: PlaybackUi, modifier: Modifier, shared: PlayerShared?, morph: PlayerMorph?) {
    val item = p.item ?: return
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Artwork(item.mediaMetadata.artworkUri?.toString(), sharedPart("cover", shared).size(52.dp)
            .then(morph?.placed(big = false) ?: Modifier).clip(CoverShape), item.coverSeed())
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(item.mediaMetadata.title?.toString().orEmpty(), sharedText("title", shared),
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(item.mediaMetadata.artist?.toString().orEmpty(), sharedText("artist", shared), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/** Choosing the open view again goes back to the cover. Lyrics says when Tauon has some before it is opened. */
@Composable
private fun ViewCapsule(view: PlayerView, setView: (PlayerView) -> Unit, lyricsAvailable: Boolean, shared: PlayerShared?,
    glassGroup: BackdropGroup? = null) {
    val colors = MaterialTheme.colorScheme
    val pill by animateFloatAsState(if (view == PlayerView.Cover) 0f else 1f, motionMedium(), label = "view pill")
    // The pill slides between Lyrics and Up next, but appears in place when a view opens from the cover.
    val at = remember { Animatable(if (view == PlayerView.Queue) 1f else 0f) }
    LaunchedEffect(view) {
        val slot = when (view) { PlayerView.Lyrics -> 0f; PlayerView.Queue -> 1f; PlayerView.Cover -> return@LaunchedEffect }
        if (pill < 0.5f) at.snapTo(slot) else at.animateTo(slot, motionSpatial())
    }
    val rim = glassRimBrush(colors)
    Row(sharedPart("capsule", shared).fillMaxWidth()
        .backdropMember(glassGroup, CircleShape)
        .clip(CircleShape)
        .background(colors.surfaceContainerHigh.copy(alpha = if (glassGroup != null) 0.52f else 0.72f))
        .border(0.75.dp, rim, CircleShape)
        .padding(5.dp)
        .drawBehind {
            val width = size.width / 2
            drawRoundRect(colors.primary.copy(alpha = pill), topLeft = Offset(width * at.value, 0f),
                size = Size(width, size.height), cornerRadius = CornerRadius(size.height / 2))
        }
        .selectableGroup()) {
        ViewButton("lyrics", "Lyrics", view == PlayerView.Lyrics, if (lyricsAvailable) "Lyrics available" else null) {
            setView(if (view == PlayerView.Lyrics) PlayerView.Cover else PlayerView.Lyrics)
        }
        ViewButton("queue", "Up next", view == PlayerView.Queue, null) {
            setView(if (view == PlayerView.Queue) PlayerView.Cover else PlayerView.Queue)
        }
    }
}

@Composable
private fun RowScope.ViewButton(icon: String, label: String, chosen: Boolean, state: String?, choose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val ink by animateColorAsState(if (chosen) colors.onPrimary else colors.onSurface, motionMedium(), label = "view")
    Row(Modifier.weight(1f).heightIn(min = 44.dp).clip(CircleShape)
        .selectable(selected = chosen, role = Role.Tab, onClick = choose)
        .semantics { if (state != null) stateDescription = state },
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        CompositionLocalProvider(LocalContentColor provides ink) {
            MuonIcon(icon, Modifier.size(18.dp))
            Spacer(Modifier.width(8.dp))
            Text(label, style = MaterialTheme.typography.labelLarge, color = ink)
        }
    }
}

internal const val SOFT_EDGE_BLUR_FRACTION = 0.08f
private val SoftEdgeBlur = 8.dp

internal data class SoftEdgeGeometry(
    val topBand: Int,
    val bottomBand: Int,
    val topEdgeFraction: Float,
    val bottomEdgeFraction: Float,
    val blurFraction: Float,
)

internal fun softEdgeGeometry(heightPx: Float, edgePx: Float, blur: Boolean, top: Boolean): SoftEdgeGeometry {
    val h = heightPx.roundToInt()
    if (h < 2) return SoftEdgeGeometry(0, 0, 0f, 0f, 0f)
    val blurPx = if (blur && top) heightPx * SOFT_EDGE_BLUR_FRACTION else 0f
    val band = ceil(maxOf(edgePx, blurPx)).toInt().coerceIn(0, h / 2)
    if (band == 0) return SoftEdgeGeometry(0, 0, 0f, 0f, 0f)
    val edgeFraction = (edgePx / band).coerceIn(0f, 1f)
    val blurFraction = if (blur && top) (blurPx / band).coerceIn(0f, 1f) else 0f
    return SoftEdgeGeometry(if (top) band else 0, band, if (top) edgeFraction else 0f, edgeFraction, blurFraction)
}

/**
 * The ends of a view's body fade out over [PLAYER_VIEW_EDGE] instead of meeting the song row and the
 * controls at an edge. With the Blur switch on they also blur there, on Android 13 and newer. Without
 * [top] only the lower end fades, unblurred.
 */
internal fun Modifier.softEdges(top: Boolean = true): Modifier =
    // Own layer keeps sibling redraws (such as the rolling seek wave) from re-recording the edge strips.
    graphicsLayer().then(SoftEdgesElement(top, Expressive.blur && top && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU))

private data class SoftEdgesElement(val top: Boolean, val blur: Boolean) : ModifierNodeElement<SoftEdgesNode>() {
    override fun create() = SoftEdgesNode(top, blur)
    override fun update(node: SoftEdgesNode) = node.update(top, blur)
}

// Outer offscreen layers cache the post-RenderEffect edge strips across steady moving-backdrop frames.
private class SoftEdgesNode(private var top: Boolean, private var blur: Boolean) : Modifier.Node(), DrawModifierNode {
    private var graphicsContext: GraphicsContext? = null
    private var topLayer: GraphicsLayer? = null
    private var bottomLayer: GraphicsLayer? = null
    private var topCache: GraphicsLayer? = null
    private var bottomCache: GraphicsLayer? = null
    private var keyWidth = -1
    private var keyHeight = -1
    private var keyDensity = Float.NaN
    private var keyTop = false
    private var keyBlur = false
    private var geo = SoftEdgeGeometry(0, 0, 0f, 0f, 0f)
    private var topFade: Brush? = null
    private var bottomFade: Brush? = null
    private var topEffect: RenderEffect? = null
    private var bottomEffect: RenderEffect? = null

    fun update(top: Boolean, blur: Boolean) {
        if (this.top != top || this.blur != blur) {
            this.top = top
            this.blur = blur
            invalidateDraw()
        }
    }

    private fun releaseCaches() {
        graphicsContext?.let { ctx ->
            topCache?.let(ctx::releaseGraphicsLayer)
            bottomCache?.let(ctx::releaseGraphicsLayer)
        }
        topCache = null
        bottomCache = null
    }

    override fun onDetach() {
        // Release outer caches before their child layers so parent references drop cleanly.
        releaseCaches()
        graphicsContext?.let { ctx ->
            topLayer?.let(ctx::releaseGraphicsLayer)
            bottomLayer?.let(ctx::releaseGraphicsLayer)
        }
        topLayer = null
        bottomLayer = null
        graphicsContext = null
    }

    private fun ensureCache(w: Int, h: Int, density: Density) {
        if (w == keyWidth && h == keyHeight && density.density == keyDensity && top == keyTop && blur == keyBlur) return
        keyWidth = w; keyHeight = h; keyDensity = density.density; keyTop = top; keyBlur = blur
        val g = softEdgeGeometry(h.toFloat(), with(density) { PLAYER_VIEW_EDGE.toPx() }, blur, top)
        geo = g
        topFade = if (g.topBand > 0) Brush.verticalGradient(0f to Color.Transparent, g.topEdgeFraction to Color.Black, startY = 0f, endY = g.topBand.toFloat()) else null
        bottomFade = if (g.bottomBand > 0) Brush.verticalGradient(1f - g.bottomEdgeFraction to Color.Black, 1f to Color.Transparent, startY = 0f, endY = g.bottomBand.toFloat()) else null
        if (blur && g.blurFraction > 0f && g.topBand > 0 && g.bottomBand > 0) {
            val stripSize = Size(w.toFloat(), g.topBand.toFloat())
            val full = g.blurFraction >= 0.999f
            topEffect = (if (full) BlurRadiusSpec.verticalGradient(SoftEdgeBlur, 0.dp)
                else BlurRadiusSpec.verticalGradient(listOf(BlurStop(0f, SoftEdgeBlur), BlurStop(g.blurFraction, 0.dp))))
                .createRenderEffect(stripSize, density, TileMode.Clamp)
            bottomEffect = (if (full) BlurRadiusSpec.verticalGradient(0.dp, SoftEdgeBlur)
                else BlurRadiusSpec.verticalGradient(listOf(BlurStop(1f - g.blurFraction, 0.dp), BlurStop(1f, SoftEdgeBlur))))
                .createRenderEffect(stripSize, density, TileMode.Clamp)
        } else {
            topEffect = null
            bottomEffect = null
            releaseCaches()
        }
    }

    override fun ContentDrawScope.draw() {
        val w = size.width.roundToInt()
        val h = size.height.roundToInt()
        if (w <= 0 || h < 2) { drawContent(); return }
        ensureCache(w, h, this)
        val g = geo
        if (g.topBand == 0 && g.bottomBand == 0) { drawContent(); return }
        val bottomY = size.height - g.bottomBand
        if (bottomY > g.topBand) clipRect(0f, g.topBand.toFloat(), size.width, bottomY) { this@draw.drawContent() }
        val ctx = graphicsContext ?: requireGraphicsContext().also { graphicsContext = it }
        if (g.topBand > 0) {
            val strip = IntSize(w, g.topBand)
            val layer = topLayer ?: ctx.createGraphicsLayer().also { topLayer = it }
            layer.compositingStrategy = LayerCompositing.Offscreen
            layer.clip = true
            layer.renderEffect = topEffect
            layer.record(strip) {
                this@draw.drawContent()
                topFade?.let { drawRect(it, blendMode = BlendMode.DstIn) }
            }
            if (topEffect != null) {
                val cache = topCache ?: ctx.createGraphicsLayer().also { topCache = it }
                cache.compositingStrategy = LayerCompositing.Offscreen
                cache.clip = true
                cache.record(strip) { drawLayer(layer) }
                drawLayer(cache)
            } else {
                drawLayer(layer)
            }
        }
        if (g.bottomBand > 0) {
            val strip = IntSize(w, g.bottomBand)
            val layer = bottomLayer ?: ctx.createGraphicsLayer().also { bottomLayer = it }
            layer.compositingStrategy = LayerCompositing.Offscreen
            layer.clip = true
            layer.renderEffect = bottomEffect
            layer.record(strip) {
                translate(top = -bottomY) { this@draw.drawContent() }
                bottomFade?.let { drawRect(it, blendMode = BlendMode.DstIn) }
            }
            if (bottomEffect != null) {
                val cache = bottomCache ?: ctx.createGraphicsLayer().also { bottomCache = it }
                cache.compositingStrategy = LayerCompositing.Offscreen
                cache.clip = true
                cache.record(strip) { drawLayer(layer) }
                translate(top = bottomY) { drawLayer(cache) }
            } else {
                translate(top = bottomY) { drawLayer(layer) }
            }
        }
    }
}

@Composable
private fun VolumeRow(modifier: Modifier = Modifier) {
    val volume = rememberMediaVolumeController()
    val state = volume.state
    val overhang = volumeOverhang()
    Column(modifier.fillMaxWidth()) {
        // Aligned to the track line the slider publishes, wherever it puts its track.
        Row(Modifier.fillMaxWidth().padding(horizontal = overhang)) {
            MuonIcon(volumeIcon(state), Modifier.size(VolumeIconSize).alignBy { it.measuredHeight / 2 })
            MediaVolumeSlider(state, volume::setVolume,
                Modifier.weight(1f).padding(horizontal = VolumeIconGap).alignBy(VolumeTrackCenter))
            MuonIcon("volume", Modifier.size(VolumeIconSize).alignBy { it.measuredHeight / 2 })
        }
        if (state.fixed) Text("Volume is fixed by this device.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        volume.error?.let {
            Text(it, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
        }
    }
}

// The bubble needs room past each end of the track. It is spent outside the row, because between the
// speakers and the track it would push the speakers out to the screen edges; the bubble floats over
// them instead. Only the part the speakers do not already provide is added.
@Composable
private fun volumeOverhang(): Dp = (volumeBubbleMargin() - (VolumeIconSize + VolumeIconGap)).coerceAtLeast(0.dp)

private fun volumeIcon(state: MediaVolumeState) = if (state.current <= state.minimum) "volume-off" else "volume-low"

private val VolumeIconSize = 18.dp
private val VolumeIconGap = 8.dp

/** A deliberate drag, not a flick: below this the artwork springs back. */
private val SwipeMinimum = 48.dp
/** How long a committed card takes to leave, and how long it waits off-screen for the player. */
private const val STACK_DEAL_MS = 180
private const val STACK_RETURN_MS = 700L
/**
 * The neighbour indices come from the player rather than from arithmetic, so shuffle is already
 * accounted for and Repeat One is ignored exactly as it is for the buttons.
 */
private fun swipeTarget(player: MediaController, revision: Int): SwipeTarget {
    // Everything below the timeline command is meaningless without it, including the count and
    // both neighbour getters, so nothing is read until it is known to be available.
    val timeline = player.isCommandAvailable(Player.COMMAND_GET_TIMELINE)
    val count = if (timeline) player.mediaItemCount else 0
    val next = if (timeline) player.nextMediaItemIndex.takeIf { it in 0 until count } else null
    val previous = if (timeline) player.previousMediaItemIndex.takeIf { it in 0 until count } else null
    return SwipeTarget(
        revision = revision,
        mediaId = if (player.isCommandAvailable(Player.COMMAND_GET_CURRENT_MEDIA_ITEM))
            player.currentMediaItem?.mediaId else null,
        index = if (timeline) player.currentMediaItemIndex else C.INDEX_UNSET,
        queueSize = count,
        nextIndex = next ?: C.INDEX_UNSET,
        previousIndex = previous ?: C.INDEX_UNSET,
        canNext = next != null && player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM),
        canPrevious = previous != null
            && player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM),
    )
}

@Immutable
private data class Neighbours(val previous: MediaItem?, val next: MediaItem?)

/**
 * Covers for the directions the target says are available, so nothing previews a destination the
 * player would refuse to move to. Read once per track or queue change, never while a finger moves.
 */
private fun neighbours(player: MediaController?, target: SwipeTarget?): Neighbours {
    if (player == null || target == null) return Neighbours(null, null)
    return Neighbours(
        previous = if (target.canPrevious) player.getMediaItemAt(target.previousIndex) else null,
        next = if (target.canNext) player.getMediaItemAt(target.nextIndex) else null,
    )
}

/**
 * The covers either side are the player's own next and previous, shuffle included, so what a drag
 * reveals is the track a release would actually select.
 *
 * The drag distance lives inside the pointer handler, and all three covers read the offset in the
 * draw phase through [graphicsLayer] rather than in composition, so moving them does not recompose
 * the player.
 *
 * A gesture belongs to the track, the neighbours and the controller it began on. All of them are
 * captured at the start and must still match at the end: a track ending by itself mid-drag would
 * otherwise make the release skip its replacement, and a queue replaced with one of the same
 * length, or shuffle being toggled, would commit to a cover the user was never shown.
 */
@Composable
internal fun SwipeableArtwork(p: PlaybackUi, player: MediaController?, revision: () -> Int,
    modifier: Modifier = Modifier, overlay: (@Composable (offset: () -> Float) -> Unit)? = null, tap: (() -> Unit)? = null, tapLabel: String = COVER_TAP_LABEL) {
    // One gesture per controller and event revision. When the player moves on, the gesture below
    // is disposed and rebuilt: its pointer coroutine is cancelled, its settling job dies with its
    // scope, and it returns centred with fresh covers — even if the finger never moved. A finger
    // still down cannot resume, because a new detector waits for a new press.
    val shown = revision()
    val accessible = modifier.then(if (tap == null) Modifier else Modifier.clickable(interactionSource = null, indication = null,
        onClickLabel = tapLabel, onClick = tap)).semantics(mergeDescendants = true) {
        contentDescription = listOfNotNull("Album artwork",
            p.item?.mediaMetadata?.title?.toString()?.takeIf { it.isNotBlank() },
            p.item?.mediaMetadata?.artist?.toString()?.takeIf { it.isNotBlank() }).joinToString(", ")
        customActions = listOfNotNull(
            if (player != null && p.previous) CustomAccessibilityAction("Previous track") {
                player.seekToPreviousMediaItem(); true
            } else null,
            if (player != null && p.next) CustomAccessibilityAction("Next track") {
                player.seekToNextMediaItem(); true
            } else null,
        )
    }
    key(player, shown) { ArtworkGesture(p, player, shown, revision, accessible, overlay) }
}

internal const val COVER_TAP_LABEL = "Show or hide lyrics"

/** The song row's cover, 12 dp on 52 dp, keeps its proportion up to the big cover's corner. */
internal fun coverCorner(width: Float, largest: Float): Float = minOf(largest, width * 12f / 52f).coerceAtLeast(0f)

/**
 * A view change draws the big cover at the song row's size on its way, where a fixed corner would round
 * it into a circle.
 */
internal val CoverShape: Shape = object : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(RoundRect(size.toRect(), CornerRadius(coverCorner(size.width, with(density) { NOW_PLAYING_COVER_CORNER.toPx() }))))
}

/**
 * The gesture as it exists for one snapshot of the player. [shown] is the revision these covers
 * were chosen from; [revision] is read again live, to catch an event that has not yet reached
 * composition.
 */
@Composable
private fun ArtworkGesture(p: PlaybackUi, player: MediaController?, shown: Int,
    revision: () -> Int, modifier: Modifier, overlay: (@Composable (offset: () -> Float) -> Unit)?) {
    val offset = remember { Animatable(0f) }
    val controller = rememberUpdatedState(player)
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    // The snapshot these covers were chosen from. A gesture may only act on this exact state.
    val displayed = remember { player?.let { swipeTarget(it, shown) } }
    val sides = remember { neighbours(player, displayed) }
    // Each cover is its own card rather than a window onto a strip: the playing one is dealt off the
    // top of the stack, and the neighbour it reveals grows into place.
    val card = CoverShape
    Box(modifier
        .pointerInput(Unit) {
            val minimum = SwipeMinimum.toPx()
            // Kept here rather than in state: a drag must not recompose anything to move pixels.
            var drag = 0f
            var began: MediaController? = null
            var startedOn: SwipeTarget? = null
            // One job owns the offset. Cancelling it before each move stops a settling animation
            // from resuming on top of the gesture that interrupted it.
            var moving: Job? = null
            fun move(to: Float) { moving?.cancel(); moving = scope.launch { offset.snapTo(to) } }
            fun recentre() { moving?.cancel(); moving = scope.launch { offset.animateTo(0f, motionSpatial()) } }
            fun release() { drag = 0f; began = null; startedOn = null }
            detectHorizontalDragGestures(
                onDragStart = {
                    moving?.cancel()
                    drag = 0f
                    // A player event can land before the composition that would rebuild this
                    // group, so a drag starting in that window would be acting on covers that are
                    // already stale. Start only if the player still agrees with what is drawn.
                    val live = controller.value
                    val now = live?.let { swipeTarget(it, revision()) }
                    val agrees = live === player && displayed != null && now == displayed
                    began = if (agrees) live else null
                    startedOn = if (agrees) displayed else null
                },
                onDragCancel = {
                    release()
                    recentre()
                },
                onDragEnd = {
                    val live = controller.value
                    val now = live?.let { swipeTarget(it, revision()) }
                    val valid = live != null && live === began && swipeTargetUnchanged(startedOn, now)
                    val action = if (!valid || now == null) SwipeAction.None
                        else swipeAction(drag, size.width, minimum, now.canNext, now.canPrevious)
                    // Cleared before dispatching, so a second gesture cannot repeat this one.
                    release()
                    if (action != SwipeAction.None && live != null) {
                        haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                        // The top card is dealt off the side it was going first, and only then does the
                        // player move on: its event rebuilds this group within a frame or two with the
                        // revealed cover on top, which would take the card away mid-flight.
                        val away = size.width * 1.3f * (if (action == SwipeAction.Next) -1 else 1)
                        moving?.cancel()
                        moving = scope.launch {
                            offset.animateTo(away, tween(STACK_DEAL_MS))
                            // The release's checks again: a track that ended by itself while the card
                            // was leaving is not skipped as well.
                            if (controller.value === live && swipeTargetUnchanged(now, swipeTarget(live, revision()))) {
                                if (action == SwipeAction.Next) live.seekToNextMediaItem() else live.seekToPreviousMediaItem()
                            }
                            // Only if the player never answers does the card come back.
                            delay(STACK_RETURN_MS)
                            offset.animateTo(0f, motionSpatial())
                        }
                    } else recentre()
                },
                onHorizontalDrag = { change, delta ->
                    change.consume()
                    val start = startedOn
                    // The covers on screen belong to the moment the drag began. If the player has
                    // moved on since — another track, another queue, shuffle, a withdrawn command,
                    // a different controller — the picture is already wrong, so the gesture ends
                    // here rather than swapping covers under a finger that is still down.
                    if (start == null || controller.value !== began || revision() != start.revision) {
                        release()
                        recentre()
                        return@detectHorizontalDragGestures
                    }
                    drag += delta
                    // Resistance follows what the gesture began on, so the artwork cannot promise a
                    // move the commit check is about to refuse. Only the drawing is bounded; the raw
                    // distance still decides what a release does.
                    move(clampedSwipeOffset(swipeOffset(drag, start.canNext, start.canPrevious), size.width))
                },
            )
        }
    ) {
        // Beneath: whichever neighbour the top card is moving away from, drawn only while it shows.
        fun Modifier.under(towardsNext: Boolean) = graphicsLayer {
            val fraction = offset.value / size.width.coerceAtLeast(1f)
            val showing = if (towardsNext) fraction < 0f else fraction > 0f
            val pose = stackPose(fraction)
            alpha = if (showing) pose.underAlpha else 0f
            scaleX = pose.underScale; scaleY = pose.underScale
            shape = card; clip = true
        }
        sides.previous?.let { Artwork(it.mediaMetadata.artworkUri?.toString(), Modifier.matchParentSize().under(towardsNext = false), it.coverSeed()) }
        sides.next?.let { Artwork(it.mediaMetadata.artworkUri?.toString(), Modifier.matchParentSize().under(towardsNext = true), it.coverSeed()) }
        Box(Modifier.matchParentSize().graphicsLayer {
                val pose = stackPose(offset.value / size.width.coerceAtLeast(1f))
                translationX = offset.value
                rotationZ = pose.cardTilt
                scaleX = pose.cardScale; scaleY = pose.cardScale
                shadowElevation = (kotlin.math.abs(offset.value) / 12f).coerceAtMost(12.dp.toPx())
                shape = card; clip = true
            }) {
            Artwork(p.item?.mediaMetadata?.artworkUri?.toString(), Modifier.matchParentSize(), p.item?.coverSeed() ?: 0)
            overlay?.invoke { offset.value }
        }
    }
}

internal val TransportHeight = 64.dp
internal val TransportSideWidth = 72.dp
internal val PlaySide = 80.dp

@Composable
private fun ExpressiveTransport(p: PlaybackUi, player: MediaController?, toggles: Boolean, playing: () -> Boolean,
    glassGroup: BackdropGroup? = null, new: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val dark = colors.background.luminance() < 0.5f
    val glass = glassGroup != null
    val sideColors = if (glass) IconButtonDefaults.filledTonalIconButtonColors(
        containerColor = colors.secondaryContainer.copy(alpha = if (dark) 0.50f else 0.55f),
        contentColor = colors.onSecondaryContainer,
        disabledContainerColor = colors.secondaryContainer.copy(alpha = 0.25f),
    ) else null
    val rim = if (glass) glassRimBrush(colors) else null
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (toggles) Arrangement.SpaceBetween else Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically) {
        // The group keeps its width on a small phone, and these give way.
        val side = if (new) Modifier.weight(1f, fill = false).width(56.dp).height(TransportHeight) else Modifier
        if (toggles) ShuffleControl(p, player, side, filled = new)
        ButtonGroup(
            overflowIndicator = { menu -> TextButton(onClick = { menu.show() }, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.TextButtonContentPadding) { Text("More") } },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            transportItems(p, player, playing, Modifier.size(TransportSideWidth, TransportHeight), Modifier.size(PlaySide), glassGroup, rim, sideColors)
        }
        if (toggles) RepeatControl(p, player, side, filled = new)
    }
}

// Previous, play and next. [sideColors] is null without glass.
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun ButtonGroupScope.transportItems(p: PlaybackUi, player: MediaController?, playing: () -> Boolean, sides: Modifier, middle: Modifier,
    glassGroup: BackdropGroup? = null, rim: Brush? = null, sideColors: IconButtonColors? = null) {
    customItem({
        val press = remember { MutableInteractionSource() }
        val glass = heldShape(press)
        val mod = Modifier.animateWidth(press).then(sides)
            .backdropMember(glassGroup, glass)
            .then(if (rim != null) Modifier.border(0.75.dp, rim, glass) else Modifier)
            .semantics { contentDescription = "Previous track" }
        if (sideColors != null) FilledTonalIconButton(onClick = { player?.seekToPrevious() }, shape = glass,
            colors = sideColors, enabled = p.previousOrRestart && player != null, interactionSource = press,
            modifier = mod) { MuonIcon("previous") }
        else FilledTonalIconButton(onClick = { player?.seekToPrevious() }, shapes = IconButtonDefaults.shapes(),
            enabled = p.previousOrRestart && player != null, interactionSource = press,
            modifier = mod) { MuonIcon("previous") }
    }, { menu ->
        DropdownMenuItem(text = { Text("Previous track") }, enabled = p.previousOrRestart && player != null,
            onClick = { menu.dismiss(); player?.seekToPrevious() })
    })
    customItem({
        val press = remember { MutableInteractionSource() }
        PlayPauseButton(playing, player, press, Modifier.animateWidth(press).then(middle), glassGroup, rim)
    }, { menu ->
        val isPlaying = playing()
        DropdownMenuItem(text = { Text(if (isPlaying) "Pause" else "Play") }, enabled = player != null,
            onClick = { menu.dismiss(); if (isPlaying) player?.pause() else player?.play() })
    })
    customItem({
        val press = remember { MutableInteractionSource() }
        val glass = heldShape(press)
        val mod = Modifier.animateWidth(press).then(sides)
            .backdropMember(glassGroup, glass)
            .then(if (rim != null) Modifier.border(0.75.dp, rim, glass) else Modifier)
            .semantics { contentDescription = "Next track" }
        if (sideColors != null) FilledTonalIconButton(onClick = { player?.seekToNextMediaItem() }, shape = glass,
            colors = sideColors, enabled = p.next && player != null, interactionSource = press,
            modifier = mod) { MuonIcon("next") }
        else FilledTonalIconButton(onClick = { player?.seekToNextMediaItem() }, shapes = IconButtonDefaults.shapes(),
            enabled = p.next && player != null, interactionSource = press,
            modifier = mod) { MuonIcon("next") }
    }, { menu ->
        DropdownMenuItem(text = { Text("Next track") }, enabled = p.next && player != null,
            onClick = { menu.dismiss(); player?.seekToNextMediaItem() })
    })
}

@Composable
private fun PlayPauseButton(playing: () -> Boolean, player: MediaController?,
    press: MutableInteractionSource, modifier: Modifier, glassGroup: BackdropGroup? = null, rim: Brush? = null) {
    val isPlaying = playing()
    val shape = playButtonShape(isPlaying, press)
    val colors = MaterialTheme.colorScheme
    val buttonColors = if (glassGroup != null) IconButtonDefaults.filledIconButtonColors(
        containerColor = colors.primary.copy(alpha = 0.72f),
        contentColor = colors.onPrimary,
    ) else IconButtonDefaults.filledIconButtonColors()
    FilledIconButton(onClick = { if (isPlaying) player?.pause() else player?.play() }, enabled = player != null,
        shape = shape, colors = buttonColors, interactionSource = press,
        modifier = modifier.backdropMember(glassGroup, shape)
            .then(if (rim != null) Modifier.border(0.75.dp, rim, shape) else Modifier)
            .semantics { contentDescription = if (isPlaying) "Pause" else "Play" }) {
        Crossfade(isPlaying, animationSpec = motionShort(), label = "play/pause") { active ->
            MuonIcon(if (active) "pause" else "play", Modifier.size(32.dp))
        }
    }
}

@Composable
private fun ShuffleControl(p: PlaybackUi, player: MediaController?, modifier: Modifier = Modifier, filled: Boolean = false) {
    ToggleControl("shuffle", "Shuffle", if (p.shuffle) "On" else "Off", p.shuffle, player != null, modifier, filled) {
        player?.shuffleModeEnabled = !p.shuffle
    }
}

@Composable
private fun RepeatControl(p: PlaybackUi, player: MediaController?, modifier: Modifier = Modifier, filled: Boolean = false) {
    ToggleControl(repeatModeIcon(p.repeatMode), "Repeat", repeatModeName(p.repeatMode),
        p.repeatMode != Player.REPEAT_MODE_OFF, player != null, modifier, filled) {
        player?.repeatMode = nextRepeatMode(p.repeatMode)
    }
}

internal enum class SeekLook(val track: Dp, val thumb: DpSize, val timed: Boolean = true) {
    Wavy(20.dp, DpSize(4.dp, 44.dp)), Thick(16.dp, DpSize(4.dp, 40.dp)), Slim(8.dp, DpSize(4.dp, 24.dp), timed = false),
    /** For [PlayerPanel]. */
    Panel(14.dp, DpSize(4.dp, 28.dp), timed = false)
}

/**
 * Buffering shows in the seek bar's own place, so nothing around it moves. A finger on the bar brings
 * the seek bar back at once.
 */
@Composable
internal fun SeekControls(mediaId: String, position: () -> Long, duration: Long, seekable: Boolean,
    buffering: Boolean, player: MediaController?, moving: () -> Boolean = { false }, look: SeekLook = SeekLook.Wavy,
    colors: SliderColors = SliderDefaults.colors()) {
    var scrub by remember(mediaId) { mutableStateOf<Float?>(null) }
    val range = duration.coerceAtLeast(1).toFloat()
    // With no length to measure against, the bar stays empty while the time still counts.
    val elapsed = scrub ?: if (duration > 0) position().toFloat().coerceIn(0f, range) else 0f
    val time = formatTime(if (duration > 0) elapsed.toLong() else position())
    var stalled by remember(mediaId) { mutableStateOf(false) }
    LaunchedEffect(mediaId, buffering) {
        stalled = false
        if (buffering) { delay(BUFFERING_SHOW_DELAY_MS); stalled = true }
    }
    val waiting = buffering && stalled && scrub == null
    val shown by animateFloatAsState(if (waiting) 1f else 0f, motionMedium(), label = "buffering")
    val seekPaint = remember { Paint() }
    Column {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
            val state = remember(range) { SliderState(elapsed, 0, 0f..range) }
            state.value = elapsed
            val canSeek = seekable && player != null
            val press = remember { MutableInteractionSource() }
            Slider(state = state, onValueChange = { scrub = it },
                onValueChangeFinished = { scrub?.let { player?.seekTo(it.toLong()) }; scrub = null },
                enabled = canSeek,
                interactionSource = press,
                thumb = { SliderDefaults.Thumb(press, colors = colors, enabled = canSeek, thumbSize = look.thumb) },
                track = { sliderState ->
                    if (look == SeekLook.Wavy) WavySeekTrack(sliderState, moving = moving() && scrub == null && !waiting, enabled = canSeek)
                    else SliderDefaults.Track(sliderState, Modifier.height(look.track), colors = colors, enabled = canSeek)
                },
                modifier = Modifier.drawWithContent {
                    // Fade only pixels. An alpha-zero layout layer would also hide the native
                    // SeekBar from TalkBack during sustained buffering.
                    if (shown <= 0f) drawContent()
                    else if (shown < 1f) {
                        seekPaint.alpha = 1f - shown
                        drawContext.canvas.saveLayer(Rect(0f, 0f, size.width, size.height), seekPaint)
                        try { drawContent() } finally { drawContext.canvas.restore() }
                    }
                }.semantics {
                    // Keep the purpose on the native SeekBar, including merged slider nodes.
                    text = AnnotatedString("Playback position")
                    stateDescription = "$time of ${formatTime(duration)}"
                })
            // Decorative only; native seek actions stay on the slider underneath. Scrubbing
            // immediately restores its thumb, and the times keep the same measured positions.
            if (waiting || shown > 0f) Box(Modifier.matchParentSize()
                .graphicsLayer { alpha = shown }.clearAndSetSemantics {},
                contentAlignment = Alignment.Center) {
                LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        if (look.timed) Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(time, style = MaterialTheme.typography.labelSmall)
            Text(formatTime(duration), style = MaterialTheme.typography.labelSmall)
        }
    }
}
