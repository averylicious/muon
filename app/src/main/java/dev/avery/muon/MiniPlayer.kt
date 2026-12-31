package dev.avery.muon

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.Animatable
import androidx.compose.foundation.gestures.awaitHorizontalDragOrCancellation
import androidx.compose.foundation.gestures.awaitHorizontalTouchSlopOrCancellation
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.awaitVerticalDragOrCancellation
import androidx.compose.foundation.gestures.awaitVerticalTouchSlopOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.input.pointer.changedToUpIgnoreConsumed
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** The least a slow sideways swipe must travel to skip; [SWIPE_FRACTION] of the width usually asks more. */
internal val MINI_SWIPE_MIN = 48.dp

internal val MINI_SWIPE_FLICK_DP_PER_SECOND = 700.dp

/** True while Now Playing fully covers the mini players so hidden copies skip Play/Pause work. */
internal fun miniPlayerFrozen(playerShown: Boolean, sheetPosition: Float): Boolean =
    playerShown && sheetPosition <= 0f

/** Floating, [modifier] clips it to its shape and [face] ([barFace]) draws its colour and rim. */
@Composable
internal fun MiniPlayer(p: PlaybackUi, position: () -> Long, ready: Boolean, active: Boolean,
    sheet: PlayerSheet?, open: () -> Unit, toggle: () -> Unit, next: () -> Unit, previous: () -> Unit,
    morph: PlayerMorph? = null, color: Color = MaterialTheme.colorScheme.surfaceVariant,
    face: Modifier? = null, playing: () -> Boolean = { p.playing }, stalled: () -> Boolean = { p.stalled },
    frozen: () -> Boolean = { false }, modifier: Modifier = Modifier) {
    val floating = face != null
    val canOpen by rememberUpdatedState(active)
    // Read when a gesture ends, which can be a long time after its detector was set up.
    val current by rememberUpdatedState(open)
    val latest by rememberUpdatedState(p)
    val skipNext by rememberUpdatedState(next)
    val skipPrevious by rememberUpdatedState(previous)
    val swipe = remember { Animatable(0f) }
    val scope = rememberCoroutineScope()
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    // Edge to edge, it shares its bottom edge with the navigation bar, so only its top corners are round.
    Surface(color = if (floating) Color.Transparent else color, contentColor = contentColorFor(color),
        shape = if (floating) RectangleShape else RoundedCornerShape(topStart = MINI_PLAYER_CORNER, topEnd = MINI_PLAYER_CORNER),
        modifier = modifier.fillMaxWidth()
            // While the panel that grew out of it is on screen (PlayerMorph), the panel is the mini player.
            .then(if (morph != null) Modifier.onGloballyPositioned { morph.mini = it }
                .graphicsLayer { alpha = if (morph.covering()) 0f else 1f } else Modifier)
            .then(face ?: Modifier)
            .clickable(enabled = active, onClickLabel = "Open Now Playing", onClick = open)
            .semantics {
                contentDescription = listOfNotNull("Mini player",
                    p.item?.mediaMetadata?.title?.toString()?.takeIf { it.isNotBlank() },
                    p.item?.mediaMetadata?.artist?.toString()?.takeIf { it.isNotBlank() },
                    if (p.error?.kind == PlaybackErrorKind.CardOut) CARD_OUT
                    else if (p.error != null) "Playback stopped; open player to retry"
                    else if (!frozen() && stalled()) "Buffering" else null).joinToString(", ")
                if (active && ready && p.previous) customActions = listOf(
                    CustomAccessibilityAction("Previous track") { previous(); true })
            }
            // This and the upward drag below each wait for their own axis to cross the touch slop and consume
            // the move that did; the other then stands down, so only one axis owns a gesture.
            .pointerInput(active, ready, rtl) {
                if (!active || !ready) return@pointerInput
                val minimum = MINI_SWIPE_MIN.toPx()
                val flick = MINI_SWIPE_FLICK_DP_PER_SECOND.toPx()
                // Left is next; in a right-to-left layout, right is.
                fun logical(x: Float) = if (rtl) -x else x
                awaitEachGesture {
                    val down = awaitFirstDown(requireUnconsumed = false)
                    val tracker = VelocityTracker()
                    tracker.addPosition(down.uptimeMillis, down.position)
                    var drag = 0f
                    val start = awaitHorizontalTouchSlopOrCancellation(down.id) { change, over ->
                        change.consume()
                        drag = over
                    } ?: return@awaitEachGesture
                    tracker.addPosition(start.uptimeMillis, start.position)
                    // The swipe belongs to the track it began on.
                    val item = latest.item?.mediaId
                    val hasNext = latest.next
                    val hasPrevious = latest.previous
                    fun show() {
                        val shown = clampedSwipeOffset(logical(swipeOffset(logical(drag), hasNext, hasPrevious)), size.width)
                        scope.launch { swipe.snapTo(shown) }
                    }
                    show()
                    var lifted = false
                    while (true) {
                        val change = awaitHorizontalDragOrCancellation(start.id) ?: break
                        tracker.addPosition(change.uptimeMillis, change.position)
                        if (change.changedToUpIgnoreConsumed()) { lifted = true; break }
                        drag += change.positionChange().x
                        change.consume()
                        show()
                    }
                    val action = if (!lifted || latest.item?.mediaId != item) SwipeAction.None
                        else miniSwipeAction(logical(drag), logical(tracker.calculateVelocity().x), size.width,
                            minimum, flick, hasNext, hasPrevious)
                    val width = size.width.toFloat()
                    scope.launch {
                        if (action == SwipeAction.None) { swipe.animateTo(0f, motionSpatial()); return@launch }
                        val away = logical(if (action == SwipeAction.Next) -width else width)
                        swipe.animateTo(away, motionShort())
                        if (action == SwipeAction.Next) skipNext() else skipPrevious()
                        swipe.snapTo(-away * 0.4f)
                        swipe.animateTo(0f, motionSpatial())
                    }
                }
            }
            // The keys do not change during a preview, as the player is still logically closed, so the
            // stream that began the drag is never torn down while it is carrying the player.
            .pointerInput(active, sheet) {
                if (!active || sheet == null) return@pointerInput
                var travel = 0f
                var baseline = 1f
                var startedAt = -1
                val trace = FlickTrace()
                fun owned() = playerPreviewOwned(sheet.previewing, startedAt, sheet.generation)
                // False if the change belongs to another finger.
                fun record(change: PointerInputChange): Boolean {
                    val finger = change.id.value
                    change.historical.forEach { if (!trace.sample(finger, it.uptimeMillis, it.position.y)) return false }
                    return trace.sample(finger, change.uptimeMillis, change.position.y)
                }
                fun follow(amount: Float) {
                    travel += amount
                    if (startedAt < 0 && playerPreviewMayBegin(travel)) {
                        // Usually closed, but perhaps still settling.
                        baseline = sheet.position.value
                        startedAt = sheet.beginPreview()
                    }
                    if (owned()) sheet.moveTo(playerSheetDragged(baseline, travel, sheet.travel))
                }
                fun release(upMillis: Long) {
                    // The release is judged on the whole gesture; the sheet follows post-slop travel.
                    val velocity = trace.releaseVelocity(upMillis)
                    val opens = playerPreviewOpens(sheet.previewing, startedAt, sheet.generation,
                        trace.travel, sheetReleaseDistance(sheet.travel, MINI_DRAG_OPEN.toPx()), canOpen,
                        velocity, SheetFlick(SHEET_FLICK_DP_PER_SECOND.toPx(), SHEET_FLICK_TRAVEL.toPx()))
                    val mine = owned()
                    // The presentation keeps this settle, or replaces it if the open is refused.
                    if (mine) sheet.settleTo(if (opens) 0f else 1f, sheetFractionVelocity(velocity, sheet.travel))
                    // In one event: ending the preview alone has the presentation put the sheet away.
                    if (opens) current()
                    if (mine) sheet.endPreview()
                }
                try {
                    // The same structure as detectVerticalDragGestures, which hides the touch-down,
                    // the batched points and the lift event this needs.
                    awaitEachGesture {
                        val down = awaitFirstDown(requireUnconsumed = false)
                        trace.down(down.id.value, down.uptimeMillis, down.position.y)
                        var overSlop = 0f
                        val drag = awaitVerticalTouchSlopOrCancellation(down.id) { change, over ->
                            change.consume()
                            overSlop = over
                        } ?: return@awaitEachGesture
                        travel = 0f
                        startedAt = -1
                        // Another finger crossed the slop. Nothing has begun yet, so nothing to undo.
                        if (!record(drag)) return@awaitEachGesture
                        follow(overSlop)
                        while (true) {
                            val change = awaitVerticalDragOrCancellation(drag.id)
                            // Cancelled, consumed elsewhere, or handed over to another finger.
                            if (change == null || !record(change)) {
                                if (owned()) sheet.endPreview()
                                break
                            }
                            if (change.changedToUpIgnoreConsumed()) {
                                release(change.uptimeMillis)
                                break
                            }
                            follow(change.positionChange().y)
                            change.consume()
                        }
                    }
                } finally {
                    // Torn down mid-preview: ending it has the presentation put the sheet away rather
                    // than leaving it part-way.
                    if (owned()) sheet.endPreview()
                }
            }) {
        MiniPlayerFace(p, position, ready, toggle, next, swipe = { swipe.value }, floating = floating,
            cover = morph?.miniCoverModifier() ?: Modifier, playing = playing, stalled = stalled, frozen = frozen)
    }
}

