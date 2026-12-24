package dev.avery.muon

import androidx.compose.animation.ContentTransform
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.animate
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** What a page's card shows. [corner] is its picture's, or null for a picture with a shape of its own. */
internal class FlightFace(val title: String, val style: TextStyle, val line: String, private val colors: ColorScheme, val corner: Dp?,
    val picture: @Composable (side: Dp, modifier: Modifier) -> Unit) {
    val ink get() = colors.onBackground

    /** The page's own ground, lifted off the one beneath as it is [held]: on a dark theme they are the same, and a shadow doesn't show. */
    fun ground(held: Float): Color = androidx.compose.ui.graphics.lerp(colors.background, colors.surfaceContainerHigh, (held * 2f).coerceIn(0f, 1f))
}

/** Where one page stands and what of it can fly. */
internal class FlightPage(val flight: PageFlight, val page: LibraryPage, val depth: Float) {
    class Spot(val corner: Dp) { var at: LayoutCoordinates? = null }

    private val spots = HashMap<String, Spot>()
    var body: LayoutCoordinates? = null
    var title: LayoutCoordinates? = null
    var face: FlightFace? = null

    fun spot(key: String): Spot? = spots[key]?.takeIf { it.at?.isAttached == true }

    fun picture(key: String, corner: Dp): Modifier {
        val spot = spots.getOrPut(key) { Spot(corner) }
        return Modifier.onPlaced { spot.at = it }.drawWithContent { if (!flight.carries(key)) drawContent() }
    }

    fun titleModifier(): Modifier = Modifier.onPlaced { title = it }.drawWithContent { if (!flight.leaves(page)) drawContent() }
}

internal val LocalFlightPage = compositionLocalOf<FlightPage?> { null }

@Composable
internal fun FlightFaceOf(face: FlightFace) {
    val page = LocalFlightPage.current ?: return
    SideEffect { page.face = face }
}

/** On a page's own title. */
@Composable
internal fun flightTitle(): Modifier {
    val page = LocalFlightPage.current
    return remember(page) { page?.titleModifier() ?: Modifier }
}

/** On what a tile says beside its picture: it comes in as the card lands there. [key] is the picture's. */
@Composable
internal fun flightWords(key: String): Modifier {
    val flight = LocalFlightPage.current?.flight?.takeIf { it.active } ?: return Modifier
    return Modifier.graphicsLayer { if (flight.carries(key)) alpha = 1f - flight.groundAlpha() }
}

private fun LibraryPage.pictureKey(): String? = when (this) {
    LibraryPage.Top -> null
    is LibraryPage.Album -> albumPictureKey(albumKey)
    is LibraryPage.Artist -> artistPictureKey(artistKey)
    is LibraryPage.Playlist -> playlistPictureKey(id)
}

/**
 * Back from a page to the tile it was opened from: held, the page shrinks to a card of its picture and title ([heldCard]), and let go,
 * the card lands as that tile. A page opened any other way has no tile to go to ([canFly]), and Back plays [BackPeek]'s step.
 */
@Stable
internal class PageFlight(private val scope: CoroutineScope) {
    // The page a tile opened this one from, and where its picture stood when the root was this size.
    private class Home(val from: String, val at: Rect, val corner: Dp, val size: IntSize)

    /** What every place here is measured in: the pages' own space, status bar included. */
    var root: LayoutCoordinates? = null
    private val pages = HashMap<String, FlightPage>()
    private val homes = HashMap<String, Home>()
    private var last: LibraryPage? = null

    var active by mutableStateOf(false)
        private set
    var face: FlightFace? by mutableStateOf(null)
        private set
    private var from: LibraryPage? = null
    private var to: LibraryPage? by mutableStateOf(null)
    /** A page keeps the depth it came in at, so each one Back uncovers goes below the last. */
    var underDepth = 0f
        private set
    private var held by mutableFloatStateOf(0f)
    private var closed by mutableFloatStateOf(0f)
    private var drift by mutableFloatStateOf(0f)
    private var side = 1
    private var letGo = false
    private var returning by mutableStateOf(false)
    private var motion: Job? = null
    private var laying: Job? = null
    var titlesSize by mutableStateOf(IntSize.Zero)
    var dp = 1f
    var rtl = false

    fun page(page: LibraryPage): FlightPage = pages.getOrPut(page.key) { FlightPage(this, page, if (active && isUnder(page)) underDepth else 0f) }

    fun forget(page: FlightPage) { pages.remove(page.page.key, page) }

    /** Call as the page on show changes and before anything moves, while the tile that opened it still stands. */
    fun went(page: LibraryPage) {
        val before = last
        last = page
        if (before == null || before == page || libraryMotion(before, page) != LibraryMotion.Forward) return
        val root = root?.takeIf { it.isAttached } ?: return
        val spot = page.pictureKey()?.let { pages[before.key]?.spot(it) }
        val at = spot?.at?.let { root.localBoundingBoxOf(it, clipBounds = false) }
        if (spot == null || at == null) homes.remove(page.key) else homes[page.key] = Home(before.key, at, spot.corner, root.size)
    }

