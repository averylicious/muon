package dev.avery.muon

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationEndReason
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.input.pointer.PointerInputChange
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** The least a slow release must travel; on a tall sheet [sheetReleaseDistance] asks for more. */
internal val PLAYER_DISMISS_DROP: Dp = 96.dp

/**
 * [baseline] is [PlayerSheet.position] when the finger took it over, possibly mid-settle, so grabbing a
 * moving sheet never snaps it; [travel] is the finger's own movement since, positive downwards. An
 * unmeasured sheet stays at its baseline.
 */
internal fun playerSheetDragged(baseline: Float, travel: Float, height: Float): Float =
    if (height > 0f) (baseline + travel / height).coerceIn(0f, 1f) else baseline.coerceIn(0f, 1f)

/** Shared by opening and closing. Starting values, not measured optima. */
internal const val SHEET_RELEASE_FRACTION = 0.3f
internal val SHEET_FLICK_DP_PER_SECOND: Dp = 600.dp
internal val SHEET_FLICK_TRAVEL: Dp = 24.dp

/** In pixels per second and pixels. Nothing counts as a flick for [None]. */
internal data class SheetFlick(val velocity: Float, val travel: Float) {
    companion object {
        val None = SheetFlick(Float.POSITIVE_INFINITY, Float.POSITIVE_INFINITY)
    }
}

/**
 * The detector reports no events while the finger is held still, and none at the lift, and the tracker
 * ages its samples against the newest one rather than the present, so a fast short pull and a still hold
 * would otherwise lift with the old speed. The tracker itself treats the same gap as the pointer stopping.
 */
internal const val SHEET_VELOCITY_EXPIRY_MILLIS = 40L

/** Zero if the finger had paused before it lifted. Both times are pointer uptime. */
internal fun sheetReleaseVelocity(measured: Float, lastMoveMillis: Long, releaseMillis: Long): Float =
    if (releaseMillis - lastMoveMillis > SHEET_VELOCITY_EXPIRY_MILLIS) 0f else measured

internal fun sheetReleaseDistance(height: Float, minimum: Float): Float =
    maxOf(height * SHEET_RELEASE_FRACTION, minimum)

/**
 * [travel] and [velocity] are positive towards the committing direction: up for opening, down for closing.
 * Travel is the finger's own, never where the sheet was when it was taken over.
 *
 * A fast stray jab does not commit. A flick away returns however far the finger had come, as a deliberate
 * reversal, while a slow drift back after a long pull does not undo it. [velocity] must be fitted over
 * recent movement, or the last tiny delta before lifting reads as a flick.
 */
internal fun sheetReleaseCommits(travel: Float, velocity: Float, distance: Float, flick: SheetFlick): Boolean =
    when {
        velocity >= flick.velocity -> travel >= flick.travel
        velocity <= -flick.velocity -> false
        else -> travel >= distance
    }

internal fun playerDismissCloses(drag: Float, threshold: Float, velocity: Float = 0f,
    flick: SheetFlick = SheetFlick.None): Boolean = sheetReleaseCommits(drag, velocity, threshold, flick)

/**
 * [startedAt] is the presentation the finger went down on and [now] the one it came up on: a drag is only
 * good for the player it began on.
 */
internal fun playerDismissCommits(startedAt: Int, now: Int, drag: Float, threshold: Float,
    velocity: Float = 0f, flick: SheetFlick = SheetFlick.None): Boolean =
    startedAt == now && playerDismissCloses(drag, threshold, velocity, flick)

/**
 * [open] mounts the player's host even at zero progress: an opening sheet would otherwise wait for
 * progress that only a mounted sheet can make.
 */
internal fun playerSheetPresent(open: Boolean, onScreen: Boolean): Boolean = open || onScreen

/** Keeping a settle keeps the release's speed. One the other way means an open was refused. */
internal fun playerSheetKeepsSettle(heading: Float?, target: Float, running: Boolean): Boolean =
    running && heading == target

/** Positive is towards closed in both. [height] is the sheet's travel; an unmeasured one gives 0. */
internal fun sheetFractionVelocity(pixelsPerSecond: Float, height: Float): Float =
    if (height > 0f) pixelsPerSecond / height else 0f

