package dev.avery.muon

import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import kotlin.math.ceil

/**
 * The Canary experiment's frosted glass: the mini player and the navigation bar show the tab under
 * them, blurred, through their own colours at [GLASS_TINT], as Android 17's shade and bars do. The tab
 * content records itself into a layer ([frostSource]); each bar draws that layer behind itself, moved
 * to where the bar sits over it and blurred ([frostedBehind]). Both are RenderNodes, so scrolling the
 * list re-records the content and the bars show it without being recorded again.
 */
@Stable
internal class Frost(val content: GraphicsLayer, val bars: FrostSpot, val tabs: FrostSpot, val panel: FrostSpot) {
    /** Where the content is, so a bar can find its own place over it. Read in the draw phase only. */
    var source: LayoutCoordinates? = null
}

/**
 * One surface the glass is drawn behind: the edge-to-edge bars, the floating tabs (the floating mini
 * player uses [Frost.bars]), or the player's panel while it grows ([frostedPanel]). Each has its own
 * layer: one layer recorded twice in a frame would show the second recording in both places.
 */
@Stable
internal class FrostSpot(val layer: GraphicsLayer) {
    /** Kept here rather than in the modifier, which a recomposition replaces. */
    var at: LayoutCoordinates? = null
}

@Composable
internal fun rememberFrost(): Frost {
    val content = rememberGraphicsLayer()
    val bars = rememberGraphicsLayer()
    val tabs = rememberGraphicsLayer()
    val panel = rememberGraphicsLayer()
    return remember(content, bars, tabs, panel) { Frost(content, FrostSpot(bars), FrostSpot(tabs), FrostSpot(panel)) }
}

/**
 * Whether the content runs on under the bars, for an [effectiveBarSurface]. Sideways, the tabs are a
 * rail and the player a side panel, so there is nothing for content to scroll under.
 */
internal fun barsSeeThrough(surface: BarSurface, sideways: Boolean): Boolean = surface != BarSurface.Solid && !sideways

internal fun frostedGlassOn(surface: BarSurface, sideways: Boolean): Boolean = surface == BarSurface.Frosted && !sideways

/** How much of the bars' own colour lies over the content when they are see-through. */
internal fun barTint(surface: BarSurface): Float = when (surface) {
    BarSurface.Frosted -> GLASS_TINT
    BarSurface.Tinted -> TINTED_TINT
    BarSurface.Solid -> 1f
}

/** How much of the bars' own colour lies over the blur: enough to read them, not so much it looks solid. */
internal const val GLASS_TINT = 0.65f

/** Over sharp, unblurred rows the bars need more of their colour to stay readable (the Gen 4 mockup's 85%). */
internal const val TINTED_TINT = 0.85f

/** How strongly the content blurs under the bars. */
internal val GLASS_BLUR: Dp = 32.dp

/**
 * The room at the bottom a scrolling list leaves for the bars when they are see-through, so its last
 * row can scroll clear of them; zero with solid bars, whose space the scaffold already keeps free.
 */
internal val LocalUnderBars = compositionLocalOf { 0.dp }

/** The [effectiveBarSurface] in force, for surfaces drawn deep inside a page, such as [PageToolbar]. */
internal val LocalBarSurface = compositionLocalOf { BarSurface.Solid }

/** Records everything this content draws, for the bars to show; the content is drawn as before. */
internal fun Modifier.frostSource(frost: Frost?): Modifier = if (frost == null) this else this
    .onGloballyPositioned { frost.source = it }
    .drawWithContent {
        frost.content.record { this@drawWithContent.drawContent() }
        drawLayer(frost.content)
    }

/**
 * Draws the recorded content behind this bar, where the bar sits over it, blurred by [radius], on the
 * page's [backdrop]. The recording holds only what the content draws, not the page colour under it, so
 * without the backdrop the blurred copy is transparent between rows and the sharp list beneath shows
 * straight through the bar (seen on the Pixel with Canary .327). Nothing is drawn until both have been
 * placed, so a first frame is simply the bar's own colour.
 */
internal fun Modifier.frostedBehind(frost: Frost?, spot: FrostSpot?, backdrop: Color, radius: Dp = GLASS_BLUR): Modifier {
    if (frost == null || spot == null) return this
    return this.onGloballyPositioned { spot.at = it }.drawBehind { drawFrosted(frost, spot, backdrop, radius) }
}

/**
 * The same glass behind the player's panel while it grows out of the mini player ([growing]), so a
 * drag keeps the mini player's blur rather than swapping it for a solid colour in one frame (the
 * user's recording on the Pixel, Canary .344). The panel's own colour starts as the mini player's
 * translucent tint and thickens to Now Playing's as it grows, covering the blur gradually.
 */
internal fun Modifier.frostedPanel(frost: Frost?, backdrop: Color, growing: () -> Boolean): Modifier {
    if (frost == null) return this
    return this.onGloballyPositioned { frost.panel.at = it }.drawBehind {
        if (growing()) drawFrosted(frost, frost.panel, backdrop, GLASS_BLUR)
    }
}

/**
 * Draws the recorded content into [spot]'s layer, moved to where the spot sits over it and blurred
 * by [radius], on the page's [backdrop], then draws that layer here. Nothing is drawn until both have
 * been placed, so a first frame is simply the caller's own colour.
 */
private fun DrawScope.drawFrosted(frost: Frost, spot: FrostSpot, backdrop: Color, radius: Dp) {
    val source = frost.source ?: return
    val here = spot.at
    val layer = spot.layer
    if (here == null || !source.isAttached || !here.isAttached) return
    val at = source.localPositionOf(here, Offset.Zero)
    val px = radius.toPx()
    val reads = frostReads(at, size, source.size, FROST_REACH * px)
    layer.renderEffect = BlurEffect(px, px, TileMode.Clamp)
    // A blurred layer's output spreads past its bounds unless clipped: on the Pixel (.327, .328) it
    // reached about 110 px above the mini player and ended in a hard edge across the list.
    layer.clip = true
    layer.record(IntSize(ceil(reads.width).toInt(), ceil(reads.height).toInt())) {
        drawRect(backdrop)
        translate(-at.x - reads.left, -at.y - reads.top) { drawLayer(frost.content) }
    }
    clipRect { translate(reads.left, reads.top) { drawLayer(layer) } }
}

/** How far past a surface its blur reads, in blur radii: Android's blur kernel reaches about 1.7. */
internal const val FROST_REACH = 2f

/**
 * The part of the page a surface of [size] at [at] blurs, in the surface's coordinates: [reach] past
 * each edge, stopping at the [page]'s edges. Blurring only the strip under the surface clamps its edge
 * rows, so each line of text crossing an edge flickers the whole edge (#825).
 */
internal fun frostReads(at: Offset, size: Size, page: IntSize, reach: Float): Rect = Rect(
    left = 0f - reach.coerceAtMost(at.x).coerceAtLeast(0f),
    top = 0f - reach.coerceAtMost(at.y).coerceAtLeast(0f),
    right = size.width + reach.coerceAtMost(page.width - at.x - size.width).coerceAtLeast(0f),
    bottom = size.height + reach.coerceAtMost(page.height - at.y - size.height).coerceAtLeast(0f),
)

internal val NAV_BAR_TOP_ROOM: Dp = 6.dp
