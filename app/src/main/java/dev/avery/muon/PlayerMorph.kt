package dev.avery.muon

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.geometry.toRect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp

internal val MINI_PLAYER_CORNER: Dp = 16.dp
internal val MINI_COVER_CORNER: Dp = 10.dp
internal val SIDE_PANEL_CORNER: Dp = 28.dp
internal val NOW_PLAYING_COVER_CORNER: Dp = 24.dp

/** Like the others here, a fraction of the way open. */
private const val MORPH_COLOR_SPAN = 0.35f
private const val MORPH_SOLID_SPAN = 0.05f
private const val MORPH_FACE_FADE = 0.25f
private const val MORPH_CONTENT_FROM = 0.2f
private const val MORPH_CONTENT_SPAN = 0.5f

/** Eased at both ends, so neither end jumps. */
internal fun morphColorProgress(open: Float): Float {
    val x = (open / MORPH_COLOR_SPAN).coerceIn(0f, 1f)
    return x * x * (3f - 2f * x)
}

/** Glass that shows the page sharp behind it, not blurred, is solid before the panel has left the bar it grew from. */
internal fun morphSolidAlpha(tint: Float, open: Float): Float = lerp(tint, 1f, (open / MORPH_SOLID_SPAN).coerceIn(0f, 1f))

internal fun morphFaceAlpha(open: Float): Float = (1f - open / MORPH_FACE_FADE).coerceIn(0f, 1f)

/**
 * Eased out, so the cover reaches its place in Now Playing ahead of the content around it rather than
 * trailing low over the title while the player grows.
 */
internal fun morphFlight(open: Float): Float {
    val left = 1f - open.coerceIn(0f, 1f)
    return 1f - left * left
}

/**
 * [from] and [to] are measured from the panel's top [edge], so the cover rises with the panel. Measured
 * from the screen, Now Playing's place starts far below the little panel, so early in a drag the cover
 * would sink and be clipped by the panel's bottom.
 */
internal fun morphCoverRect(from: Rect, to: Rect, edge: Float, open: Float): Rect =
    lerp(from, to, morphFlight(open)).translate(0f, edge)

internal fun morphContentAlpha(open: Float): Float = ((open - MORPH_CONTENT_FROM) / MORPH_CONTENT_SPAN).coerceIn(0f, 1f)

/**
 * Leaves out the inset because [playerSheetEdgeDrop] adds it back, so a closed edge is drawn at [miniTop].
 * Null when the mini player is not below the inset, where the player cannot grow from it.
 */
internal fun morphTravel(miniTop: Float, topInset: Float): Float? = (miniTop - topInset).takeIf { it > 0f }

/**
 * Material's container transform between the mini player and Now Playing: the panel starts as the mini
 * player's own rectangle, colour and content (the real one steps aside meanwhile) and grows to the whole
 * screen. There is never a second panel fading in over the first.
 *
 * [PlayerSheet.position] drives everything, so opening, closing and both drags all morph, and is read
 * outside composition, so following a finger recomposes nothing. Sideways it grows out of the panel
 * beside the list instead, over which its edge moves.
 */
internal class PlayerMorph(private val sheet: PlayerSheet) {
    /** The app's root, which every position here is measured in. */
    var root: LayoutCoordinates? = null
    var mini: LayoutCoordinates? = null
    var miniCover: LayoutCoordinates? = null
    /** What a phone held sideways has instead of the mini player. */
    var panel: LayoutCoordinates? = null
    /** The same panel, moved as [panelInHand] moves it. */
    var panelFace: LayoutCoordinates? = null
    private var panelCover: LayoutCoordinates? = null
    /** The player's content, placed before the top inset it gives back. */
    var body: LayoutCoordinates? = null
    var cover: LayoutCoordinates? = null
    /** Now Playing's cover's size, in pixels. */
    var coverSize by mutableStateOf(IntSize.Zero)
    /** Must be the inset [Modifier.playerSheet] is given, or the cover and the panel part. */
    var topInset = 0f
    /** The mini player is a capsule inset from the sides (FloatingNav.kt), and the panel grows from that. */
    var floating by mutableStateOf(false)
    /** [BarLook.round] of that mini player. */
    var floatRound by mutableFloatStateOf(1f)
    /** Pixels in a dp. */
    var dp = 1f
    var rtl = false
    private var titles: LayoutCoordinates? = null
    /** The width Now Playing's titles have, in pixels, and the size their copy takes of it ([MorphingTitles]). */
    var titlesRoom by mutableIntStateOf(0)
        private set
    var titlesSize by mutableStateOf(IntSize.Zero)