/**
 * Speed away from the target could carry the sheet to the other end first, and `Animatable` ends any
 * animation that hits a bound with `BoundReached`, whichever bound it is, leaving the sheet at the wrong
 * edge while the player is logically the opposite way.
 */
internal fun sheetSettleVelocity(target: Float, from: Float, velocity: Float): Float =
    if ((target - from) * velocity > 0f) velocity else 0f

/**
 * A bound short of the target should never end the animation ([sheetSettleVelocity]); if one does, it
 * finishes from rest. Cancellation ends it at once, including between the two steps.
 */
internal suspend fun Animatable<Float, AnimationVector1D>.settleSheet(target: Float, velocity: Float) {
    val result = animateTo(target, SheetSpring, sheetSettleVelocity(target, value, velocity))
    if (result.endReason == AnimationEndReason.BoundReached && value != target) {
        animateTo(target, SheetSpring, 0f)
    }
}

/**
 * Back ends a preview at once, and a new presentation bumps the generation, so a finger still down
 * afterwards can neither move nor open the player.
 */
internal fun playerPreviewOwned(previewing: Boolean, startedAt: Int, now: Int): Boolean =
    previewing && startedAt == now

/** [travel] and [velocity] are negative upwards. */
internal fun playerPreviewOpens(previewing: Boolean, startedAt: Int, now: Int, travel: Float,
    threshold: Float, eligible: Boolean, velocity: Float = 0f, flick: SheetFlick = SheetFlick.None): Boolean =
    playerPreviewOwned(previewing, startedAt, now) && miniDragOpens(travel, threshold, eligible, velocity, flick)

/**
 * Each preview gets a [generation] of its own, as does each presentation, so a gesture cancelled and
 * restarted before anything is presented cannot share a token with the one before it. [completions]
 * makes a preview's ending a new value even if it began and ended before composition saw it running:
 * whatever settles the sheet keys on that, not on a flag that may have flipped and flipped back unseen.
 */
internal data class SheetTurn(val generation: Int = 0, val previewing: Boolean = false,
    val completions: Int = 0) {
    fun begin() = copy(generation = generation + 1, previewing = true)
    fun end() = if (previewing) copy(previewing = false, completions = completions + 1) else this
    fun present() = copy(generation = generation + 1)
}

/**
 * The single owner of opening, closing and drag motion, so no two of them ever add up.
 *
 * [position] is `0` open and `1` closed: a fraction, because an opening sheet is composed before it is
 * measured and the window can change size mid-animation. [scope] must outlive the gesture detectors, so
 * motion survives one that is torn down or restarted.
 */
internal class PlayerSheet(private val scope: CoroutineScope, openAtStart: Boolean) {
    val position = Animatable(if (openAtStart) 0f else 1f)

    init {
        // A settle that carries a release's speed could otherwise overshoot: past open it would lift the
        // sheet off the bottom of the screen and show the library beneath, and around closed it would
        // flicker the host in and out.
        position.updateBounds(0f, 1f)
    }

    /**
     * How far Back has drawn an open player into a card ([heldCard]). Letting go leaves it there while [position] closes the player, so
     * the card is what turns into the mini player.
     */
    val held = Animatable(0f)
    /** 1 when Back came from the left edge, -1 from the right. */
    var heldSide = 1
        private set
    /** In pixels, down. */
    var heldDrift by mutableFloatStateOf(0f)
        private set
    private var holding: Job? = null

    fun hold(share: Float, side: Int, drift: Float) {
        holding?.cancel()
        heldSide = side
        heldDrift = drift
        holding = scope.launch { held.snapTo(share) }
    }

    private fun letGo() {
        holding?.cancel()
        holding = scope.launch { held.animateTo(0f, SheetSpring) }
    }

    private suspend fun carry(target: Float, velocity: Float) {
        position.settleSheet(target, velocity)
        if (target == 1f) { holding?.cancel(); held.snapTo(0f) }
    }

    private var settleTarget: Float? = null
    /** Composition sees this flip, never the float itself. */
    val onScreen by derivedStateOf { position.value < 1f }
    var height = 0f
    /** Null where the player rises from below the screen rather than growing out of the mini player. */
    var morphTravel: () -> Float? = { null }
    /** The edge's pixels between open and closed, which turn finger travel into [position]. */
    /** The same for a player that grows out of the panel sideways; null upright. */
    var sideTravel: () -> Float? = { null }
    val travel: Float get() = morphTravel() ?: sideTravel() ?: height
    var settle: Job? = null
        private set
    var turn by mutableStateOf(SheetTurn())
        private set
    val generation get() = turn.generation
    /** Logically open: false as soon as it starts leaving. */
    var open = openAtStart
        private set
    /** A finger is carrying a closed player up. Flips only twice per gesture, so composition may read it. */
    val previewing get() = turn.previewing

