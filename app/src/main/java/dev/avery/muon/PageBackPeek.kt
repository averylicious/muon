package dev.avery.muon

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.activity.BackEventCompat
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp

/**
 * A page drawn as a card while Back previews, following Android's predictive back guidance for a detached
 * surface: https://developer.android.com/design/ui/mobile/guides/patterns/predictive-back
 */
@Stable
internal class BackPeek {
    /** A Back gesture is previewing, or the preview is still finishing (commit or cancel). */
    var active by mutableStateOf(false)
    /** 0 to 1 as the system reports it, before [peekEased]. */
    val progress = Animatable(0f)
    /** The commit: 0 while held, 1 once the card has gone. */
    val commit = Animatable(0f)
    var edge by mutableIntStateOf(BackEventCompat.EDGE_LEFT)
    /** The finger's vertical travel since the gesture's first event, in pixels. */
    var drag by mutableFloatStateOf(0f)
    private var startY = Float.NaN
    private var awaitingFirstProgress = false
    /**
     * Back leaves for a screen that is not composed underneath (Search), so the card is over the app's
     * own ground and stays hidden once it has gone.
     */
    var alone by mutableStateOf(false)

    // A cancelled gesture repairs its page in the composition scope. That job must lose ownership
    // when a new gesture or logical navigation starts, even if the new Back has no progress events.
    private var generation = 0L
    private var restoration: Job? = null

    fun interrupt() {
        generation++
        restoration?.cancel()
        restoration = null
    }

    /** Takes ownership for a new gesture. The card waits for [follow], for a gesture with a finger behind it. */
    fun begin(alone: Boolean = false): Long {
        interrupt()
        this.alone = alone
        startY = Float.NaN
        awaitingFirstProgress = true
        return generation
    }

    /**
     * Takes one progress event of the gesture that last called [begin].
     *
     * The card appears with the first of them, not when the gesture starts. A button or hardware
     * Back completes with no events at all, so the card stays off and the page gets its ordinary
     * transition. A gesture that takes over a cancelled one still settling carries on from that card,
     * and one whose card was put away under it by a logical navigation does not bring it back.
     *
     * [show] puts what is underneath in place. It runs with the first event only, after [active] is
     * set, because a seeking transition waits for the composition that has to see it. The handler
     * collects the events itself and calls this for each: activity-compose's lint requires the
     * `collect` to be written in the handler's own lambda.
     */
    suspend fun follow(event: BackEventCompat, show: suspend () -> Unit = {}) {
        if (awaitingFirstProgress) {
            awaitingFirstProgress = false
            if (!active) { drag = 0f; active = true }
            commit.snapTo(0f)
            show()
        }
        edge = event.swipeEdge
        if (startY.isNaN()) startY = event.touchY
        drag = event.touchY - startY
        progress.snapTo(event.progress)
    }

    fun owns(token: Long): Boolean = generation == token

    fun restore(scope: CoroutineScope, token: Long, action: suspend () -> Unit) {
        if (!owns(token)) return
        restoration = scope.launch { if (owns(token)) action() }
    }

    suspend fun reset() {
        progress.snapTo(0f)
        commit.snapTo(0f)
        drag = 0f
        active = false
        alone = false
    }
}

/** Null at the top, and where Back leaves the Library (a page opened from Search). */
internal fun libraryBackPage(page: LibraryPage, fromSearch: Boolean): LibraryPage? = when {
    page == LibraryPage.Top -> null
    page is LibraryPage.Album && page.fromArtist != null -> LibraryPage.Artist(page.fromArtist)
    fromSearch -> null
    else -> LibraryPage.Top
}

/**
 * Search is another tab and is not composed under the Library, so there is no page to show underneath:
 * the card shrinks over the app's ground.
 */
internal fun libraryBackLeavesForSearch(page: LibraryPage, fromSearch: Boolean): Boolean =
    fromSearch && page != LibraryPage.Top && libraryBackPage(page, fromSearch) == null

internal fun peekEased(progress: Float): Float = PageBackEasing.transform(progress.coerceIn(0f, 1f))

/**
 * What a card at [PAGE_BACK_SCALE] leaves free at each side of a window [widthDp] wide, less an 8 dp
 * margin. The same rule bounds the vertical shift, from the height.
 */
internal fun peekShiftDp(widthDp: Float): Float = maxOf(0f, widthDp / 20f - 8f)

/**
 * [follow] is [backFollow]'s share, scaled by the gesture's [eased] progress so the card never comes
 * nearer the top or bottom than its 8 dp margin.
 */
internal fun peekLiftDp(heightDp: Float, follow: Float, eased: Float): Float =
    peekShiftDp(heightDp) * follow.coerceIn(-1f, 1f) * eased.coerceIn(0f, 1f)

/**
 * The leaving page needs no exit of its own: a seeking transition keeps both pages composed until it
 * finishes, and [peekCard] moves the leaving one.
 */
internal fun peekTransform(): ContentTransform =
    ContentTransform(EnterTransition.None, ExitTransition.None, targetContentZIndex = -1f, sizeTransform = null)

/**
 * Library pages draw no ground of their own (the scaffold does), so without [ground] inside the rounded
 * clip the page underneath shows through and only the header seems to shrink.
 */
internal fun Modifier.peekCard(peek: BackPeek, ground: Color): Modifier = graphicsLayer {
    val p = peekEased(peek.progress.value)
    val c = peek.commit.value
    val sign = if (peek.edge == BackEventCompat.EDGE_RIGHT) -1f else 1f
    val scale = lerp(1f, PAGE_BACK_SCALE, p) * lerp(1f, 0.94f, c)
    scaleX = scale
    scaleY = scale
    translationX = sign * (peekShiftDp(size.width / density) * p + 24f * c).dp.toPx()
    translationY = peekLiftDp(size.height / density, backFollow(peek.drag, size.height), p).dp.toPx()
    alpha = 1f - c
    shape = RoundedCornerShape(PAGE_BACK_CORNER * p)
    clip = true
    shadowElevation = lerp(0f, 8f, p).dp.toPx()
}.background(ground)

private fun peekDim(peek: BackPeek): Float = PAGE_BACK_DIM * peekEased(peek.progress.value) * (1f - peek.commit.value)

internal fun Modifier.peekParent(peek: BackPeek): Modifier = drawWithContent {
    drawContent()
    val dim = peekDim(peek)
    if (dim > 0f) drawRect(Color.Black.copy(alpha = dim))
}

/**
 * Behind a card that has no page underneath ([BackPeek.alone]), so it still reads against a ground of its
 * own colour. Put before [peekCard], so it is drawn outside the card's layer and stays the full size.
 */
internal fun Modifier.peekBackdrop(peek: BackPeek): Modifier = drawBehind {
    val dim = peekDim(peek)
    if (dim > 0f) drawRect(Color.Black.copy(alpha = dim))
}
