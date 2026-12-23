package dev.avery.muon

import androidx.compose.animation.AnimatedContentTransitionScope
import androidx.compose.animation.AnimatedContentTransitionScope.SlideDirection
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.sign

/**
 * Identity alone: a page that carried its data would count as a new page whenever a refresh changed it,
 * and replay its entrance.
 */
internal sealed interface LibraryPage {
    val key: String

    data object Top : LibraryPage { override val key = "top" }
    data class Playlist(val id: String) : LibraryPage { override val key = "playlist:$id" }
    data class Artist(val artistKey: String) : LibraryPage { override val key = "artist:$artistKey" }
    /** [fromArtist] is the artist page it was opened over, which Back returns to. */
    data class Album(val albumKey: String, val fromArtist: String? = null) : LibraryPage {
        override val key = "album:$albumKey"
    }
}

internal fun libraryPage(openPlaylist: String?, artistPage: Boolean, artistKey: String?,
    albumPage: Boolean = false, albumKey: String? = null): LibraryPage = when {
    openPlaylist != null -> LibraryPage.Playlist(openPlaylist)
    albumPage && albumKey != null -> LibraryPage.Album(albumKey, if (artistPage) artistKey else null)
    artistPage && artistKey != null -> LibraryPage.Artist(artistKey)
    else -> LibraryPage.Top
}

internal enum class LibraryMotion { Forward, Back, Across }

internal fun libraryMotion(from: LibraryPage, to: LibraryPage): LibraryMotion {
    val depth = { page: LibraryPage ->
        when {
            page == LibraryPage.Top -> 0
            page is LibraryPage.Album && page.fromArtist != null -> 2
            else -> 1
        }
    }
    return when {
        depth(to) > depth(from) -> LibraryMotion.Forward
        depth(to) < depth(from) -> LibraryMotion.Back
        else -> LibraryMotion.Across
    }
}

/**
 * Material's shared-axis distance: fixed rather than a fraction of the width, so it reads the same on a
 * phone and a tablet.
 */
internal val LIBRARY_PAGE_SHIFT: Dp = 30.dp

internal fun pageShift(full: Int, shiftPx: Int): Int = full.sign * minOf(shiftPx, abs(full))

/** [backGesture]: the step is a Back gesture's ([BackPeek]), or the gesture's step reversed when cancelled. */
internal fun AnimatedContentTransitionScope<LibraryPage>.libraryPageTransform(shiftPx: Int,
    backGesture: Boolean = false): ContentTransform {
    val step = { forward: Boolean -> if (backGesture) peekStepTransform(forward) else stepTransform(forward, shiftPx) }
    return when (libraryMotion(initialState, targetState)) {
        LibraryMotion.Forward -> step(true)
        LibraryMotion.Back -> step(false)
        LibraryMotion.Across -> fadeIn(motionMedium()) togetherWith fadeOut(motionShort())
    }
}

internal fun <S> AnimatedContentTransitionScope<S>.stepTransform(forward: Boolean, shiftPx: Int): ContentTransform {
    val towards = if (forward) SlideDirection.Start else SlideDirection.End
    return (slideIntoContainer(towards, motionSpatial()) { pageShift(it, shiftPx) } + fadeIn(motionMedium()))
        .togetherWith(slideOutOfContainer(towards, motionSpatial()) { pageShift(it, shiftPx) } + fadeOut(motionShort()))
}

/** [full] is the signed full-width slide the container offers; the share keeps its sign. */
internal fun peekShift(full: Int, share: Float): Int = (full * share).roundToInt()

/**
 * [stepTransform] for a Back gesture, which plays it whole once past its threshold: a fraction of the width
 * rather than a fixed distance, so the leaving page is seen to go toward the layout's end (the navigation's
 * direction, not the finger's edge), with nothing drawn behind either page but the scaffold's ground. Both
 * pages always run to the end, so a page is never held part-faded.
 */
internal fun <S> AnimatedContentTransitionScope<S>.peekStepTransform(forward: Boolean): ContentTransform {
    val towards = if (forward) SlideDirection.Start else SlideDirection.End
    val slide = tween<IntOffset>(PAGE_BACK_STEP_MILLIS, easing = PageBackEasing)
    return (slideIntoContainer(towards, slide) { peekShift(it, PAGE_BACK_ENTER_SHIFT) } +
        fadeIn(tween(PAGE_BACK_FADE_IN_MILLIS, delayMillis = PAGE_BACK_FADE_IN_DELAY_MILLIS)))
        .togetherWith(
            slideOutOfContainer(towards, slide) { peekShift(it, PAGE_BACK_LEAVE_SHIFT) } +
                fadeOut(tween(PAGE_BACK_FADE_OUT_MILLIS))
        )
}

/**
 * A leaving page takes no touches, and no TalkBack focus: a quick second tap could otherwise open another
 * artist from a list already on its way out, or play from a page already closed.
 */
internal fun Modifier.leaving(leaving: Boolean): Modifier = if (!leaving) this else
    clearAndSetSemantics {}.pointerInput(Unit) {
        awaitPointerEventScope {
            while (true) awaitPointerEvent(PointerEventPass.Initial).changes.forEach { it.consume() }
        }
    }

/**
 * The seekable page state hears of a closed page a frame late, so the page is composed once more with its data
 * already gone and the transition not yet [leaving]. A page a Back gesture previews is [arriving], not closing.
 */
internal fun pageClosing(leaving: Boolean, arriving: Boolean, shown: LibraryPage, open: LibraryPage): Boolean =
    leaving || !arriving && shown.key != open.key

private class Kept<T>(var value: T)

/**
 * A closing page keeps the last [value] it showed until it has gone. A page still on show always gets
 * [value] itself, so one waiting for new data cannot show old data in the meantime.
 */
@Composable
internal fun <T> keptWhileLeaving(leaving: Boolean, value: T): T {
    val kept = remember { Kept(value) }
    if (!leaving) kept.value = value
    return kept.value
}