    /**
     * Holds the sheet where it is, and returns the preview's own generation, so callbacks arriving after
     * Back or a change of presentation can be recognised and refused ([playerPreviewOwned]).
     */
    fun beginPreview(): Int {
        moveTo(position.value)
        turn = turn.begin()
        return turn.generation
    }

    /** Leaves the position where it is: the next presentation opens the player or puts it away. */
    fun endPreview() {
        turn = turn.end()
    }

    /** Needed even at rest: a move can be waiting to run and would otherwise land on the next presentation. */
    fun stop() {
        settle?.cancel()
        settle = null
        settleTarget = null
    }

    /** Returns the job, so a detector can tell later whether its motion is still the one running. */
    fun moveTo(fraction: Float): Job {
        stop()
        return scope.launch { position.snapTo(fraction) }.also { settle = it }
    }

    /** [velocity] is in fractions of [travel] per second ([sheetFractionVelocity]). */
    fun settleTo(target: Float, velocity: Float = 0f): Job {
        stop()
        settleTarget = target
        if (target == 0f) letGo()
        return scope.launch { carry(target, velocity) }.also { settle = it }
    }

    fun settleBack(velocity: Float = 0f): Job = settleTo(0f, velocity)

    /**
     * Every change is a new presentation, so a drag begun on the last one cannot act on this one. The sheet
     * animates from wherever it is, so a drag that put the player away carries on down from there.
     */
    fun present(open: Boolean) {
        turn = turn.present()
        this.open = open
        val target = if (open) 0f else 1f
        if (open) letGo()
        if (playerSheetKeepsSettle(settleTarget, target, settle?.isActive == true)) return
        // Read before stopping: the cancelled settle only resets its velocity when it next runs, so what
        // the new settle would otherwise pick up depends on scheduling.
        val carried = position.velocity
        stop()
        settleTarget = target
        settle = scope.launch { carry(target, carried) }
    }
}

@Composable
internal fun rememberPlayerSheet(openAtStart: Boolean): PlayerSheet {
    val scope = rememberCoroutineScope()
    // Opened at start when restored open, so a rotation does not replay the opening.
    return remember(scope) { PlayerSheet(scope, openAtStart) }
}

/**
 * Corner and elevation (Material's own for a modal sheet) grow over the first pixels of a drag and are
 * nothing at rest, so the open player shows no corners or shadow tucked under the status bar.
 */
internal val PLAYER_SHEET_CORNER: Dp = 28.dp
internal val PLAYER_SHEET_ELEVATION: Dp = 1.dp
internal val PLAYER_SHEET_EDGE: Dp = 1.dp
private val PLAYER_HELD_ELEVATION: Dp = 8.dp

/**
 * Over pure black, neither the scrim nor a shadow can tell player and library apart; at rest there is no
 * outline, so the open player stays truly black edge to edge.
 */
internal fun playerSheetEdgeShown(dropped: Float, pureBlack: Boolean): Boolean = pureBlack && dropped > 0f

/**
 * How far the content may rise inside a dragged sheet: once the sheet's top edge has dropped below the
 * screen's, that much of the top inset protects nothing and reads as blank space above the handle.
 */
internal fun playerInsetReclaimed(dropped: Float, topInset: Float): Float =
    dropped.coerceIn(0f, maxOf(topInset, 0f))

/**
 * Where the sheet's top edge is drawn when the finger has moved the sheet [dropped] pixels: lower again by
 * what the content rises inside it ([playerInsetReclaimed]), so the content moves exactly with the finger.
 * Were the edge to follow the finger, the grabber would slide out from under it by up to the top inset.
 */
internal fun playerSheetEdgeDrop(dropped: Float, topInset: Float): Float =
    if (dropped <= 0f) 0f else dropped + playerInsetReclaimed(dropped, topInset)