    fun canFly(from: LibraryPage, to: LibraryPage): Boolean {
        val home = homes[from.key] ?: return false
        return home.from == to.key && home.size == root?.size && pages[from.key]?.face != null
    }

    fun start(from: LibraryPage, to: LibraryPage) {
        end()
        this.from = from
        this.to = to
        face = pages[from.key]?.face
        underDepth = (pages[from.key]?.depth ?: 0f) - 1f
        active = true
    }

    /**
     * Puts the page Back goes to beneath the one in hand. A swipe that comes while that one is still opening finds the page beneath
     * already faded out by it, and it would stay so: the opening is ended and that page dropped, for a fresh one to come in.
     */
    fun layBeneath(pageState: SeekableTransitionState<LibraryPage>) {
        val from = from ?: return
        val to = to ?: return
        laying = scope.launch {
            if (pageState.currentState != from || pages[to.key] != null) {
                pageState.snapTo(from)
                var frames = 0
                while (pages[to.key] != null && frames++ < LEAVING_FRAMES) withFrameNanos {}
            }
            pageState.seekTo(0f, to)
        }
    }

    fun hold(share: Float, side: Int, drift: Float) {
        motion?.cancel()
        returning = false
        held = share
        this.side = side
        this.drift = drift
    }

    fun commit() { letGo = true }

    /** The page beneath, once the one in hand has been let go of. */
    val landing: LibraryPage? get() = to.takeIf { active && letGo }

    fun landsOn(page: LibraryPage): Boolean = page == landing

    /** Returns whether it got there, rather than being ended by something else on the way. */
    suspend fun land(): Boolean = glide { animate(closed, 1f, animationSpec = SheetSpring) { value, _ -> closed = value } }

    suspend fun giveBack(): Boolean {
        returning = true
        return glide { animate(held, 0f, animationSpec = SheetSpring) { value, _ -> held = value } }
    }

    private suspend fun glide(move: suspend () -> Unit): Boolean {
        motion?.cancel()
        val job = scope.launch { move() }
        motion = job
        job.join()
        laying?.cancel()
        return active && !job.isCancelled
    }

    fun end() {
        motion?.cancel()
        motion = null
        laying?.cancel()
        laying = null
        active = false
        letGo = false
        returning = false
        from = null
        to = null
        face = null
        held = 0f
        closed = 0f
        drift = 0f
        titlesSize = IntSize.Zero
    }

    private fun places(): HoldPlaces? {
        val from = from ?: return null
        val root = root?.takeIf { it.isAttached } ?: return null
        val page = pages[from.key] ?: return null
        val body = page.body?.takeIf { it.isAttached } ?: return null
        val key = from.pictureKey() ?: return null
        val home = homes[from.key] ?: return null
        if (titlesSize == IntSize.Zero) return null
        val size = Size(root.size.width.toFloat(), root.size.height.toFloat())
        // The tile itself once it is there: the list may have changed since.
        val tile = to?.let { pages[it.key]?.spot(key)?.at }
        val at = tile?.let { root.localBoundingBoxOf(it, clipBounds = false) } ?: home.at
        fun seen(part: LayoutCoordinates?) = part?.takeIf { it.isAttached }?.let { body.localBoundingBoxOf(it, clipBounds = false) }?.takeIf { it.bottom > 0f }
        val cover = seen(page.spot(key)?.at)
        // Beside its picture, as it is sideways, a title would cross it on the way to standing below.
        val title = seen(page.title)?.takeIf { cover == null || it.top >= cover.bottom }
        return HoldPlaces(size, home = Rect(at.left, at.top, at.right, at.bottom + TILE_WORDS.value * dp), homeCover = at,
            cover = cover, titlesAt = title?.let { Offset(if (rtl) it.right - titlesSize.width else it.left, it.top) },
            titles = Size(titlesSize.width.toFloat(), titlesSize.height.toFloat()), homeTop = home.corner.value * dp, homeBottom = home.corner.value * dp,
            dp = dp, rtl = rtl, cardCover = minOf(size.width * 0.64f, size.height * 0.4f), cardTitles = 0.62f)
    }

    /** Null while no page is in hand. */
    fun card(): HeldCard? = if (!active) null else places()?.let { heldCard(it, held, closed, side, drift) }

    fun carries(key: String): Boolean = active && from?.pictureKey() == key && card() != null

    /** Whether the page's own title is the one in hand. */
    fun leaves(page: LibraryPage): Boolean = active && from?.key == page.key && places()?.titlesAt != null

    /** The card gives way to the tile it lands on. */
    fun groundAlpha(): Float = 1f - ((closed - CARD_FADES_AT) * 1.8f).coerceIn(0f, 1f)

    /** Gone by the time the card can be seen through, or it would show as a box inside it. */
    fun shadow(): Float = (1f - closed / CARD_FADES_AT).coerceAtLeast(0f)