    // Null unless everything Back carries is on screen, and somewhere to carry it to.
    private fun holdPlaces(): HoldPlaces? {
        if (titlesSize == IntSize.Zero) return null
        val root = root.live() ?: return null
        val side = side()
        val home = side ?: miniBox()?.takeIf { travel() != null } ?: return null
        val homeCover = if (side != null) panelCoverBox(side) else miniCover.live()?.let { root.localBoundingBoxOf(it, clipBounds = false) }
        val body = body.live() ?: return null
        val cover = cover.live() ?: return null
        val titles = body.localBoundingBoxOf(titles.live() ?: return null, clipBounds = false)
        val width = titlesSize.width.toFloat()
        val left = if (rtl) titles.right - width else titles.left
        val big = body.localBoundingBoxOf(cover, clipBounds = false)
        val round = barRadius(home.height, floatRound, LEAST_BAR_CORNER.value * dp)
        return HoldPlaces(Size(root.size.width.toFloat(), root.size.height.toFloat()), home, homeCover ?: return null,
            big, Offset(left, titles.top), Size(width, titlesSize.height.toFloat()), cardCover = big.width * HELD_COVER, cardTitles = HELD_TITLES,
            homeTop = if (side != null) SIDE_PANEL_CORNER.value * dp else if (floating) round else MINI_PLAYER_CORNER.value * dp,
            homeBottom = if (side != null) SIDE_PANEL_CORNER.value * dp else if (floating) round else 0f, dp = dp, rtl = rtl)
    }

    // Where the cover is once the panel is back in its place, [side].
    private fun panelCoverBox(side: Rect): Rect? {
        val face = panelFace.live() ?: return null
        return face.localBoundingBoxOf(panelCover.live() ?: return null, clipBounds = false).translate(side.topLeft)
    }

    /** The panel beside the list, which Back's card turns into: gone while the card is in hand, then drawn where the card is. */
    fun GraphicsLayerScope.panelInHand(moves: Boolean = true) {
        val held = held() ?: return
        // Ahead of the card's ground going, or the list shows through both.
        alpha = (heldFaceAlpha(sheet.position.value) * 4f).coerceAtMost(1f)
        val home = side()?.takeIf { moves } ?: return
        translationX = held.panel.left - home.left
        translationY = held.panel.top - home.top
    }

    /** How much of the card's own ground still covers [panelInHand]. */
    fun cardGround(): Float? = held()?.let { 1f - heldFaceAlpha(sheet.position.value) }

    fun canHold(): Boolean = sheet.position.value == 0f && holdPlaces() != null

    /** Null unless Back has the player in hand, or let go of it and it is still on its way. */
    fun held(): HeldCard? {
        val held = sheet.held.value
        if (held <= 0f) return null
        return holdPlaces()?.let { heldCard(it, held, sheet.position.value, sheet.heldSide, sheet.heldDrift) }
    }

    /** For what fills the panel: it shrinks along with it. */
    fun GraphicsLayerScope.shrinkHeld() {
        val held = held() ?: return
        transformOrigin = TransformOrigin(0f, 0f)
        translationX = held.panel.left + held.left
        scaleX = held.scale
        scaleY = held.scale
    }

    /** From where the mini player is to where the panel is, sideways. */
    fun faceShift(): Float = held()?.let { it.panel.left - (miniBox()?.left ?: 0f) } ?: 0f

    fun titlesModifier(): Modifier = Modifier.onGloballyPositioned { titles = it; titlesRoom = it.size.width }
        .graphicsLayer { alpha = if (held() != null) 0f else 1f }

    private fun LayoutCoordinates?.live(): LayoutCoordinates? = this?.takeIf { it.isAttached }

    /** Null if the player rises from below. */
    fun travel(): Float? {
        val root = root.live() ?: return null
        val mini = mini.live() ?: return null
        return morphTravel(root.localPositionOf(mini, Offset.Zero).y, topInset)
    }

    /** The panel in the app's root; null upright. */
    fun side(): Rect? {
        val root = root.live() ?: return null
        return root.localBoundingBoxOf(panel.live() ?: return null, clipBounds = false)
    }

    /** How far the player's edge moves from the panel's to the screen's. */
    fun sideTravel(): Float? = side()?.let { if (rtl) (root?.size?.width ?: 0) - it.right else it.left }?.takeIf { it > 0f }

    /** What still shows of the panel under the player that grows out of it. */
    fun panelLeft(): Float = if (side() == null) 0f else growth()?.let(::morphFaceAlpha) ?: 0f