/**
 * Moves placement rather than padding on purpose: changing the content's constraints mid-drag would
 * restart the drag's own detector, which is keyed on the player's height, and could flip the player
 * between its fixed and scrolling layouts, jumping the artwork. The drag is read in placement only.
 */
internal fun Modifier.reclaimTopInset(state: PlayerSheet?, insets: WindowInsets): Modifier =
    if (state == null) this else offset {
        // In hand, the panel is not under the status bar's reach in the first place.
        val dropped = if (state.held.value > 0f || state.sideTravel() != null) 0f else state.position.value * state.travel
        IntOffset(0, -playerInsetReclaimed(dropped, insets.getTop(this).toFloat()).roundToInt())
    }

/**
 * The position is read while drawing, so following a finger never recomposes the player.
 *
 * [edge] is the outline colour for a pure black theme, null otherwise ([playerSheetEdgeShown]).
 */
internal fun Modifier.playerSheet(state: PlayerSheet, insets: WindowInsets, edge: Color? = null,
    morph: PlayerMorph? = null): Modifier =
    run {
        val outline = Path()
        graphicsLayer {
            val held = morph?.held()
            if (held != null) {
                translationY = held.panel.top
                shape = RoundRectClip { held.outline() }
                clip = true
                // Under see-through ground the shadow would show.
                shadowElevation = PLAYER_HELD_ELEVATION.toPx() * (1f - state.position.value) * if (morph.side() != null) morph.cardGround() ?: 1f else 1f
                return@graphicsLayer
            }
            val side = morph?.side()
            if (side != null) {
                val open = 1f - state.position.value
                if (open >= 1f) return@graphicsLayer
                shape = RoundRectClip { sideGrowRect(it, side, open, PLAYER_SHEET_CORNER.toPx()) }
                clip = true
                return@graphicsLayer
            }
            val dropped = playerSheetEdgeDrop(state.position.value * state.travel, insets.getTop(this).toFloat())
            if (dropped <= 0f) return@graphicsLayer
            translationY = dropped
            val open = 1f - state.position.value
            val bottom = morph?.bottom(open)
            if (bottom != null) {
                // Growing out of the mini player (PlayerMorph). No alpha: the panel is the mini player,
                // not something fading in over it.
                val box = morph?.takeIf { it.floating }?.miniBox()
                val sheetCorner = PLAYER_SHEET_CORNER.toPx()
                val capsule = if (box == null) 0f else barRadius(box.height, morph?.floatRound ?: 1f, LEAST_BAR_CORNER.toPx())
                shape = if (box != null) RoundRectClip { capsuleGrowRect(it, box, open, bottom - dropped, sheetCorner, dropped, capsule) }
                    else TopRoundedClip(minOf(dropped, lerp(MINI_PLAYER_CORNER.toPx(), sheetCorner, open)), bottom - dropped)
            } else {
                val corner = minOf(dropped, PLAYER_SHEET_CORNER.toPx())
                shape = RoundedCornerShape(topStart = corner, topEnd = corner)
            }
            clip = true
            // A layer draws its own shadow outside its clip, so the edge stays visible.
            shadowElevation = minOf(dropped, PLAYER_SHEET_ELEVATION.toPx())
        }.drawWithContent {
            drawContent()
            val held = morph?.held()
            if (held != null) {
                if (edge != null) drawRoundRect(edge.copy(alpha = edge.alpha * (1f - state.position.value)), Offset(held.panel.left, 0f), held.panel.size,
                    CornerRadius(held.topCorner), Stroke(2 * PLAYER_SHEET_EDGE.toPx()))
                return@drawWithContent
            }
            val side = morph?.side()
            if (side != null) {
                val open = 1f - state.position.value
                if (edge != null && open < 1f) drawOutline(Outline.Rounded(sideGrowRect(size, side, open, PLAYER_SHEET_CORNER.toPx())), edge, style = Stroke(2 * PLAYER_SHEET_EDGE.toPx()))
                return@drawWithContent
            }
            val dropped = playerSheetEdgeDrop(state.position.value * state.travel, insets.getTop(this).toFloat())
            if (!playerSheetEdgeShown(dropped, pureBlack = edge != null) || edge == null) return@drawWithContent
            // The edge traces the full width, and the floating panel is narrower while it grows.
            if (morph != null && morph.floating && morph.growing()) return@drawWithContent
            drawTopEdge(outline, edge, minOf(dropped, PLAYER_SHEET_CORNER.toPx()), PLAYER_SHEET_EDGE.toPx())
        }
    }

