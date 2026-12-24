package dev.avery.muon

import android.graphics.Bitmap
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.roundToInt

/** An album's page in the Library. [album] is null while this library's albums are still being grouped: the page then waits with its [title]. */
@Composable
internal fun AlbumPage(album: LibraryAlbum?, title: String, endpoint: ServerEndpoint?, currentIndex: Int,
    playing: () -> Boolean, ready: Boolean, artists: List<LibraryArtist>, more: List<LibraryAlbum>, backLabel: String = "Back to albums", saveKey: String? = null,
    actions: (TauonTrack) -> Unit, back: () -> Unit, playAll: (shuffle: Boolean) -> Unit,
    openArtist: (LibraryArtist) -> Unit, openAlbum: (LibraryAlbum) -> Unit, play: (TauonTrack, Int) -> Unit) {
    val playable = album?.tracks?.any { it.playable } == true && ready
    AlbumFrame(album?.face(endpoint), title, album?.let { albumFacts(it.tracks) }.orEmpty(), playable, backLabel, back, playAll,
        credits = if (artists.isEmpty()) null else ({ ArtistChips(artists, endpoint, openArtist) }),
        buttons = { PlayAllButtons(playable, playAll, album?.tracks.orEmpty(), endpoint, it, saveKey) }) {
        if (album == null) {
            item(key = "waiting", contentType = "waiting") {
                Text("Loading album…", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
            }
            return@AlbumFrame
        }
        itemsIndexed(album.tracks, key = { i, t -> "${t.id}#$i" }, contentType = { _, _ -> "track" }) { i, track ->
            val current = i == currentIndex
            AlbumTrackRow(index = i, count = album.tracks.size, track = track, albumArtist = album.artist, current = current,
                playing = if (current) playing() else false, ready = ready, play = { play(track, i) }, actions = { actions(track) })
        }
        val artist = artists.firstOrNull()
        if (artist != null && more.isNotEmpty()) {
            item(key = "more-label", contentType = "label") { SectionHeading("More by ${artistLabel(artist.name)}") }
            item(key = "more", contentType = "albums") { AlbumRow(more, endpoint, open = openAlbum) }
        }
    }
}

@Composable
private fun ArtistChips(artists: List<LibraryArtist>, endpoint: ServerEndpoint?, open: (LibraryArtist) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val masks = rememberArtistMasks(32.dp)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        artists.forEach { artist ->
            val mask = masks.forArtist(artist.key)
            Row(springyClick("Go to artist", CircleShape) { open(artist) }.background(colors.secondaryContainer)
                .heightIn(min = 44.dp).padding(start = 6.dp, end = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                ArtistAvatar(artist, 32.dp, endpoint, shape = mask.shape, mask = mask)
                Text(artistLabel(artist.name), color = colors.onSecondaryContainer, style = MaterialTheme.typography.titleSmall,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 9.dp))
            }
        }
    }
}

private val COVER_CORNER = 38.dp
private val PAGE_TOP = 4.dp
private const val COVER_SHARE = 0.63f
private const val RINGS = 7

/**
 * An album's page around its [songs], in its cover's colors. A null [face] shows [title] alone. [facts] stand beside the cover, a line each,
 * and [credits] under the title, or else the album's artist in words. [buttons] is Play and Shuffle, given the padding of where they stand.
 */
