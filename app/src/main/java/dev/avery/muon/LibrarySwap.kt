package dev.avery.muon

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private const val SWAP_LEAVES_MILLIS = 110
/** The new rows wait for the old ones to be nearly gone. */
internal const val SWAP_ROWS_WAIT_MILLIS = 60f
private val SwapEasing = CubicBezierEasing(0.2f, 1.1f, 0.3f, 1f)

private fun <T> swapIn(millis: Int): FiniteAnimationSpec<T> = tween(millis, delayMillis = SWAP_ROWS_WAIT_MILLIS.toInt(), easing = SwapEasing)
private fun <T> swapOut(): FiniteAnimationSpec<T> = tween(SWAP_LEAVES_MILLIS, easing = FastOutLinearInEasing)

/**
 * The Library changing between Tauon's songs and the offline ones. Both pages are drawn at once, laid out alike, so
 * what they share is left to the page coming in and seems to stand still, and only what differs moves.
 * [side] is where this page comes from and leaves to: 1 for the layout's end, -1 for its start.
 */
@Stable
internal class LibrarySwap(private val scope: AnimatedVisibilityScope, val side: Float, private val pixelsToEnd: Float) {
    /** Only while first composed; a page shown from the start never enters. */
    val entering: Boolean get() = scope.transition.currentState == EnterExitState.PreEnter

    private fun away(dp: Float) = (dp * pixelsToEnd * side).roundToInt()

    /** For what both pages have in the same place. */
    fun shared(modifier: Modifier): Modifier = with(scope) { modifier.animateEnterExit(EnterTransition.None, fadeOut(snap())) }

    /** For one line taking another's place. */
    fun line(modifier: Modifier): Modifier = with(scope) {
        modifier.animateEnterExit(fadeIn(swapIn(380)) + slideInVertically(swapIn(380)) { it / 3 }, fadeOut(swapOut()) + slideOutVertically(swapOut()) { -it / 4 })
    }

    /** For words inside something [shared]: at once, as the old ones went with their page. */
    fun words(modifier: Modifier): Modifier = with(scope) {
        modifier.animateEnterExit(fadeIn(tween(160), initialAlpha = 0.5f) + slideInVertically(tween(300, easing = SwapEasing)) { it / 3 }, ExitTransition.None)
    }

    /** For what only this page has. */
    fun own(modifier: Modifier): Modifier = with(scope) {
        modifier.animateEnterExit(fadeIn(swapIn(320)) + slideInHorizontally(swapIn(320)) { away(24f) }, fadeOut(swapOut()) + slideOutHorizontally(swapOut()) { away(16f) })
    }

    /** For a page of an album, artist or playlist, which the other side has nothing like. */
    fun page(modifier: Modifier): Modifier = with(scope) { modifier.animateEnterExit(fadeIn(motionMedium()), fadeOut(motionShort())) }

    /** For a whole list as its page leaves. Coming in, its rows move one by one ([Arrival]). */
    fun leavingList(modifier: Modifier): Modifier = with(scope) {
        modifier.animateEnterExit(EnterTransition.None, fadeOut(swapOut()) + slideOutHorizontally(swapOut()) { away(26f) })
    }
}

/** Null where the Library shows one page only, whose parts then stay put. */
internal val LocalLibrarySwap = staticCompositionLocalOf<LibrarySwap?> { null }

@Composable
internal fun rememberLibrarySwap(scope: AnimatedVisibilityScope, offline: Boolean): LibrarySwap {
    val pixelsToEnd = LocalDensity.current.density * if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    return remember(scope, offline, pixelsToEnd) { LibrarySwap(scope, if (offline) 1f else -1f, pixelsToEnd) }
}

@Composable internal fun Modifier.swapShared(): Modifier = LocalLibrarySwap.current?.shared(this) ?: this
@Composable internal fun Modifier.swapLine(): Modifier = LocalLibrarySwap.current?.line(this) ?: this
@Composable internal fun Modifier.swapWords(): Modifier = LocalLibrarySwap.current?.words(this) ?: this
@Composable internal fun Modifier.swapOwn(): Modifier = LocalLibrarySwap.current?.own(this) ?: this
@Composable internal fun Modifier.swapPage(): Modifier = LocalLibrarySwap.current?.page(this) ?: this
@Composable internal fun Modifier.swapLeavingList(): Modifier = LocalLibrarySwap.current?.leavingList(this) ?: this
