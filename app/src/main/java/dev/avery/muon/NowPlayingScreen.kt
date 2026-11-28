package dev.avery.muon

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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import kotlinx.coroutines.CancellationException
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.draw.blur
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
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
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
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Now Playing, as the overlay that grows out of the mini player. The host closes it when the queue
 * is emptied — pausing and reaching the end both keep the current track — so there is no empty
 * state here.
 */
/** What Now Playing shows under its bar in portrait (Gen 4): the cover, or the lyrics or queue as views of the player. */
enum class PlayerView { Cover, Lyrics, Queue }

/** Room at each end of a view's body for its soft edge, so its first and last lines start clear of it. */
internal val PLAYER_VIEW_EDGE: Dp = 24.dp

/** Lyrics and Up next are the player's own [view], switched by [setView] and drawn by [lyricsBody] and [queueBody]. */
@Composable
internal fun NowPlayingOverlay(p: PlaybackUi, position: () -> Long, revision: () -> Int,
    player: MediaController?, dismiss: PlayerSheet?, collapse: () -> Unit,
    morph: PlayerMorph? = null, lyricsAvailable: Boolean = false, more: (() -> Unit)? = null,
    view: PlayerView = PlayerView.Cover, setView: (PlayerView) -> Unit = {}, viewBack: Boolean = false,
    lyricsBody: @Composable () -> Unit = {}, queueBody: @Composable () -> Unit = {}) {
    // The song's panel from a ⋮ at the bar's end, as every song row has (the Refined mockup).
    val menu: (@Composable RowScope.() -> Unit)? = if (more != null) ({
        IconButton(onClick = more, modifier = Modifier.semantics { contentDescription = "More options for this song" }) {
            MuonIcon("more", Modifier.size(20.dp))
        }
    }) else null
    if (p.item == null) return
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val fontScale = LocalDensity.current.fontScale
        // Taken here, where this scope's own height is in reach, rather than down inside the
        // column and a density block, where the outer receiver is no longer resolvable.
        val tall = maxHeight
        val dragHeight = with(LocalDensity.current) { tall.toPx() }
        val away by rememberUpdatedState(collapse)
        val sideways = sidewaysLayout(maxWidth.value, maxHeight.value)
        val narrow = maxWidth < 360.dp
        // Keep the compact portrait design, but allow every control to remain reachable in
        // split screen, large text, or when an error needs additional space.
        val scrollable = maxHeight < 600.dp * fontScale || narrow || p.error != null
        // Sideways, the cover takes the height on the start side and everything else sits beside it.
        val side = minOf(maxHeight - 24.dp, maxWidth * 0.45f).coerceAtLeast(0.dp)
        // Seekable, so a held Back gesture from a view scrubs the way back to the cover.
        val layouts = remember { SeekableTransitionState(view) }
        LaunchedEffect(view) { layouts.animateTo(view) }
        val settle = rememberCoroutineScope()
        PredictiveBackHandler(viewBack && view != PlayerView.Cover) { events ->
            val from = view
            try {
                events.collect { layouts.seekTo(PredictiveBackEasing.transform(it.progress), PlayerView.Cover) }
                setView(PlayerView.Cover)
            } catch (cancelled: CancellationException) {
                settle.launch {
                    val back = Animatable(layouts.fraction)
                    val follow = launch { snapshotFlow { back.value }.collect { layouts.seekTo(it, PlayerView.Cover) } }
                    back.animateTo(0f, motionSpatialFull())
                    follow.cancel()
                    layouts.snapTo(from)
                }
                throw cancelled
            }
        }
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
        SharedTransitionLayout(Modifier.fillMaxSize()) {
            val scope = this
            rememberTransition(layouts, label = "player view").AnimatedContent(Modifier.fillMaxSize(),
                contentKey = { it == PlayerView.Cover },
                transitionSpec = { fadeIn(motionMedium()) togetherWith fadeOut(motionShort()) using null },
            ) { shown ->
                val shared = PlayerShared(scope, this)
                val body: @Composable () -> Unit = {
                    AnimatedContent(shown, transitionSpec = { fadeIn(motionMedium()) togetherWith fadeOut(motionShort()) using null },
                        label = "player view body") { v -> if (v == PlayerView.Lyrics) lyricsBody() else queueBody() }
                }
                when {
                    sideways && shown == PlayerView.Cover -> Row(Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
                        horizontalArrangement = Arrangement.spacedBy(24.dp), verticalAlignment = Alignment.CenterVertically) {
                        SwipeableArtwork(p, player, revision, sharedPart("cover", shared).size(side))
                        BoxWithConstraints(Modifier.weight(1f).fillMaxHeight()) {
                            val tight = maxWidth < 360.dp
                            // At least the pane's height, so the controls are centred beside the cover
                            // whenever they fit, and scroll from the top when they do not.
                            Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).heightIn(min = maxHeight),
                                verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.CenterVertically)) {
                                PlayerBar(dismiss, dragHeight, collapse, actions = sideActions, modifier = sharedPart("bar", shared)) { away() }
                                // One line, scrolling when it is long: a second line pushed the volume row off the pane.
                                PlayerTitles(p, shared, oneLine = true)
                                PlayerControls(p, position, player, tight, gap = 8.dp, shared = shared)
                            }
                        }
                    }
                    // The cover's column becomes the song and its controls; the view takes the rest of the width.
                    sideways -> Row(Modifier.fillMaxSize().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Column(Modifier.padding(start = 16.dp).width(side).fillMaxHeight(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            PlayerBar(dismiss, dragHeight, collapse, actions = sideActions, modifier = sharedPart("bar", shared)) { away() }
                            SongRow(p, Modifier, shared)
                            Spacer(Modifier.weight(1f))
                            PlayerControls(p, position, player, narrow = true, volume = false, toggles = false, gap = 8.dp, shared = shared)
                        }
                        Box(Modifier.weight(1f).fillMaxHeight().softEdges()) { body() }
                    }
                    shown == PlayerView.Cover -> {
                        val scroll = rememberScrollState()
                        Column(Modifier.fillMaxSize()
                            .then(if (scrollable) Modifier.verticalScroll(scroll) else Modifier)
                            .padding(horizontal = 16.dp, vertical = 12.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            PlayerBar(dismiss, dragHeight, collapse, actions = menu, modifier = sharedPart("bar", shared)) { away() }
                            Box((if (scrollable) Modifier.height(160.dp) else Modifier.weight(1f)).fillMaxWidth(),
                                contentAlignment = Alignment.Center) {
                                // The cover the mini player's flies to while the player grows (PlayerMorph).
                                SwipeableArtwork(p, player, revision, sharedPart("cover", shared)
                                    .widthIn(max = 400.dp).aspectRatio(1f).then(morph?.coverModifier() ?: Modifier))
                            }
                            PlayerTitles(p, shared)
                            PlayerControls(p, position, player, narrow, shared = shared) { ViewCapsule(view, setView, lyricsAvailable, shared) }
                        }
                    }
                    // The body runs edge to edge so the queue's rows keep their own insets; the rest keeps the player's.
                    else -> Column(Modifier.fillMaxSize().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        Box(Modifier.padding(horizontal = 16.dp)) {
                            PlayerBar(dismiss, dragHeight, collapse, actions = menu, modifier = sharedPart("bar", shared)) { away() }
                        }
                        SongRow(p, Modifier.padding(horizontal = 16.dp), shared)
                        Box(Modifier.weight(1f).fillMaxWidth().softEdges()) { body() }
                        Column(Modifier.padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                            PlayerControls(p, position, player, narrow, volume = false, shared = shared) {
                                ViewCapsule(view, setView, lyricsAvailable, shared)
                            }
                        }
                    }
                }
            }
        }
    }
}