@Composable
internal fun AlbumFrame(face: AlbumFace?, title: String, facts: List<String>, playable: Boolean, backLabel: String, back: () -> Unit,
    playAll: (shuffle: Boolean) -> Unit, credits: (@Composable () -> Unit)? = null, buttons: @Composable (PaddingValues) -> Unit,
    songs: LazyListScope.() -> Unit) = BoxWithConstraints(Modifier.fillMaxSize()) {
    val sideways = sidewaysLayout(maxWidth.value, maxHeight.value)
    val cover = if (sideways) (maxHeight * 0.42f).coerceIn(96.dp, 176.dp) else (maxWidth * COVER_SHARE).coerceAtMost(320.dp)
    // Between the tabs and the player a ground of its own would end in hard edges.
    CoverTheme(face?.cover, ground = MaterialTheme.colorScheme.background.takeIf { sideways }) {
        val colors = MaterialTheme.colorScheme
        val state = rememberLazyListState()
        val above = LocalAbovePage.current
        val name = albumLabel(face?.title ?: title)
        if (face != null) FlightFaceOf(FlightFace(name, MaterialTheme.typography.displayMedium, artistLabel(displayCredits(face.artist)),
            colors, COVER_CORNER) { _, modifier -> Artwork(face.cover, modifier, face.seed) })
        // Asked for inside the header, so a cover scrolled away has no flight.
        val picture: @Composable () -> Modifier = { face?.let { sharedPicture(albumPictureKey(it.key)) } ?: Modifier }
        val artist: @Composable () -> Unit = credits ?: {
            if (face != null) Text(artistLabel(displayCredits(face.artist)), style = MaterialTheme.typography.titleMedium, color = colors.onSurfaceVariant,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        val heading: @Composable (Modifier) -> Unit = { modifier ->
            Text(name, style = MaterialTheme.typography.displayMedium, fontWeight = FontWeight.Bold, maxLines = 3, overflow = TextOverflow.Ellipsis,
                modifier = modifier.then(flightTitle()).semantics { heading() })
        }
        // The page is cut off below the status bar, so its ground reaches up behind it.
        Box(Modifier.fillMaxSize().drawBehind {
            drawRect(colors.background, Offset(0f, -above.toPx()), Size(size.width, size.height + above.toPx()))
        }) {
            AlbumRings(state, cover, sideways)
            LazyColumn(Modifier.fillMaxSize().reachingUp(above), state = state, contentPadding = PaddingValues(top = above, bottom = 16.dp + LocalUnderBars.current)) {
                item(key = "header", contentType = "header") {
                    if (sideways) Row(Modifier.fillMaxWidth().padding(start = 72.dp, end = 20.dp, top = PAGE_TOP, bottom = 8.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Artwork(face?.cover, picture().size(cover).clip(RoundedCornerShape(28.dp)), face?.seed ?: 0)
                        Column(Modifier.weight(1f).padding(start = 20.dp)) {
                            Text(name, style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold, maxLines = 2,
                                overflow = TextOverflow.Ellipsis, modifier = flightTitle().semantics { heading() })
                            if (facts.isNotEmpty()) Text(facts.joinToString(", "), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
                            Box(Modifier.padding(top = 8.dp)) { artist() }
                            buttons(PaddingValues(top = 12.dp))
                        }
                    } else Column(Modifier.fillMaxWidth()) {
                        Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 16.dp, top = PAGE_TOP), verticalAlignment = Alignment.Bottom) {
                            Column(Modifier.weight(1f).padding(end = 12.dp, bottom = 18.dp)) {
                                facts.forEach { Text(it, style = MaterialTheme.typography.titleSmall, color = colors.onSurfaceVariant) }
                            }
                            Box(Modifier.graphicsLayer {
                                // Gives way a little as it scrolls off.
                                scaleX = 1f - 0.12f * pageScrolled(state, 260.dp.toPx())
                                scaleY = scaleX
                                transformOrigin = TransformOrigin(1f, 1f)
                            }) {
                                Artwork(face?.cover, picture().size(cover).shadow(12.dp, RoundedCornerShape(COVER_CORNER)), face?.seed ?: 0)
                            }
                        }
                        heading(Modifier.padding(start = 20.dp, end = 20.dp, top = 14.dp))
                        Box(Modifier.padding(start = 20.dp, end = 20.dp, top = 12.dp, bottom = 4.dp)) { artist() }
                    }
                }
                if (!sideways) item(key = "actions", contentType = "actions") { buttons(PAGE_ACTIONS_PADDING) }
                songs()
            }
            StatusBarGround()
            // As the name reaches the bar.
            PageBar(state, if (sideways) cover / 2 else cover - 42.dp, name, playable, backLabel, back, cover = {
                Artwork(face?.cover, Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)), face?.seed ?: 0)
            }) { playAll(false) }
        }
    }
}

// How far the page's first item has scrolled off, as a share of [over] pixels.
private fun pageScrolled(state: LazyListState, over: Float): Float =
    if (state.firstVisibleItemIndex > 0) 1f else (state.firstVisibleItemScrollOffset / over).coerceIn(0f, 1f)

private const val MAX_RINGS_MASK_HEIGHT = 4096

/** Pixels above the page's top edge and total mask height needed to hold all [RINGS] without clipping. */
internal fun albumRingsMaskBounds(abovePx: Float, middleY: Float, side: Float, strokePx: Float): Pair<Int, Int> {
    val topReach = ceil(abovePx.coerceAtLeast(0f)).toInt()
    val maxSpan = side * (1.28f + 0.27f * (RINGS - 1))
    // An odd-sided normalized polygon's centroid sits slightly off (0.5, 0.5), so rotation extends past 0.5 * span.
    val bottom = ceil(middleY + maxSpan * 0.53f + strokePx).toInt().coerceAtLeast(0)
    return topReach to (topReach + bottom).coerceIn(1, MAX_RINGS_MASK_HEIGHT)
}

private data class RingsMaskKey(val width: Int, val topReach: Int, val height: Int, val side: Float, val across: Float, val middleY: Float, val strokePx: Float)