    fun panelCoverModifier(): Modifier = Modifier.onGloballyPositioned { panelCover = it }
        .graphicsLayer { alpha = if (frame() != null) 0f else 1f }

    /** In the app's root; null before the mini player is placed. */
    fun miniBox(): Rect? {
        val root = root.live() ?: return null
        val mini = mini.live() ?: return null
        return root.localBoundingBoxOf(mini, clipBounds = false)
    }

    /** In the app's root; null if the player rises from below. */
    fun bottom(open: Float): Float? {
        if (travel() == null) return null
        val root = root.live() ?: return null
        val mini = mini.live() ?: return null
        return lerp(root.localBoundingBoxOf(mini, clipBounds = false).bottom, root.size.height.toFloat(), open)
    }

    private fun grows(): Boolean = travel() != null || side() != null

    /** How far open the player is, or null if it is fully open or rises from below. */
    private fun growth(): Float? {
        val position = sheet.position.value
        if (position <= 0f || !grows()) return null
        return 1f - position
    }

    /** Only once the panel has been laid out, so there is never a frame with neither it nor the mini player. */
    fun covering(): Boolean = sheet.position.value < 1f && travel() != null && body.live() != null

    /** [blurred] is whether the page behind the panel is ([frostedPanel]). */
    fun panelColor(from: Color, to: Color, blurred: Boolean): Color {
        val open = growth() ?: return to
        val start = if (blurred) from else from.copy(alpha = morphSolidAlpha(from.alpha, open))
        return androidx.compose.ui.graphics.lerp(start, to, morphColorProgress(open))
    }

    fun growing(): Boolean = growth() != null && side() == null

    fun faceAlpha(): Float = if (side() != null) 0f else if (sheet.held.value > 0f) heldFaceAlpha(sheet.position.value) else growth()?.let(::morphFaceAlpha) ?: 0f

    /** The blurred cover behind Now Playing arrives with Now Playing's colour. */
    fun backdropAlpha(): Float = growth()?.let(::morphColorProgress) ?: 1f

    /** In proportion to growth, so a drag that has barely begun, or has come back down, dims nothing. */
    fun scrimFactor(): Float {
        if (!grows()) return 1f
        return 1f - libraryPosition(sheet.position.value, sheet.held.value)
    }

    fun contentAlpha(): Float {
        held()?.let { return it.controlsAlpha }
        val position = sheet.position.value
        if (position <= 0f || !grows()) return 1f
        return morphContentAlpha(1f - position)
    }

    /**
     * Null whenever nothing is flying: the player is fully open or closed, it rises from below, or either
     * cover is not on screen to fly between.
     */
    fun frame(): MorphFrame? {
        val position = sheet.position.value
        if (position >= 1f) return null
        held()?.let { return MorphFrame(it.cover, 1f - position, it.panel.top, it.panel.bottom) }
        if (position <= 0f) return null
        val root = root.live() ?: return null
        if (side() != null) {
            val from = root.localBoundingBoxOf(panelCover.live() ?: return null, clipBounds = false)
            val to = (body.live() ?: return null).localBoundingBoxOf(cover.live() ?: return null, clipBounds = false)
            // In step with the edge, not ahead of it as upright: it would leave the player on the way.
            return MorphFrame(lerp(from, to, 1f - position), 1f - position, 0f, root.size.height.toFloat())
        }
        val travel = travel() ?: return null
        val mini = mini.live() ?: return null
        val miniCover = miniCover.live() ?: return null
        val body = body.live() ?: return null
        val cover = cover.live() ?: return null
        val open = 1f - position
        // Must match Modifier.playerSheet's own translation, so the cover lands where the panel is drawn.
        val edge = playerSheetEdgeDrop(position * travel, topInset)
        val miniBox = root.localBoundingBoxOf(mini, clipBounds = false)
        // Both covers from the panel's top edge, which starts at the mini player's top.
        val from = root.localBoundingBoxOf(miniCover, clipBounds = false).translate(0f, -miniBox.top)
        val to = body.localBoundingBoxOf(cover, clipBounds = false)
        val bottom = lerp(miniBox.bottom, root.size.height.toFloat(), open)
        return MorphFrame(morphCoverRect(from, to, 0f, open).translate(0f, edge), open, edge, bottom)
    }

    fun miniCoverModifier(): Modifier = Modifier.onGloballyPositioned { miniCover = it }
        .graphicsLayer { alpha = if (frame() != null) 0f else 1f }