    fun lineAlpha(): Float = ((held - 0.35f) * 2.5f).coerceIn(0f, 1f)

    /** The page beneath comes up a little as it is uncovered. */
    fun underScale(): Float = lerp(0.965f, 1f, maxOf(held * 0.6f, closed))

    fun corner(): Float {
        val home = from?.let { homes[it.key] }?.corner ?: return 0f
        return lerp((face?.corner ?: 0.dp).value, home.value, closed) * dp
    }

    /** The Library's front shows beneath, and stays there. */
    val uncoversTop: Boolean get() = active && !returning && to == LibraryPage.Top

    fun cardGround(): Color? = face?.ground(maxOf(held, closed))

    fun isUnder(page: LibraryPage): Boolean = to?.key == page.key
}

private val TILE_WORDS = 44.dp
// At most, for a page that has been let go of to be gone.
private const val LEAVING_FRAMES = 5
private const val CARD_FADES_AT = 0.35f
private val CARD_ELEVATION = 8.dp

/**
 * [PageFlight] moves both pages itself, the one it goes back to beneath. It never runs this past its start, but an exit that takes some
 * time is what keeps the leaving page composed until then.
 */
internal fun flightTransform(depth: Float): ContentTransform =
    ContentTransform(EnterTransition.None, fadeOut(), targetContentZIndex = depth, sizeTransform = null)

private val NoShape: Shape = RoundRectClip { RoundRect.Zero }

/** Around everything a page draws. */
internal fun Modifier.flightPage(flight: PageFlight, page: FlightPage): Modifier = when {
    !flight.active -> this
    flight.isUnder(page.page) -> graphicsLayer {
        scaleX = flight.underScale()
        scaleY = scaleX
    }
    else -> graphicsLayer {
        val card = flight.card() ?: return@graphicsLayer
        translationY = card.panel.top
        shape = RoundRectClip { card.outline() }
        clip = true
        shadowElevation = CARD_ELEVATION.toPx() * flight.shadow()
    }.drawBehind {
        // From the first frame, as most pages have no ground of their own to hide the one beneath.
        flight.cardGround()?.let { drawRect(it, alpha = flight.groundAlpha()) }
    }.graphicsLayer {
        val card = flight.card() ?: return@graphicsLayer
        transformOrigin = TransformOrigin(0f, 0f)
        translationX = card.panel.left + card.left
        scaleX = card.scale
        scaleY = card.scale
        alpha = card.controlsAlpha
        // Let go of and out of sight, it must not catch what is meant for the page beneath: a touch outside a layer's clip passes by.
        if (flight.landing != null && card.controlsAlpha <= 0f) {
            shape = NoShape
            clip = true
        }
    }
}.onPlaced { page.body = it }

/** The picture and the words in hand, over both pages. */
@Composable
internal fun FlyingCard(flight: PageFlight) {
    val face = flight.face ?: return
    val density = LocalDensity.current
    Box(Modifier.fillMaxSize().clearAndSetSemantics {}, contentAlignment = AbsoluteAlignment.TopLeft) {
        val side = 280.dp
        face.picture(side, Modifier.size(side).graphicsLayer {
            val card = flight.card()
            if (card == null) { alpha = 0f; return@graphicsLayer }
            val scale = card.cover.width / side.toPx()
            transformOrigin = TransformOrigin(0f, 0f)
            translationX = card.cover.left
            translationY = card.cover.top
            scaleX = scale
            scaleY = card.cover.height / side.toPx()
            alpha = card.coverAlpha
            if (face.corner != null) {
                shape = RoundedCornerShape(flight.corner() / scale.coerceAtLeast(0.01f))
                clip = true
            }
        })
        Box(Modifier.fillMaxSize().drawWithContent {
            val panel = flight.card()?.panel ?: return@drawWithContent
            clipRect(panel.left, panel.top, panel.right, panel.bottom) { this@drawWithContent.drawContent() }
        }, contentAlignment = AbsoluteAlignment.TopLeft) {
            val room = with(density) { (flight.root?.size?.width ?: 0).toDp() } - 40.dp
            Column(Modifier.widthIn(max = room.coerceAtLeast(0.dp)).onSizeChanged { flight.titlesSize = it }.graphicsLayer {
                val card = flight.card()
                if (card == null) { alpha = 0f; return@graphicsLayer }
                transformOrigin = TransformOrigin(0f, 0f)
                translationX = card.titles.x
                translationY = card.titles.y
                scaleX = card.titleScale
                scaleY = card.titleScale
                alpha = card.titleAlpha
            }) {
                Text(face.title, style = face.style, fontWeight = FontWeight.Bold, color = face.ink, maxLines = 3, overflow = TextOverflow.Ellipsis)
                Text(face.line, style = MaterialTheme.typography.titleLarge, color = face.ink.copy(alpha = 0.78f), maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.graphicsLayer { alpha = flight.lineAlpha() })
            }
        }
    }
}
