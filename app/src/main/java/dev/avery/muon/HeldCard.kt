package dev.avery.muon

import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.util.lerp

private const val HELD_CONTENT = 0.8f
private const val HELD_CONTROLS_FADE = 2.4f
private const val HELD_CLOSE_FADE = 2.6f
private const val HELD_HEIGHT_LEAD = 1.3f
private const val HELD_TITLES_BACK = 0.5f

/**
 * What a screen carries along while Back holds it, and the place it goes home to, in pixels of [root]. [cover] and [titlesAt] are null
 * while scrolled out of sight. [titles] is no wider than its text.
 */
internal class HoldPlaces(val root: Size, val home: Rect, val homeCover: Rect, val cover: Rect?, val titlesAt: Offset?, val titles: Size,
    /** [home]'s corners, at its top and its bottom. */
    val homeTop: Float, val homeBottom: Float, val dp: Float, val rtl: Boolean = false,
    /** The cover's side on the card, and the most its titles keep of their size there. */
    val cardCover: Float, val cardTitles: Float)

/** [cover] and [titles] are in pixels of the root, like [panel]. [left] is where the screen's own contents start inside [panel]. */
internal class HeldCard(val panel: Rect, val topCorner: Float, val bottomCorner: Float, val cover: Rect, val coverAlpha: Float,
    val titles: Offset, val titleScale: Float, val titleAlpha: Float, val left: Float, val scale: Float, val controlsAlpha: Float) {
    fun outline() = RoundRect(panel.left, 0f, panel.right, panel.height, CornerRadius(topCorner), CornerRadius(topCorner),
        CornerRadius(bottomCorner), CornerRadius(bottomCorner))
}

/**
 * A screen in hand during Back: [held] of the way from filling the root to a card of its cover and titles, and [closed] of the way from
 * there to its home. It leans to the [side] the finger came from (1 from the left) and follows it up and down by some of [drift].
 */
internal fun heldCard(places: HoldPlaces, held: Float, closed: Float, side: Int, drift: Float): HeldCard {
    val dp = places.dp
    val room = 12f * dp
    val width = places.cardCover + 2 * room
    val inset = 18f * dp
    val titleScale = minOf(places.cardTitles, (width - 2 * inset) / places.titles.width.coerceAtLeast(1f))
    val titleTop = room + places.cardCover + 11f * dp
    val below = 16f * dp
    val height = titleTop + places.titles.height * titleScale + below

    // Inside the panel, so what it holds moves with it. What was out of sight comes in on the card.
    val coverSpot = Rect(Offset(room, room), Size(places.cardCover, places.cardCover))
    val titleSpot = Offset(if (places.rtl) width - inset - places.titles.width * titleScale else inset, titleTop)
    val heldCover = lerp(places.cover ?: coverSpot, coverSpot, held)
    // Titles that start beside the cover would cross it on their way under it: they go with the controls and come back in their spot.
    val beside = places.cover != null && places.titlesAt != null && places.titlesAt.y < places.cover.bottom &&
        if (places.rtl) places.titlesAt.x + places.titles.width <= places.cover.left else places.titlesAt.x >= places.cover.right
    val away = beside && held < HELD_TITLES_BACK
    val arriving = ((held - 0.15f) * 3f).coerceIn(0f, 1f)
    val controlsShown = (1f - held * HELD_CONTROLS_FADE).coerceIn(0f, 1f)

    val w = lerp(places.root.width, width, held)
    val under = heldCover.bottom + 11f * dp
    val titlesLow = if (beside) lerp(heldCover.bottom, under + places.titles.height * titleScale, (held / 0.6f).coerceAtMost(1f))
        else lerp(places.titlesAt ?: titleSpot, titleSpot, held).y + places.titles.height * if (places.titlesAt == null) titleScale else lerp(1f, titleScale, held)
    // Ahead of what it holds, but never past it.
    val h = maxOf(lerp(places.root.height, height, (held * HELD_HEIGHT_LEAD).coerceAtMost(1f)), titlesLow + below)
    val x = places.root.width / 2f + side * 18f * dp * held
    // A phone held sideways leaves little height to follow the finger in.
    val free = ((places.root.height - h) / 2f - 8f * dp * held).coerceAtLeast(0f)
    val y = places.root.height / 2f + ((24f * dp + drift.coerceIn(-160f * dp, 160f * dp) * 0.4f) * held).coerceIn(-free, free)
    val card = Rect(x - w / 2f, y - h / 2f, x + w / 2f, y + h / 2f)
    val panel = lerp(card, places.home, closed)
    val cover = lerp(heldCover, places.homeCover.translate(-places.home.topLeft), closed)

    // Where the screen's own contents start inside the panel, and their size. Never shorter or narrower than the panel, or the backdrop ends inside it.
    val left = lerp(0f, -20f * dp, held) * (1f - closed)
    val scale = lerp(maxOf(lerp(1f, HELD_CONTENT, held), h / places.root.height),
        maxOf(places.home.width / places.root.width, places.home.height / places.root.height), closed)
    val start = places.titlesAt ?: titleSpot
    val titles = when {
        away -> Offset(start.x * scale + left, start.y * scale)
        beside -> Offset(titleSpot.x, lerp(under, cover.bottom, closed))
        else -> lerp(start, titleSpot, held).let { Offset(it.x, lerp(it.y, cover.bottom, closed)) }
    }
    val shown = if (away) scale else if (beside || places.titlesAt == null) titleScale else lerp(1f, titleScale, held)
    val titlesAlpha = if (away) controlsShown else if (beside) ((held - HELD_TITLES_BACK) * 4f).coerceAtMost(1f) else if (places.titlesAt == null) arriving else 1f

    // The screen's own corners stand in for the card's while it fills the screen.
    val corner = 36f * dp * (held * 12f).coerceAtMost(1f)
    val leaving = (1f - closed * HELD_CLOSE_FADE).coerceIn(0f, 1f)
    return HeldCard(panel, lerp(corner, places.homeTop, closed), lerp(corner, places.homeBottom, closed),
        cover.translate(panel.topLeft), if (places.cover == null) maxOf(arriving, closed) else 1f,
        titles + panel.topLeft, shown, leaving * titlesAlpha, left, scale, controlsAlpha = controlsShown * leaving)
}