/**
 * Also drawn by the player's panel at the start of growing out of the mini player (PlayerMorph), so the
 * two read as one element. [swipe] is in pixels; a null [cover] leaves the cover's place empty.
 */
@Composable
internal fun MiniPlayerFace(p: PlaybackUi, position: () -> Long, ready: Boolean, toggle: () -> Unit,
    next: () -> Unit, swipe: () -> Float = { 0f }, cover: Modifier? = Modifier, floating: Boolean = false,
    playing: () -> Boolean = { p.playing }, stalled: () -> Boolean = { p.stalled },
    frozen: () -> Boolean = { false }) {
    Column {
        LinearProgressIndicator(progress = { progressFraction(position(), p.duration) },
            modifier = Modifier.fillMaxWidth().padding(horizontal = if (floating) FLOAT_PROGRESS_INSET else 0.dp)
                .height(2.dp).clearAndSetSemantics {})
        Row(Modifier.padding(start = 12.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
            verticalAlignment = Alignment.CenterVertically) {
            // Only the song slides; the controls stay where the thumb expects them.
            Row(Modifier.weight(1f).clearAndSetSemantics {}.clipToBounds().graphicsLayer {
                val moved = swipe()
                translationX = moved
                alpha = 1f - 0.7f * (kotlin.math.abs(moved) / size.width.coerceAtLeast(1f)).coerceAtMost(1f)
            }, verticalAlignment = Alignment.CenterVertically) {
            if (cover != null) Artwork(p.item?.mediaMetadata?.artworkUri?.toString(), Modifier.size(48.dp)
                .then(cover).clip(RoundedCornerShape(MINI_COVER_CORNER)), p.item?.coverSeed() ?: 0)
            else Spacer(Modifier.size(48.dp))
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(p.item?.mediaMetadata?.title?.toString().orEmpty(), maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleSmall.overGlass())
                MiniSubtitle(
                    p.error?.let { if (it.kind == PlaybackErrorKind.CardOut) CARD_OUT else "Playback stopped · open player to retry" },
                    p.item?.mediaMetadata?.artist?.toString().orEmpty(), stalled, frozen)
            }
            }
            MiniPlayButton(playing, frozen, ready, toggle)
            Control("next", "Next track", p.next && ready, next)
        }
    }
}

