package dev.avery.muon

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.animate
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.lerp

/**
 * A Back gesture over a page or tab. Until the gesture passes [PAGE_BACK_TRIGGER] the origin creeps toward
 * the layout's end ([peekCreepShift]); past it the whole step plays flat ([peekStepTransform]) and the
 * destination holds just short of rest ([peekHeldShift], [peekHeldAlpha]), easing a little nearer as the
 * finger pulls on ([peekHeldPull]), until the finger lifts to confirm or pulls back under [PAGE_BACK_CANCEL]
 * to return to the origin.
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
    /** The gesture's own progress, 0 to 1. */
    var progress by mutableFloatStateOf(0f)
        private set
    /** 1 in [heldPage]'s poised preview pose, 0 at rest. */
    val held = Animatable(0f)
    /**
     * [peekHeldPull] for the gesture posing [heldPage]. It stops following once that gesture lets go, is
     * cancelled or is overtaken, so [held] settles from the pose on screen.
     */
    var pull by mutableFloatStateOf(0f)
        private set
    /** The page the gesture started over, which creeps with the finger before the step. */
    var origin: Any? by mutableStateOf(null)
        private set
    /** The destination page posed by [held] while the finger stays down. */
    var heldPage: Any? by mutableStateOf(null)
        private set
    /** The gesture in hand has started the step to the destination. */
    var previewed = false
        private set
    /** A previous gesture's preview was still settling when this one began. */
    private var unsettled = false
    /** Let go: a step launched just before must not re-pose the destination after [held] settles. */
    private var committed = false
    /** The gesture in hand has posed [heldPage], so its progress moves [pull]. */
    private var holding = false
    private var destination: Any? = null
    /** Where a committed gesture lands, so [navigate] lets [held] settle there instead of cutting it. */
    private var landing: Any? = Nowhere

    // Jobs launched for a gesture lose ownership when a new gesture or a logical navigation starts, even
    // when the new Back sends no progress. Only [reset] stops [settle], so a second gesture over a settling
    // page carries on smoothly from its pose.
    private var generation = 0L
    private var transitionJob: Job? = null
    private var restoration: Job? = null
    private var settle: Job? = null

    fun interrupt() {
        generation++
        restoration?.cancel()
        restoration = null
        transitionJob?.cancel()
        transitionJob = null
    }

    /** Takes ownership for a new gesture from [origin] to [destination]. A gesture over a settling preview carries on. */
    fun begin(origin: Any? = null, destination: Any? = null, alone: Boolean = false): Long {
        unsettled = active
        interrupt()
        this.alone = alone
        this.origin = origin
        this.destination = destination
        progress = 0f
        landing = Nowhere
        previewed = false
        committed = false
        holding = false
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
        if (!progress.isNaN()) this.progress = progress.coerceIn(0f, 1f)
        if (holding && !committed) pull = peekHeldPull(this.progress)
        val next = peekTarget(previewed, progress)
        if (next == previewed) return
        previewed = next
        transitionJob?.cancel()
        // Stepping back leaves the destination in its held pose while it fades out; [reset] clears it.
        transitionJob = scope.launch {
            if (!owns(token)) return@launch
            if (next) {
                if (!alone && !committed) {
                    settle?.cancel()
                    held.snapTo(1f)
                    heldPage = destination
                    pull = peekHeldPull(this@BackPeek.progress)
                    holding = true
                }
                toDestination()
            } else toOrigin()
        }
    }

    /**
     * Let go, before the logical navigation, which must follow at once: nothing here suspends on an
     * animation, since a second Back cancels this handler's coroutine and would lose the commit. Whatever
     * is moving is left running for [navigate] to finish from where it is, and [held] settles in [scope].
     * A gesture that never moved anything is put away first, so the ordinary transition plays.
     */
    suspend fun commit(scope: CoroutineScope) {
        val moving = previewed || unsettled || transitionJob?.isActive == true
        transitionJob = null
        if (!moving) { reset(); return }
        committed = true
        landing = destination
        if (settle?.isActive != true && held.value != 0f) {
            settle = scope.launch { held.animateTo(0f, motionSpatialFull()) }
        }
    }

    /**
     * Runs on every logical change to [page]. A committed gesture landing on [page] lets [held] finish
     * settling before putting the preview away; any other navigation resets immediately so its ordinary
     * transition plays. [putAway] false keeps a page that left [alone] hidden until its tab returns.
     */
    suspend fun navigate(page: Any?, putAway: Boolean = true, transition: suspend () -> Unit) {
        val lands = landing != Nowhere && landing == page
        landing = Nowhere
        interrupt()
        val token = generation
        if (putAway && active && !lands) reset()
        transition()
        if (putAway && active) {
            settle?.join()
            if (owns(token)) reset()
        }
    }

    /** The gesture was cancelled: [restore] brings the origin back and eases any creep to rest, then resets. */
    fun cancelGesture(scope: CoroutineScope, token: Long, restore: suspend () -> Unit) {
        if (!owns(token) || !active) return
        transitionJob?.cancel()
        transitionJob = null
        previewed = false
        restoration = scope.launch {
            if (!owns(token)) return@launch
            coroutineScope {
                launch { restore() }
                if (progress != 0f) animate(progress, 0f, animationSpec = motionSpatialFull()) { value, _ -> progress = value }
            }
            settle?.join()
            if (owns(token)) reset()
        }
    }

    suspend fun slideAlone(away: Boolean) {
        aloneProgress.animateTo(if (away) 1f else 0f, tween(PAGE_BACK_STEP_MILLIS, easing = PageBackEasing))
    }

    suspend fun reset() {
        settle?.cancel()
        settle = null
        held.snapTo(0f)
        pull = 0f
        aloneProgress.snapTo(0f)
        progress = 0f
        heldPage = null
        origin = null
        destination = null
        landing = Nowhere
        active = false
        alone = false
        previewed = false
        unsettled = false
        committed = false
        holding = false
    }

    private object Nowhere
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
internal fun libraryBackPage(page: LibraryPage, fromSearch: Boolean, passed: PassedPage? = null): LibraryPage? = when {
    page == LibraryPage.Top -> null
    page is LibraryPage.Album && page.fromArtist != null -> LibraryPage.Artist(page.fromArtist, page.under)
    passed != null -> passed.page((page as? LibraryPage.Album)?.under?.minus(1) ?: (page as? LibraryPage.Artist)?.under?.minus(1) ?: 0)
    fromSearch -> null
    else -> LibraryPage.Top
}