/** Lyrics or Up next as an icon in the sideways player's bar, lit while that view is open. */
@Composable
private fun ViewToggle(icon: String, label: String, chosen: Boolean, state: String?, choose: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    IconToggleButton(checked = chosen, onCheckedChange = { choose() },
        colors = IconButtonDefaults.iconToggleButtonColors(checkedContainerColor = colors.secondaryContainer,
            checkedContentColor = colors.onSecondaryContainer),
        modifier = Modifier.semantics { contentDescription = label; if (state != null && !chosen) stateDescription = state }) {
        MuonIcon(icon, Modifier.size(20.dp))
    }
}

/** The cover and a view share the song, the bar, the controls and the capsule while one replaces the other (#822). */
private class PlayerShared(val scope: SharedTransitionScope, val visibility: AnimatedVisibilityScope)

private val PlayerBounds = BoundsTransform { _, _ -> motionSpatial() }

@Composable
private fun sharedPart(key: String, shared: PlayerShared?): Modifier {
    if (shared == null) return Modifier
    return with(shared.scope) {
        Modifier.sharedElement(rememberSharedContentState(key), shared.visibility, boundsTransform = PlayerBounds)
    }
}

/** Text that scales between the cover's size and the song row's, crossfading where the two differ. */
@Composable
private fun sharedText(key: String, shared: PlayerShared?): Modifier {
    if (shared == null) return Modifier
    return with(shared.scope) {
        Modifier.sharedBounds(rememberSharedContentState(key), shared.visibility,
            enter = fadeIn(motionMedium()), exit = fadeOut(motionShort()), boundsTransform = PlayerBounds,
            resizeMode = SharedTransitionScope.ResizeMode.scaleToBounds())
    }
}