@Composable
private fun MiniSubtitle(problem: String?, artist: String, stalled: () -> Boolean, frozen: () -> Boolean) {
    // Plain holder so derivedStateOf never writes snapshot state while caching the last visible value.
    val lastStalled = remember { BooleanArray(1) }
    val shownStalled by remember(stalled, frozen) {
        derivedStateOf {
            if (frozen()) lastStalled[0] else stalled().also { lastStalled[0] = it }
        }
    }
    Text(
        problem ?: if (shownStalled) "Buffering…" else artist,
        maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall.overGlass(),
        color = if (LocalLiquidGlass.current != null) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

@Composable
private fun MiniPlayButton(playing: () -> Boolean, frozen: () -> Boolean, ready: Boolean, toggle: () -> Unit) {
    val lastPlaying = remember { BooleanArray(1) }
    val shownPlaying by remember(playing, frozen) {
        derivedStateOf {
            if (frozen()) lastPlaying[0] else playing().also { lastPlaying[0] = it }
        }
    }
    // Filled in the primary colour, so it does not blend into the mini player's tonal surface.
    val press = remember { MutableInteractionSource() }
    FilledIconButton(onClick = toggle, enabled = ready, shape = playButtonShape(shownPlaying, press), interactionSource = press,
        modifier = Modifier.semantics { contentDescription = if (shownPlaying) "Pause" else "Play" }) {
        Crossfade(shownPlaying, animationSpec = motionShort(), label = "mini play/pause") { isPlaying ->
            MuonIcon(if (isPlaying) "pause" else "play", Modifier.size(20.dp))
        }
    }
}
