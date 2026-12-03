package dev.avery.muon

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.LayoutDirection

/**
 * A Back gesture over a page. The page on show stays still until the gesture passes [PAGE_BACK_TRIGGER],
 * then the whole step plays as the button's Back would, flat ([peekStepTransform]); drawn back under
 * [PAGE_BACK_CANCEL], it plays back again. The transitions run to their end rather than following the
 * finger, so neither page is ever left part-faded.
 */
@Stable
internal class BackPeek {
    /**
     * A gesture has sent progress, or what it moved is still settling (after a commit or a cancel). Shared
     * pictures stay off meanwhile: they are drawn above the pages and would part from a page that slides.
     */
    var active by mutableStateOf(false)
    /**
     * Back leaves for a screen that is not composed underneath (Search), so nothing comes in: the page
     * leaves over the app's ground by [aloneProgress] alone, and stays hidden once it has gone.
     */
    var alone by mutableStateOf(false)
    /** 0 at rest, 1 once a page leaving [alone] has gone. */
    val aloneProgress = Animatable(0f)
    /** The gesture in hand has started the step to the destination. */
    var previewed = false
        private set
    /** A previous gesture's preview was still settling when this one began. */
    private var unsettled = false

    // Jobs launched for a gesture lose ownership when a new gesture or a logical navigation starts, even
    // when the new Back sends no progress.
    private var generation = 0L
    private var transitionJob: Job? = null
    private var restoration: Job? = null

    fun interrupt() {
        generation++
        restoration?.cancel()
        restoration = null
        transitionJob?.cancel()
        transitionJob = null
    }

    /** Takes ownership for a new gesture. A gesture over a preview still settling carries on from it. */
    fun begin(alone: Boolean = false): Long {
        unsettled = active
        interrupt()
        this.alone = alone
        previewed = false
        return generation
    }

    fun owns(token: Long): Boolean = generation == token

    /**
     * Takes one progress event. Not suspending, so the gesture's events are never held up behind a
     * transition: each crossing launches the step in [scope], replacing the one before, and the step
     * animates from wherever that one had got to.
     *
     * The handler collects the events itself and calls this for each: activity-compose's lint requires
     * the `collect` to be written in the handler's own lambda.
     */
    fun step(scope: CoroutineScope, token: Long, progress: Float,
        toDestination: suspend () -> Unit, toOrigin: suspend () -> Unit) {
        if (!owns(token)) return
        active = true
        val next = peekTarget(previewed, progress)
        if (next == previewed) return
        previewed = next
        transitionJob?.cancel()
        transitionJob = scope.launch { if (owns(token)) { if (next) toDestination() else toOrigin() } }
    }

    /**
     * Let go, before the logical navigation. Whatever is moving is left running for the page's own
     * effect to finish from where it is, never awaited here: a second Back cancels this handler's
     * coroutine at once and would lose the commit. A gesture that never moved anything is put away
     * first, so the button's ordinary transition plays, shared pictures and all.
     */
    suspend fun commit() {
        val moving = previewed || unsettled || transitionJob?.isActive == true
        transitionJob = null
        if (!moving) reset()
    }

    /** The gesture was cancelled: [restore] brings the page on show back, then the preview is put away. */
    fun cancelGesture(scope: CoroutineScope, token: Long, restore: suspend () -> Unit) {
        if (!owns(token) || !active) return
        transitionJob?.cancel()
        transitionJob = null
        previewed = false
        restoration = scope.launch {
            if (owns(token)) {
                restore()
                if (owns(token)) reset()
            }
        }
    }

    suspend fun slideAlone(away: Boolean) {
        aloneProgress.animateTo(if (away) 1f else 0f, tween(PAGE_BACK_STEP_MILLIS, easing = PageBackEasing))
    }

    suspend fun reset() {
        aloneProgress.snapTo(0f)
        active = false
        alone = false
        previewed = false
        unsettled = false
    }
}

internal enum class PreparedStep { Snap, SeekThenAnimate, Animate }

internal fun <S> preparedTransitionStep(current: S, target: S, fraction: Float, desired: S): PreparedStep = when {
    current == desired && fraction == 0f && target != desired -> PreparedStep.Snap
    current == target && target != desired -> PreparedStep.SeekThenAnimate
    target == desired && fraction == 0f && current != desired -> PreparedStep.SeekThenAnimate
    else -> PreparedStep.Animate
}

/**
 * Composes [target] at fraction 0 before animating to it when this transition is at rest or still sitting at
 * fraction 0. `SeekableTransitionState.animateTo` otherwise records its start frame time before a newly
 * composed page finishes laying out, so cold-composing a heavy page like `LibraryPage.Top` can spend the
 * entire slide duration before frame 1 draws. `seekTo(0f, target)` composes first and leaves the frame clock
 * unset so `animateTo` starts from 0 on the next fresh frame.
 */
internal suspend fun <S> SeekableTransitionState<S>.animatePreparedTo(target: S) {
    when (preparedTransitionStep(currentState, targetState, fraction, target)) {
        PreparedStep.Snap -> snapTo(target)
        PreparedStep.SeekThenAnimate -> {
            seekTo(0f, target)
            animateTo(target)
        }
        PreparedStep.Animate -> animateTo(target)
    }
}

/**
 * Whether the gesture shows the destination, given whether it already does. The gap between
 * [PAGE_BACK_TRIGGER] and [PAGE_BACK_CANCEL] keeps a finger resting near either from flipping the pages to
 * and fro.
 */
internal fun peekTarget(previewed: Boolean, progress: Float): Boolean = when {
    progress.isNaN() -> previewed
    previewed -> progress > PAGE_BACK_CANCEL
    else -> progress >= PAGE_BACK_TRIGGER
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
 * the page leaves over the app's ground.
 */
internal fun libraryBackLeavesForSearch(page: LibraryPage, fromSearch: Boolean): Boolean =
    fromSearch && page != LibraryPage.Top && libraryBackPage(page, fromSearch) == null

private fun fraction(progress: Float): Float = if (progress.isNaN()) 0f else progress.coerceIn(0f, 1f)

/** In pixels, toward the layout's end, as the paired step's leaving page goes. */
internal fun peekAloneShift(progress: Float, width: Float, direction: LayoutDirection): Float {
    if (width.isNaN() || width <= 0f) return 0f
    val sign = if (direction == LayoutDirection.Rtl) -1f else 1f
    return sign * PAGE_BACK_LEAVE_SHIFT * width * fraction(progress)
}

internal fun peekAloneAlpha(progress: Float): Float = 1f - fraction(progress)

/**
 * For every page while [BackPeek.alone]. An [entering] page is the one the commit leads to under the tab
 * that is fading away for Search, so it is never shown.
 */
internal fun Modifier.peekAlone(peek: BackPeek, direction: LayoutDirection, entering: Boolean): Modifier = graphicsLayer {
    if (entering) {
        alpha = 0f
    } else {
        val progress = peek.aloneProgress.value
        translationX = peekAloneShift(progress, size.width, direction)
        alpha = peekAloneAlpha(progress)
    }
}