/**
 * Drawn half a stroke inside the layer's clip, on a concentric radius, so the clip cannot shave the line
 * thin. The sides and bottom sit at the screen's own edges, so they have none.
 */
private fun DrawScope.drawTopEdge(path: Path, color: Color, corner: Float, width: Float) {
    val inset = width / 2f
    val radius = (corner - inset).coerceAtLeast(0f)
    val right = size.width - inset
    path.reset()
    path.moveTo(inset, inset + radius)
    if (radius > 0f) path.arcTo(Rect(inset, inset, inset + 2 * radius, inset + 2 * radius), 180f, 90f, false)
    path.lineTo(right - radius, inset)
    if (radius > 0f) path.arcTo(Rect(right - 2 * radius, inset, right, inset + 2 * radius), 270f, 90f, false)
    drawPath(path, color, style = Stroke(width))
}

/**
 * Dragging the player's top bar down puts it away. Only the bar drags: the content below keeps its own
 * scrolling, swipe and sliders, and dragging the whole player would need a nested-scroll design. The
 * travel is kept in the pointer handler rather than in state, so following a finger recomposes nothing.
 *
 * [collapse] must read the app's current state when it is called rather than close over it: a drag
 * can end long after it began, and by then Lyrics may have opened over the player, or the player
 * may have gone.
 *
 * With a [side] the player goes back to the panel there, 1 on the right and -1 on the left, so it is dragged that way instead.
 */
internal fun Modifier.dismissDrag(state: PlayerSheet?, height: Float, side: Int = 0, collapse: () -> Unit): Modifier =
    // The detector is torn down with the player, so a drag cannot carry on moving the next one.
    if (state == null) this else pointerInput(state, height, side) {
        var drag = 0f
        var baseline = 0f
        var startedAt = state.generation
        // The last motion this detector started, so it only cleans up after itself.
        var mine: Job? = null
        // Fed the accumulated travel rather than the position within the grabber, which moves with the
        // finger and so would read almost no velocity.
        val tracker = VelocityTracker()
        var lastMove = 0L
        // Only an open player rests at the top; a closing one belongs to the presentation.
        fun restore(velocity: Float = 0f) { if (state.open) mine = state.settleBack(velocity) }
        try {
            val start: (Offset) -> Unit = {
                // Holding the sheet is itself motion this detector owns, so a detector torn down
                // before the finger has moved still puts back the sheet it stopped.
                baseline = state.position.value
                drag = 0f
                startedAt = state.generation
                tracker.resetTracking()
                mine = state.moveTo(baseline)
            }
            val follow = { change: PointerInputChange, amount: Float ->
                drag += if (side == 0) amount else amount * side
                lastMove = change.uptimeMillis
                tracker.addPosition(change.uptimeMillis, Offset(0f, drag))
                mine = state.moveTo(playerSheetDragged(baseline, drag, state.travel))
            }
            val end = {
                // Pointer times are MotionEvent event times, on the same clock as uptimeMillis.
                val velocity = sheetReleaseVelocity(tracker.calculateVelocity().y, lastMove,
                    SystemClock.uptimeMillis())
                val speed = sheetFractionVelocity(velocity, state.travel)
                if (playerDismissCommits(startedAt, state.generation, drag,
                        sheetReleaseDistance(state.travel, PLAYER_DISMISS_DROP.toPx()), velocity,
                        SheetFlick(SHEET_FLICK_DP_PER_SECOND.toPx(), SHEET_FLICK_TRAVEL.toPx()))) {
                    // The presentation keeps this settle, so this detector must not tidy it back up.
                    state.settleTo(1f, speed)
                    mine = null
                    collapse()
                } else restore(speed)
            }
            if (side != 0) detectHorizontalDragGestures(start, end, { restore() }, follow)
            else detectVerticalDragGestures(start, end, { restore() }, follow)
        } finally {
            // Resizing the window restarts this detector, and the player leaving tears it down. If the
            // player has been closed or reopened since, the running animation belongs to the
            // presentation: cancelling it would stop the sheet half-way and leave it mounted.
            if (mine != null && state.settle === mine) {
                state.stop()
                restore()
            }
        }
    }
