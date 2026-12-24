package dev.avery.muon

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.IconToggleButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.delay

/** What Now Playing's menu offers for the song that plays. */
internal class PlayerMenu(val track: TauonTrack, val endpoint: ServerEndpoint?, val album: LibraryAlbum?, val artists: List<LibraryArtist>,
    val canSave: Boolean, val queue: (next: Boolean) -> Unit, val save: () -> Unit,
    val goToAlbum: (LibraryAlbum) -> Unit, val goToArtist: (LibraryArtist) -> Unit)

// The cover's share of its size once it has stepped aside, which leaves three rows' room under it.
private const val ASIDE_COVER = 0.386f
private val ASIDE_GAP = 10.dp

/** Smaller than this the menu's rows would not fit beside and under the cover, and it opens as a sheet. */
internal fun asideFits(side: Float, fontScale: Float): Boolean = side >= 320f && fontScale <= 1.3f

private val AsideMotion = spring<Float>(dampingRatio = 0.68f, stiffness = 260f)

/** Its dots turn on their side while the menu is [open]. */
@Composable
internal fun PlayerMenuButton(open: Boolean, toggle: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val turn by animateFloatAsState(if (open) 90f else 0f, AsideMotion, label = "menu dots")
    IconToggleButton(checked = open, onCheckedChange = { toggle() },
        colors = IconButtonDefaults.iconToggleButtonColors(checkedContainerColor = colors.primary, checkedContentColor = colors.onPrimary),
        modifier = Modifier.semantics { contentDescription = "More options for this song" }) {
        MuonIcon("more", Modifier.size(20.dp).graphicsLayer { rotationZ = turn })
    }
}

/**
 * The [cover], which steps into its corner while the menu is [open] and leaves its place to [menu]'s rows. The cover is
 * scaled, never laid out again, and what it does by itself, such as swiping, goes on.
 */
@Composable
internal fun CoverAside(menu: PlayerMenu?, open: Boolean, close: () -> Unit, modifier: Modifier,
    morph: PlayerMorph? = null, cover: @Composable () -> Unit) {
    val aside = remember { Animatable(if (open) 1f else 0f) }
    LaunchedEffect(open) { aside.animateTo(if (open) 1f else 0f, AsideMotion) }
    DisposableEffect(morph, aside) {
        val reader = { aside.value }
        if (morph != null) morph.coverAside = reader
        onDispose { if (morph?.coverAside === reader) morph.coverAside = null }
    }
    BackHandler(open, close)
    val away = LocalLayoutDirection.current == LayoutDirection.Rtl
    BoxWithConstraints(modifier) {
        val side = maxWidth
        val small = side * ASIDE_COVER
        // Until the cover is back, as the rows slip away behind it.
        val shown by remember { derivedStateOf { aside.value > 0.02f } }
        if (menu != null && (open || shown)) {
            val places = listOfNotNull(menu.album?.let { AsidePlace.Album(it) }) + menu.artists.map { AsidePlace.Artist(it) }
            Column(Modifier.align(Alignment.TopEnd).leaving(!open).padding(start = small + ASIDE_GAP).height(small).fillMaxWidth()
                .clip(RoundedCornerShape(GROUP_END)).verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(GROUP_GAP)) {
                // Two fill the cover's height. With more they scroll, and the third shows enough to tell.
                val height = if (places.size > 2) small / 2.4f else (small - GROUP_GAP) / 2
                places.forEachIndexed { i, place ->
                    Box(comingIn(open, i + 1, fromSide = true)) { PlaceTile(place, menu, height, groupPlace(i, places.size), close) }
                }
            }
            val actions = listOfNotNull(
                MenuAction("play-next", "Play again next") { menu.queue(true) },
                MenuAction("add-queue", "Add to queue") { menu.queue(false) },
                if (menu.canSave) MenuAction("download", "Save a copy", formatBytes(downloadEstimate(listOf(menu.track))), run = menu.save) else null)
            // Three rows fill what is left under the cover.
            val row = (maxHeight - small - ASIDE_GAP - GROUP_GAP * 2) / 3
            Column(Modifier.align(Alignment.TopCenter).leaving(!open).padding(top = small + ASIDE_GAP)) {
                actions.forEachIndexed { i, action ->
                    Box(comingIn(open, i + 3, fromSide = false)) {
                        MenuTile(action.label, action.detail, groupPlace(i, actions.size), modifier = Modifier.heightIn(min = row),
                            onClick = { close(); action.run() }) { MenuIcon(action.icon) }
                    }
                }
            }
        }
        Box(Modifier.fillMaxSize().graphicsLayer {
            val at = aside.value
            if (at == 0f) return@graphicsLayer
            transformOrigin = TransformOrigin(if (away) 1f else 0f, 0f)
            scaleX = lerp(1f, ASIDE_COVER, at)
            scaleY = scaleX
            // Undoes the scale, so the small cover is as round as the tiles beside it.
            shape = RoundedCornerShape((GROUP_END / scaleX) * at.coerceIn(0f, 1f))
            clip = true
        }) { cover() }
    }
}

private sealed interface AsidePlace {
    class Album(val album: LibraryAlbum) : AsidePlace
    class Artist(val artist: LibraryArtist) : AsidePlace
}

@Composable
private fun tileColor() = MaterialTheme.colorScheme.run { if (isDark()) surfaceContainerHigh else surfaceContainerLow }

// Each comes in a little after the one before it, and all leave at once.
@Composable
private fun comingIn(open: Boolean, turn: Int, fromSide: Boolean): Modifier {
    val way = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    val shown = remember { Animatable(0f) }
    LaunchedEffect(open) {
        if (open) delay(turn * 50L)
        shown.animateTo(if (open) 1f else 0f, if (open) AsideMotion else motionMedium())
    }
    return Modifier.graphicsLayer {
        val left = 1f - shown.value
        alpha = (shown.value * 1.6f).coerceIn(0f, 1f)
        if (fromSide) translationX = -70.dp.toPx() * left * way else translationY = -60.dp.toPx() * left
        scaleX = 1f - (if (fromSide) 0.2f else 0.1f) * left
        scaleY = scaleX
    }
}

@Composable
private fun PlaceTile(place: AsidePlace, menu: PlayerMenu, height: Dp, at: GroupPlace, close: () -> Unit) {
    val name = when (place) { is AsidePlace.Album -> albumLabel(place.album.title); is AsidePlace.Artist -> artistLabel(place.artist.name) }
    val kind = when {
        place is AsidePlace.Artist -> "Artist"
        AlbumKind.Singles.lists((place as AsidePlace.Album).album.tracks.size) -> "Single"
        else -> "Album"
    }
    val shape = groupShape(at, false)
    Box(springyClick(if (place is AsidePlace.Artist) "Go to artist" else "Go to album", shape) {
        close()
        when (place) { is AsidePlace.Album -> menu.goToAlbum(place.album); is AsidePlace.Artist -> menu.goToArtist(place.artist) }
    }.fillMaxWidth().background(tileColor())) {
        Row(Modifier.height(height).padding(horizontal = 11.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            when (place) {
                is AsidePlace.Album -> Artwork(albumArt(menu.endpoint, place.album), Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)),
                    coverSeed(place.album.title, place.album.artist))
                is AsidePlace.Artist -> ArtistAvatar(place.artist, 44.dp, menu.endpoint, shape = artistShape(place.artist.key))
            }
            Column {
                Text(kind, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                Text(name, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