// Stroked giant cookies fall back to CPU mask uploads whenever their matrix changes; baking all seven into
// one ALPHA_8 mask lets slides, scrolls and colour changes composite a single cached texture.
private object AlbumRingsCache {
    private var key: RingsMaskKey? = null
    private var bitmap: Bitmap? = null

    @Synchronized
    fun get(wanted: RingsMaskKey, path: android.graphics.Path): Bitmap {
        if (key == wanted) bitmap?.let { return it }
        val fresh = Bitmap.createBitmap(wanted.width, wanted.height, Bitmap.Config.ALPHA_8)
        val canvas = android.graphics.Canvas(fresh)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
        }
        for (n in 0 until RINGS) {
            val span = wanted.side * (1.28f + 0.27f * n)
            paint.strokeWidth = wanted.strokePx / span
            paint.color = android.graphics.Color.argb(((0.5f - 0.06f * n) * 255f).roundToInt(), 255, 255, 255)
            canvas.save()
            canvas.translate(wanted.across - span / 2f, wanted.middleY + wanted.topReach - span / 2f)
            canvas.rotate(10f * n, span / 2f, span / 2f)
            canvas.scale(span, span)
            canvas.drawPath(path, paint)
            canvas.restore()
        }
        key = wanted
        bitmap = fresh
        return fresh
    }
}

// Contour lines around the cover, as around the Library's shape.
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun AlbumRings(state: LazyListState, cover: Dp, sideways: Boolean) {
    val color = MaterialTheme.colorScheme.outline
    val above = LocalAbovePage.current
    val path = MaterialShapes.Cookie9Sided.toPath()
    val atEnd = (LocalLayoutDirection.current == LayoutDirection.Ltr) != sideways
    val drawPaint = remember { android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG) }
    Spacer(Modifier.fillMaxSize().drawWithCache {
        val width = ceil(size.width).toInt()
        val side = cover.toPx()
        val strokePx = 1.2.dp.toPx()
        val middleY = PAGE_TOP.toPx() + side / 2f
        val middleX = (if (sideways) 72.dp.toPx() else 16.dp.toPx()) + side / 2f
        val across = if (atEnd) size.width - middleX else middleX
        val (topReach, height) = albumRingsMaskBounds(above.toPx(), middleY, side, strokePx)
        val mask = if (width > 0 && side > 0f) {
            AlbumRingsCache.get(RingsMaskKey(width, topReach, height, side, across, middleY, strokePx), path.asAndroidPath())
        } else null
        onDrawBehind {
            if (mask == null || state.firstVisibleItemIndex > 0) return@onDrawBehind
            val up = state.firstVisibleItemScrollOffset.toFloat()
            if (up >= mask.height) return@onDrawBehind
            drawPaint.color = color.toArgb()
            drawIntoCanvas { it.nativeCanvas.drawBitmap(mask, 0f, -topReach - up, drawPaint) }
        }
    })
}

private val BAR_HEIGHT = 60.dp

/** Over a page's list. Back stays; the [cover], [name] and Play join it once the list's first item has scrolled [after]. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BoxScope.PageBar(state: LazyListState, after: Dp, name: String, playable: Boolean, backLabel: String, back: () -> Unit,
    cover: @Composable () -> Unit = {}, play: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val above = LocalAbovePage.current
    val past = with(LocalDensity.current) { after.roundToPx() }
    val gone by remember(state, past) { derivedStateOf { state.firstVisibleItemIndex > 0 || state.firstVisibleItemScrollOffset > past } }
    val shown by animateFloatAsState(if (gone) 1f else 0f, motionSpatialFull(), label = "page bar")
    Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(BAR_HEIGHT).drawBehind {
        drawRect(colors.background, Offset(0f, -above.toPx()), Size(size.width, size.height + above.toPx()), alpha = shown.coerceIn(0f, 1f))
    }) {
        if (shown > 0f) Row(Modifier.fillMaxSize().leaving(!gone).padding(start = 68.dp, end = 14.dp).graphicsLayer {
            alpha = shown.coerceIn(0f, 1f)
            translationY = 10.dp.toPx() * (1f - shown)
        }, verticalAlignment = Alignment.CenterVertically) {
            cover()
            Text(name, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp))
            FilledIconButton(onClick = play, enabled = playable, shape = MaterialShapes.Cookie9Sided.toShape(),
                modifier = Modifier.size(48.dp).semantics { contentDescription = "Play" }) { MuonIcon("play", Modifier.size(20.dp)) }
        }
        FilledTonalIconButton(onClick = back, modifier = Modifier.align(Alignment.CenterStart).padding(start = 10.dp).size(48.dp)
            .semantics { contentDescription = backLabel }) { MuonIcon("back") }
    }
}
