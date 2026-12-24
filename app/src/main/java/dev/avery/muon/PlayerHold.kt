package dev.avery.muon

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.Composable
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.util.lerp

// Of Now Playing's own cover.
private const val HELD_COVER = 0.74f
private const val HELD_TITLES = 0.84f
private const val HELD_CONTENT = 0.8f
private const val HELD_CONTROLS_FADE = 2.4f
private const val HELD_CLOSE_FADE = 2.6f
private const val HELD_HEIGHT_LEAD = 1.3f
// How much of the library's dimming and blur a whole gesture lifts.
private const val HELD_REVEAL = 0.85f

/** Everything where it rests, in pixels of the app's root. [titles] is no wider than its text. */
internal class HoldPlaces(val root: Size, val mini: Rect, val miniCover: Rect, val cover: Rect, val titles: Rect,
    /** [mini]'s corners, at its top and its bottom. */
    val miniTop: Float, val miniBottom: Float, val dp: Float, val rtl: Boolean = false)

/** [cover] and [titles] are in pixels of the app's root, like [panel]. [left] is where the player's own contents start inside [panel]. */
internal class HeldPlayer(val panel: Rect, val topCorner: Float, val bottomCorner: Float, val cover: Rect, val titles: Offset,
    val titleScale: Float, val titleAlpha: Float, val left: Float, val scale: Float, val controlsAlpha: Float) {
    fun outline() = RoundRect(panel.left, 0f, panel.right, panel.height, CornerRadius(topCorner), CornerRadius(topCorner),
        CornerRadius(bottomCorner), CornerRadius(bottomCorner))
}

/**
 * The player in hand during Back: [held] of the way from the whole screen to a card of its cover and titles, and [closed] of the way from
 * there to the mini player. It leans to the [side] the finger came from (1 from the left) and follows it up and down by some of [drift].
 */
internal fun heldPlayer(places: HoldPlaces, held: Float, closed: Float, side: Int, drift: Float): HeldPlayer {
    val dp = places.dp
    val room = 12f * dp
    val coverSide = places.cover.width * HELD_COVER
    val width = coverSide + 2 * room
    val inset = 18f * dp
    val titleScale = minOf(HELD_TITLES, (width - 2 * inset) / places.titles.width.coerceAtLeast(1f))
    val titleTop = room + coverSide + 11f * dp
    val below = 16f * dp
    val height = titleTop + places.titles.height * titleScale + below

    // Inside the panel, so what it holds moves with it.
    val heldCover = lerp(places.cover, Rect(Offset(room, room), Size(coverSide, coverSide)), held)
    val heldTitles = Offset(lerp(places.titles.left, if (places.rtl) width - inset - places.titles.width * titleScale else inset, held),
        lerp(places.titles.top, titleTop, held))
    val shown = lerp(1f, titleScale, held)

    val w = lerp(places.root.width, width, held)
    // Ahead of what it holds, but never past it.
    val h = maxOf(lerp(places.root.height, height, (held * HELD_HEIGHT_LEAD).coerceAtMost(1f)),
        heldTitles.y + places.titles.height * shown + below)
    val x = places.root.width / 2f + side * 18f * dp * held
    val y = places.root.height / 2f + (24f * dp + drift.coerceIn(-160f * dp, 160f * dp) * 0.4f) * held
    val card = Rect(x - w / 2f, y - h / 2f, x + w / 2f, y + h / 2f)
    val panel = lerp(card, places.mini, closed)
    val cover = lerp(heldCover, places.miniCover.translate(-places.mini.topLeft), closed)
    val titles = Offset(heldTitles.x, lerp(heldTitles.y, cover.bottom, closed))

    // The screen's own corners stand in for the card's while it fills the screen.
    val corner = 36f * dp * (held * 12f).coerceAtMost(1f)
    val titleAlpha = (1f - closed * HELD_CLOSE_FADE).coerceIn(0f, 1f)
    return HeldPlayer(panel, lerp(corner, places.miniTop, closed), lerp(corner, places.miniBottom, closed),
        cover.translate(panel.topLeft), titles + panel.topLeft, shown, titleAlpha,
        left = lerp(0f, -20f * dp, held) * (1f - closed),
        scale = lerp(lerp(1f, HELD_CONTENT, held), places.mini.width / places.root.width, closed),
        controlsAlpha = (1f - held * HELD_CONTROLS_FADE).coerceIn(0f, 1f) * titleAlpha)
}

/** The mini player's own titles and buttons, once the card is close to its shape. */
internal fun heldFaceAlpha(closed: Float): Float = ((closed - 0.55f) / 0.35f).coerceIn(0f, 1f)

/** The sheet's position as the library behind it should see it: what is in hand hides less of it. */
internal fun libraryPosition(position: Float, held: Float): Float = 1f - (1f - HELD_REVEAL * held) * (1f - position)

/** Now Playing's [titles] while Back holds the player, over its panel as [MorphingCover] is. */
@Composable
internal fun MorphingTitles(morph: PlayerMorph, titles: @Composable () -> Unit) {
    val room = with(LocalDensity.current) { morph.titlesRoom.toDp() }
    Box(Modifier.fillMaxSize().clearAndSetSemantics {}.drawWithContent {
        val panel = morph.held()?.panel ?: return@drawWithContent
        clipRect(panel.left, panel.top, panel.right, panel.bottom) { this@drawWithContent.drawContent() }
    }, contentAlignment = AbsoluteAlignment.TopLeft) {
        Box(Modifier.widthIn(max = room).onSizeChanged { morph.titlesSize = it }.graphicsLayer {
            val held = morph.held()
            if (held == null) { alpha = 0f; return@graphicsLayer }
            transformOrigin = TransformOrigin(0f, 0f)
            translationX = held.titles.x
            translationY = held.titles.y
            scaleX = held.titleScale
            scaleY = held.titleScale
            alpha = held.titleAlpha
        }) { titles() }
    }
}