/**
 * A visible way out, so a gesture is never the only exit (#40). The bar is also the one place the
 * player can be dragged away from, which leaves the content below it scrolling, the artwork swiping
 * and the sliders seeking as they did.
 */
@Composable
private fun PlayerBar(dismiss: PlayerSheet?, dragHeight: Float, collapse: () -> Unit,
    actions: (@Composable RowScope.() -> Unit)? = null, modifier: Modifier = Modifier, away: () -> Unit) {
    Box(modifier.fillMaxWidth().dismissDrag(dismiss, dragHeight) { away() },
        contentAlignment = Alignment.Center) {
        // A decorative grabber marks the existing draggable bar without adding another
        // control or shrinking its touch area. Center it on the player, not the space
        // left beside the collapse button, and use the active theme's surface contrast.
        // Painted rather than a Surface, which would add an empty node for a screen reader
        // to land on and a touch target of its own.
        Box(Modifier.size(width = 32.dp, height = 4.dp)
            .background(MaterialTheme.colorScheme.onSurfaceVariant, RoundedCornerShape(50)))
        FilledTonalIconButton(onClick = collapse,
            modifier = Modifier.align(Alignment.CenterStart)
                .semantics { contentDescription = "Collapse the player" }) {
            MuonIcon("collapse", Modifier.size(20.dp))
        }
        if (actions != null) Row(Modifier.align(Alignment.CenterEnd), content = actions)
    }
}