    /** Now Playing's big and small cover in the player's own panel, in pixels; null until each has been placed. */
    var bigCover by mutableStateOf<Rect?>(null)
        private set
    var smallCover by mutableStateOf<Rect?>(null)
        private set
    private var big: LayoutCoordinates? = null
    private var small: LayoutCoordinates? = null

    fun placed(big: Boolean): Modifier = Modifier.onGloballyPositioned {
        if (big) this.big = it else small = it
        placeCovers()
    }

    /** Also once the panel itself is placed, which may come after its covers. */
    fun placeCovers() {
        val body = body.live() ?: return
        big.live()?.let { bigCover = body.localBoundingBoxOf(it, clipBounds = false) }
        small.live()?.let { smallCover = body.localBoundingBoxOf(it, clipBounds = false) }
    }

    fun coverModifier(): Modifier = Modifier.onGloballyPositioned { cover = it; coverSize = it.size }
        .graphicsLayer { alpha = if (frame() != null) 0f else 1f }
}

internal class MorphFrame(val cover: Rect, val open: Float, val top: Float, val bottom: Float)

/**
 * Drawn above the player, and clipped to its top and bottom. Laid out at Now Playing's cover size, so its
 * picture is the large one already in memory; its corners undo the layer's scale.
 */
@Composable
internal fun MorphingCover(morph: PlayerMorph, url: String?, seed: Int) {
    val laidOut = morph.coverSize
    if (url == null || laidOut.width <= 0 || laidOut.height <= 0) return
    val density = LocalDensity.current
    Box(Modifier.fillMaxSize().clearAndSetSemantics {}.drawWithContent {
        val frame = morph.frame() ?: return@drawWithContent
        clipRect(top = frame.top, bottom = frame.bottom) { this@drawWithContent.drawContent() }
    }) {
        Artwork(url, Modifier.size(with(density) { laidOut.width.toDp() }, with(density) { laidOut.height.toDp() })
            .graphicsLayer {
                val frame = morph.frame()
                if (frame == null) { alpha = 0f; return@graphicsLayer }
                val scale = frame.cover.width / laidOut.width
                transformOrigin = TransformOrigin(0f, 0f)
                translationX = frame.cover.left
                translationY = frame.cover.top
                scaleX = scale
                scaleY = frame.cover.height / laidOut.height
                val corner = lerp((if (morph.side() != null) NOW_PLAYING_COVER_CORNER else MINI_COVER_CORNER).toPx(), NOW_PLAYING_COVER_CORNER.toPx(), frame.open)
                shape = RoundedCornerShape(corner / scale.coerceAtLeast(0.01f))
                clip = true
            }, seed)
    }
}

/** The bottom is square, like the mini player's, which sits on the navigation bar. */
internal class TopRoundedClip(private val corner: Float, private val height: Float) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(topRoundedRect(size, corner, height))
}

internal class RoundRectClip(private val rect: (Size) -> RoundRect) : Shape {
    override fun createOutline(size: Size, layoutDirection: LayoutDirection, density: Density): Outline =
        Outline.Rounded(rect(size))
}

/**
 * [size] is the layer's and [box] the floating mini player's; [height] is the outline's. The top corners
 * start at [capsule], and are never more than the edge has [dropped], so they flatten as it reaches the top of the screen.
 */
internal fun capsuleGrowRect(size: Size, box: Rect, open: Float, height: Float, sheetCorner: Float, dropped: Float,
    capsule: Float = box.height / 2f): RoundRect {
    val bottom = height.coerceIn(0f, size.height)
    val top = CornerRadius(minOf(dropped, lerp(capsule, sheetCorner, open)).coerceIn(0f, bottom / 2f))
    val low = CornerRadius(lerp(capsule, 0f, open).coerceIn(0f, bottom / 2f))
    return RoundRect(lerp(box.left, 0f, open), 0f, lerp(box.right, size.width, open), bottom,
        topLeftCornerRadius = top, topRightCornerRadius = top, bottomRightCornerRadius = low, bottomLeftCornerRadius = low)
}

/** From the [panel] beside the list to the whole of [size]. */
internal fun sideGrowRect(size: Size, panel: Rect, open: Float, corner: Float): RoundRect {
    val at = lerp(panel, size.toRect(), open)
    return RoundRect(at, CornerRadius(lerp(corner, 0f, open)))
}

internal fun topRoundedRect(size: Size, corner: Float, height: Float): RoundRect {
    val bottom = height.coerceIn(0f, size.height)
    val radius = CornerRadius(corner.coerceIn(0f, bottom / 2f))
    return RoundRect(0f, 0f, size.width, bottom, topLeftCornerRadius = radius, topRightCornerRadius = radius)
}