/**
 * Search is another tab and is not composed under the Library, so there is no page to show underneath:
 * the page leaves over the app's ground.
 */
internal fun libraryBackLeavesForSearch(page: LibraryPage, fromSearch: Boolean, passed: PassedPage? = null): Boolean =
    fromSearch && page != LibraryPage.Top && libraryBackPage(page, fromSearch, passed) == null

private fun fraction(progress: Float): Float = if (progress.isNaN()) 0f else progress.coerceIn(0f, 1f)

private fun towardEnd(direction: LayoutDirection): Float = if (direction == LayoutDirection.Rtl) -1f else 1f

/** In pixels, toward the layout's end, as the paired step's leaving page goes. */
internal fun peekAloneShift(progress: Float, width: Float, direction: LayoutDirection): Float {
    if (width.isNaN() || width <= 0f) return 0f
    return towardEnd(direction) * PAGE_BACK_LEAVE_SHIFT * width * fraction(progress)
}

internal fun peekAloneAlpha(progress: Float): Float = 1f - fraction(progress)

/** In pixels, toward the layout's end: the origin's creep before the step, capped at the trigger so it carries on cleanly. */
internal fun peekCreepShift(progress: Float, width: Float, direction: LayoutDirection): Float {
    if (width.isNaN() || width <= 0f) return 0f
    return towardEnd(direction) * PAGE_BACK_CREEP * minOf(fraction(progress), PAGE_BACK_TRIGGER) * width
}

/**
 * How far a held gesture at [progress] eases the destination from its poised pose toward rest: 0 up to
 * [PAGE_BACK_TRIGGER], then decelerating to [PAGE_BACK_HELD_PULL] at the gesture's end.
 */
internal fun peekHeldPull(progress: Float): Float {
    val past = ((fraction(progress) - PAGE_BACK_TRIGGER) / (1f - PAGE_BACK_TRIGGER)).coerceAtLeast(0f)
    return PAGE_BACK_HELD_PULL * past * (2f - past)
}

/** The share of the poised pose shown: [held] scales whatever the [pull] leaves, so release settles from it. */
internal fun peekHeldPose(held: Float, pull: Float): Float = fraction(held) * (1f - fraction(pull))

internal fun peekHeldAlpha(held: Float): Float = lerp(1f, PAGE_BACK_HELD_ALPHA, fraction(held))

/** In pixels, toward the layout's start, holding the destination slightly off rest until release. */
internal fun peekHeldShift(held: Float, width: Float, direction: LayoutDirection): Float {
    if (width.isNaN() || width <= 0f) return 0f
    return -towardEnd(direction) * PAGE_BACK_HELD_SHIFT * width * fraction(held)
}

/**
 * Applied to each page [shown] while [BackPeek.active]: the origin creeps toward the end before the step,
 * the held destination waits poised near the start at [PAGE_BACK_HELD_ALPHA], and while [BackPeek.alone]
 * the page leaves on its own without showing the entering page underneath.
 */
internal fun Modifier.peekPage(peek: BackPeek, shown: Any?, entering: Boolean, direction: LayoutDirection): Modifier = graphicsLayer {
    if (peek.alone && entering) {
        alpha = 0f
        return@graphicsLayer
    }
    var shift = 0f
    if (shown == peek.origin) {
        shift += peekCreepShift(peek.progress, size.width, direction)
    }
    if (peek.alone) {
        val progress = peek.aloneProgress.value
        shift += peekAloneShift(progress, size.width, direction)
        alpha = peekAloneAlpha(progress)
    } else if (shown == peek.heldPage) {
        val held = peekHeldPose(peek.held.value, peek.pull)
        shift += peekHeldShift(held, size.width, direction)
        alpha = peekHeldAlpha(held)
    }
    translationX = shift
}