@Composable
private fun PlayerTitles(p: PlaybackUi, shared: PlayerShared? = null, oneLine: Boolean = false) {
    val item = p.item ?: return
    Column(Modifier.fillMaxWidth()) {
        // Medium, as the app's other titles are (#16 QA).
        Text(item.mediaMetadata.title?.toString().orEmpty(),
            sharedText("title", shared).then(if (oneLine) Modifier.basicMarquee() else Modifier),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = androidx.compose.ui.text.font.FontWeight.Medium,
            maxLines = if (oneLine) 1 else 2, overflow = if (oneLine) TextOverflow.Clip else TextOverflow.Ellipsis)
        Text(item.mediaMetadata.artist?.toString().orEmpty(), sharedText("artist", shared),
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        // Left out for singles, whose album is usually the title again.
        albumLine(item.mediaMetadata.title?.toString(), item.mediaMetadata.albumTitle?.toString())?.let {
            Text(it, style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * Everything under the titles, [gap] apart: seek, transport, volume unless [volume] is false, then
 * [bottom]. Shuffle and repeat sit beside the transport, under it when [narrow], or not at all without [toggles].
 */
@Composable
private fun ColumnScope.PlayerControls(p: PlaybackUi, position: () -> Long, player: MediaController?,
    narrow: Boolean, volume: Boolean = true, toggles: Boolean = true, gap: Dp = 12.dp, shared: PlayerShared? = null,
    bottom: @Composable () -> Unit = {}) {
    val item = p.item ?: return
    if (p.error != null) ErrorCard(p.error, "Retry stream", modifier = Modifier) { player?.prepare(); player?.play() }
    Column(sharedPart("controls", shared).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(gap)) {
        // Buffering shows in the seek bar's own place (SeekControls), not as a bar above it: inserting one
        // pushed everything up and shrank the cover each time a track buffered.
        SeekControls(item.mediaId, position, p.duration, p.seekable, p.buffering, player, p.playing)
        ExpressiveTransport(p, player, toggles = toggles && !narrow)
        if (toggles && narrow) Row(Modifier.align(Alignment.CenterHorizontally), horizontalArrangement = Arrangement.spacedBy(24.dp)) {
            ShuffleControl(p, player)
            RepeatControl(p, player)
        }
    }
    if (volume) VolumeRow()
    bottom()
}

/** The song in one line under the bar, while a view has the cover's place. */
@Composable
private fun SongRow(p: PlaybackUi, modifier: Modifier, shared: PlayerShared?) {
    val item = p.item ?: return
    Row(modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Artwork(item.mediaMetadata.artworkUri?.toString(), sharedPart("cover", shared).size(52.dp).clip(RoundedCornerShape(12.dp)))
        Column(Modifier.weight(1f).padding(start = 14.dp)) {
            Text(item.mediaMetadata.title?.toString().orEmpty(), sharedText("title", shared),
                style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Text(item.mediaMetadata.artist?.toString().orEmpty(), sharedText("artist", shared), style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * Lyrics and Up next, side by side in one capsule; the chosen one sits on a tonal pill, and choosing
 * it again goes back to the cover. Lyrics says when Tauon has some for the song before it is opened
 * (issue #661).
 */
@Composable
private fun ViewCapsule(view: PlayerView, setView: (PlayerView) -> Unit, lyricsAvailable: Boolean, shared: PlayerShared?) {
    val colors = MaterialTheme.colorScheme
    val pill by animateFloatAsState(if (view == PlayerView.Cover) 0f else 1f, motionMedium(), label = "view pill")
    // The pill slides between Lyrics and Up next, but appears in place when a view opens from the cover.
    val at = remember { Animatable(if (view == PlayerView.Queue) 1f else 0f) }
    LaunchedEffect(view) {
        val slot = when (view) { PlayerView.Lyrics -> 0f; PlayerView.Queue -> 1f; PlayerView.Cover -> return@LaunchedEffect }
        if (pill < 0.5f) at.snapTo(slot) else at.animateTo(slot, motionSpatial())
    }
    Row(sharedPart("capsule", shared).fillMaxWidth().clip(CircleShape).background(colors.surfaceContainerHigh.copy(alpha = 0.7f))
        .padding(5.dp)
        .drawBehind {
            val width = size.width / 2
            drawRoundRect(colors.secondaryContainer.copy(alpha = pill), topLeft = Offset(width * at.value, 0f),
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
    val ink by animateColorAsState(if (chosen) colors.onSecondaryContainer else colors.onSurface, motionMedium(), label = "view")
    Row(Modifier.weight(1f).heightIn(min = 44.dp).clip(CircleShape)
        .selectable(selected = chosen, role = Role.Tab, onClick = choose)
        .semantics { if (state != null) stateDescription = state },
        horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
        MuonIcon(icon, Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(label, style = MaterialTheme.typography.labelLarge, color = ink)
    }
}

/**
 * The ends of a view's body soften instead of meeting the song row and the controls at an edge: the
 * content fades out over [PLAYER_VIEW_EDGE] and, with the Blur switch on, also blurs there (Compose
 * 1.13's progressive blur on its own content, Android 13 and newer).
 */
private fun Modifier.softEdges(): Modifier = this
    .then(if (Expressive.blur) Modifier.blur(BlurRadiusSpec.verticalGradient(listOf(BlurStop(0f, 8.dp), BlurStop(0.08f, 0.dp),
        BlurStop(0.92f, 0.dp), BlurStop(1f, 8.dp)))) else Modifier)
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .drawWithContent {
        drawContent()
        val edge = PLAYER_VIEW_EDGE.toPx() / size.height.coerceAtLeast(1f)
        drawRect(Brush.verticalGradient(0f to Color.Transparent, edge to Color.Black, 1f - edge to Color.Black, 1f to Color.Transparent),
            blendMode = BlendMode.DstIn)
    }

/**
 * Volume lives in the player now rather than behind a dialog. The slider keeps its floating
 * percentage, and the speakers mark the ends the way the mockup does.
 */
@Composable
private fun VolumeRow() {
    val volume = rememberMediaVolumeController()
    val state = volume.state
    // The bubble needs room past each end of the track. Spending it between the speakers and the
    // track pushed the speakers out to the screen edges and left a gap either side; spending it
    // outside the row instead keeps them beside the track, and the bubble floats over them, which
    // it can do because it rides above the track line rather than on it. Only the part the
    // speakers do not already provide is added, so at ordinary text sizes there is none.
    val overhang = (volumeBubbleMargin() - (VolumeIconSize + VolumeIconGap)).coerceAtLeast(0.dp)
    Column(Modifier.fillMaxWidth()) {
        // Aligned to the track the slider publishes, not to the middle of the control: the space
        // it reserves above for the percentage bubble would otherwise push the speakers up.
        Row(Modifier.fillMaxWidth().padding(horizontal = overhang)) {
            MuonIcon("volume-low", Modifier.size(VolumeIconSize).alignBy { it.measuredHeight / 2 })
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

/** The speakers marking each end of the volume track, and their distance from it. */
private val VolumeIconSize = 18.dp
private val VolumeIconGap = 8.dp

/** A deliberate drag, not a flick: below this the artwork springs back. */
private val SwipeMinimum = 48.dp
/** How long a committed card takes to leave, and how long it waits off-screen for the player. */
private const val STACK_DEAL_MS = 180
private const val STACK_RETURN_MS = 700L
private val SwipeSpring = spring<Float>(dampingRatio = Spring.DampingRatioLowBouncy,
    stiffness = Spring.StiffnessMediumLow)

/**
 * The player's own answer to "what is playing, what is either side of it, and would you move".
 *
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
        // A direction is available only if there is a track there *and* the player will move to it.
        canNext = next != null && player.isCommandAvailable(Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM),
        canPrevious = previous != null
            && player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM),
    )
}

/** The covers either side of the current one. A null cover still means the track is there. */
@Immutable
private data class Neighbours(val previous: String?, val hasPrevious: Boolean,
    val next: String?, val hasNext: Boolean)

/**
 * Covers for the directions the target says are available, so nothing previews a destination the
 * player would refuse to move to. Read once per track or queue change, never while a finger moves.
 */
private fun neighbours(player: MediaController?, target: SwipeTarget?): Neighbours {
    if (player == null || target == null) return Neighbours(null, false, null, false)
    fun art(index: Int): String? = player.getMediaItemAt(index).mediaMetadata.artworkUri?.toString()
    return Neighbours(
        previous = if (target.canPrevious) art(target.previousIndex) else null,
        hasPrevious = target.canPrevious,
        next = if (target.canNext) art(target.nextIndex) else null,
        hasNext = target.canNext,
    )
}

/**
 * Artwork that follows a horizontal drag and changes track when the drag commits.
 *
 * The Previous and Next buttons remain the reliable way to do this; the gesture is the shortcut.
 *
 * The covers either side slide in with it, so what is revealed is the track that a release would
 * actually select — the player's own next and previous, shuffle included.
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
    modifier: Modifier = Modifier) {
    // One gesture per controller and event revision. When the player moves on, the gesture below
    // is disposed and rebuilt: its pointer coroutine is cancelled, its settling job dies with its
    // scope, and it returns centred with fresh covers — even if the finger never moved. A finger
    // still down cannot resume, because a new detector waits for a new press.
    val shown = revision()
    val accessible = modifier.semantics(mergeDescendants = true) {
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
    key(player, shown) { ArtworkGesture(p, player, shown, revision, accessible) }
}

/**
 * The gesture as it exists for one snapshot of the player. [shown] is the revision these covers
 * were chosen from; [revision] is read again live, to catch an event that has not yet reached
 * composition.
 */
@Composable
private fun ArtworkGesture(p: PlaybackUi, player: MediaController?, shown: Int,
    revision: () -> Int, modifier: Modifier) {
    val offset = remember { Animatable(0f) }
    val controller = rememberUpdatedState(player)
    val haptics = LocalHapticFeedback.current
    val scope = rememberCoroutineScope()
    // The snapshot these covers were chosen from. A gesture may only act on this exact state.
    val displayed = remember { player?.let { swipeTarget(it, shown) } }
    // The covers load through the usual bounded Artwork cache, once per group.
    val sides = remember { neighbours(player, displayed) }
    // Each cover is its own card rather than a window onto a strip (#65): the playing one is dealt
    // off the top of the stack, tilting as it goes, and the neighbour it reveals grows into place.
    val card = RoundedCornerShape(24.dp)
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
            fun recentre() { moving?.cancel(); moving = scope.launch { offset.animateTo(0f, SwipeSpring) } }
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
                    // Same controller, same track, same place in the same queue, or nothing.
                    val now = live?.let { swipeTarget(it, revision()) }
                    val valid = live != null && live === began && swipeTargetUnchanged(startedOn, now)
                    val action = if (!valid || now == null) SwipeAction.None
                        else swipeAction(drag, size.width, minimum, now.canNext, now.canPrevious)
                    // Cleared before dispatching, so a second gesture cannot repeat this one.
                    release()
                    if (action != SwipeAction.None && live != null) {
                        haptics.performHapticFeedback(HapticFeedbackType.GestureThresholdActivate)
                        // The top card is dealt off the side it was going first, and only then does the
                        // player move on. The player answers within a frame or two, and its event
                        // rebuilds this group with the revealed cover on top; skipping first took the
                        // card away mid-flight, so a slow swipe's card vanished instead of leaving.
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
                            offset.animateTo(0f, SwipeSpring)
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
        if (sides.hasPrevious) Artwork(sides.previous, Modifier.matchParentSize().under(towardsNext = false))
        if (sides.hasNext) Artwork(sides.next, Modifier.matchParentSize().under(towardsNext = true))
        Artwork(p.item?.mediaMetadata?.artworkUri?.toString(),
            Modifier.matchParentSize().graphicsLayer {
                val pose = stackPose(offset.value / size.width.coerceAtLeast(1f))
                translationX = offset.value
                rotationZ = pose.cardTilt
                scaleX = pose.cardScale; scaleY = pose.cardScale
                // Lifted off the stack while it moves, flat again at rest.
                shadowElevation = (kotlin.math.abs(offset.value) / 12f).coerceAtMost(12.dp.toPx())
                shape = card; clip = true
            })
    }
}

/** The transport buttons' height, and the width of Previous and Next, which are wide pills. */
private val TransportHeight = 64.dp
private val TransportSideWidth = 72.dp
private val PlaySide = 80.dp

/**
 * The Canary experiment's transport: Previous, Play and Next as a Material 3 Expressive button group,
 * so the pressed button widens and squeezes its neighbours, with Shuffle and Repeat as toggle buttons
 * either side that change shape when on. Play morphs between Material shapes ([playButtonShape]).
 * Every button keeps the label and state a screen reader heard before.
 */
@Composable
private fun ExpressiveTransport(p: PlaybackUi, player: MediaController?, toggles: Boolean) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = if (toggles) Arrangement.SpaceBetween else Arrangement.Center,
        verticalAlignment = Alignment.CenterVertically) {
        if (toggles) ShuffleControl(p, player)
        ButtonGroup(
            overflowIndicator = { menu -> TextButton(onClick = { menu.show() }) { Text("More") } },
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            customItem({
                val press = remember { MutableInteractionSource() }
                FilledTonalIconButton(onClick = { player?.seekToPrevious() }, shapes = IconButtonDefaults.shapes(),
                    enabled = p.previousOrRestart && player != null, interactionSource = press,
                    modifier = Modifier.animateWidth(press).size(TransportSideWidth, TransportHeight)
                        .semantics { contentDescription = "Previous" }) { MuonIcon("previous") }
            }, { menu ->
                DropdownMenuItem(text = { Text("Previous") }, enabled = p.previousOrRestart && player != null,
                    onClick = { menu.dismiss(); player?.seekToPrevious() })
            })
            customItem({
                val press = remember { MutableInteractionSource() }
                FilledIconButton(onClick = { if (p.playing) player?.pause() else player?.play() }, enabled = player != null,
                    shape = playButtonShape(p.playing), interactionSource = press,
                    modifier = Modifier.animateWidth(press).size(PlaySide)
                        .semantics { contentDescription = if (p.playing) "Pause" else "Play" }) {
                    Crossfade(p.playing, animationSpec = motionShort(), label = "play/pause") { playing ->
                        MuonIcon(if (playing) "pause" else "play", Modifier.size(32.dp))
                    }
                }
            }, { menu ->
                DropdownMenuItem(text = { Text(if (p.playing) "Pause" else "Play") }, enabled = player != null,
                    onClick = { menu.dismiss(); if (p.playing) player?.pause() else player?.play() })
            })
            customItem({
                val press = remember { MutableInteractionSource() }
                FilledTonalIconButton(onClick = { player?.seekToNextMediaItem() }, shapes = IconButtonDefaults.shapes(),
                    enabled = p.next && player != null, interactionSource = press,
                    modifier = Modifier.animateWidth(press).size(TransportSideWidth, TransportHeight)
                        .semantics { contentDescription = "Next track" }) { MuonIcon("next") }
            }, { menu ->
                DropdownMenuItem(text = { Text("Next track") }, enabled = p.next && player != null,
                    onClick = { menu.dismiss(); player?.seekToNextMediaItem() })
            })
        }
        if (toggles) RepeatControl(p, player)
    }
}

@Composable
private fun ShuffleControl(p: PlaybackUi, player: MediaController?) {
    ToggleControl("shuffle", "Shuffle", if (p.shuffle) "On" else "Off", p.shuffle, player != null) {
        player?.shuffleModeEnabled = !p.shuffle
    }
}

@Composable
private fun RepeatControl(p: PlaybackUi, player: MediaController?) {
    ToggleControl(repeatModeIcon(p.repeatMode), "Repeat", repeatModeName(p.repeatMode),
        p.repeatMode != Player.REPEAT_MODE_OFF, player != null) {
        player?.repeatMode = nextRepeatMode(p.repeatMode)
    }
}

/**
 * How long buffering must last before the seek bar shows it, so the brief stall at nearly every skip
 * does not flicker the bar.
 */
private const val BUFFERING_SHOW_DELAY_MS = 300L

/**
 * The seek bar, which turns into a progress indicator in its own place while the track buffers and
 * back again when it plays, so nothing around it moves (the bar used to be inserted above, pushing the
 * cover smaller). A finger on the bar brings the seek bar back at once. The times stay put.
 */
@Composable
private fun SeekControls(mediaId: String, position: () -> Long, duration: Long, seekable: Boolean,
    buffering: Boolean, player: MediaController?, playing: Boolean = false) {
    var scrub by remember(mediaId) { mutableStateOf<Float?>(null) }
    val range = duration.coerceAtLeast(1).toFloat()
    val elapsed = scrub ?: position().toFloat().coerceIn(0f, range)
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
            // The track is wavy (WavySeekTrack); the slider itself is the stock one.
            val state = remember(range) { SliderState(elapsed, 0, 0f..range) }
            state.value = elapsed
            val canSeek = seekable && player != null
            Slider(state = state, onValueChange = { scrub = it },
                onValueChangeFinished = { scrub?.let { player?.seekTo(it.toLong()) }; scrub = null },
                enabled = canSeek,
                track = { sliderState ->
                    WavySeekTrack(sliderState, moving = playing && scrub == null && !waiting, enabled = canSeek)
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
                    stateDescription = "${formatTime(elapsed.toLong())} of ${formatTime(duration)}"
                })
            // Decorative only; native seek actions stay on the slider underneath. Scrubbing
            // immediately restores its thumb, and the times keep the same measured positions.
            if (waiting || shown > 0f) Box(Modifier.matchParentSize()
                .graphicsLayer { alpha = shown }.clearAndSetSemantics {},
                contentAlignment = Alignment.Center) {
                LinearWavyProgressIndicator(Modifier.fillMaxWidth())
            }
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(formatTime(elapsed.toLong()), style = MaterialTheme.typography.labelSmall)
            Text(formatTime(duration), style = MaterialTheme.typography.labelSmall)
        }
    }
}
