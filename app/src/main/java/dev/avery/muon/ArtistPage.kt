package dev.avery.muon

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.carousel.CarouselParallaxScrollEffectState
import androidx.compose.material3.carousel.carouselParallaxScrollEffect
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/**
 * [artist] is null while this library's artists are still being grouped, when the page waits with its
 * [name] and Back still works. [state] is the caller's, so the page keeps its place while one of its
 * albums is open.
 */
@Composable
internal fun ArtistPage(artist: LibraryArtist?, name: String, albums: List<LibraryAlbum>, endpoint: ServerEndpoint?,
    currentIndex: Int, playing: () -> Boolean, ready: Boolean, state: LazyListState, backLabel: String = "Back to artists",
    saveKey: String? = null, actions: (TauonTrack) -> Unit, back: () -> Unit,
    playAll: (shuffle: Boolean) -> Unit, openAlbum: (LibraryAlbum) -> Unit, play: (TauonTrack, Int) -> Unit) {
    val playable = artist?.tracks?.any { it.playable } == true && ready
    ArtistFrame(artist?.name ?: name, artist?.let { artistSummary(albums.size, it.tracks.size) }, playable, state, backLabel, back, playAll,
        picture = {
            ArtistAvatar(artist ?: LibraryArtist("", name, emptyList()), side = it, endpoint = endpoint,
                modifier = artist?.let { shown -> sharedPicture(artistPictureKey(shown.key)) } ?: Modifier)
        },
        buttons = { PlayAllButtons(playable, playAll, artist?.tracks.orEmpty(), endpoint, it, saveKey) }) {
        if (artist == null) {
            item(key = "waiting", contentType = "waiting") {
                Text("Loading artist…", color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(24.dp))
            }
            return@ArtistFrame
        }
        item(key = "download", contentType = "download") { DownloadAll(artist.tracks, endpoint) }
        if (albums.isNotEmpty()) {
            item(key = "albums-label", contentType = "label") { SectionHeading("Albums") }
            item(key = "albums", contentType = "albums") {
                AlbumRow(albums, endpoint, open = openAlbum)
            }
        }
        item(key = "songs-label", contentType = "label") { SectionHeading("Songs") }
        itemsIndexed(artist.tracks, key = { i, t -> "${t.id}#$i" }, contentType = { _, _ -> "track" }) { index, track ->
            // Every song here is theirs, so the line under it says only where it comes from; a guest
            // appearance still names the others credited.
            val credits = displayCredits(track.artist)
            val subtitle = remember(track, artist.name) {
                listOfNotNull(credits.takeIf { !it.equals(displayCredits(artist.name), ignoreCase = true) && it.isNotBlank() },
                    track.album.trim().ifBlank { null }).joinToString(" · ")
            }
            val current = index == currentIndex
            TrackRow(track, endpoint, current, if (current) playing() else false, ready,
                subtitle = if (track.playable) subtitle else trackSubtitle(track.artist, track.album, false),
                actions = { actions(track) }, place = groupPlace(index, artist.tracks.size)) { play(track, index) }
        }
    }
}

/** An artist's page around its [content]. A null [summary] is not yet known. [buttons] is as in [AlbumFrame]. */
@Composable
internal fun ArtistFrame(name: String, summary: String?, playable: Boolean, state: LazyListState, backLabel: String, back: () -> Unit,
    playAll: (shuffle: Boolean) -> Unit, picture: @Composable (side: Dp) -> Unit, buttons: @Composable (PaddingValues) -> Unit,
    content: LazyListScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Sideways, Play and Shuffle join the name's column, so the albums and songs start higher.
        val sideways = sidewaysLayout(maxWidth.value, maxHeight.value)
        LazyColumn(Modifier.fillMaxSize(), state = state,
            contentPadding = PaddingValues(bottom = 16.dp + LocalUnderBars.current + PAGE_TOOLBAR_ROOM)) {
            item(key = "back", contentType = "back") {
                IconButton(onClick = back, modifier = Modifier.padding(start = 8.dp)
                    .semantics { contentDescription = backLabel }) { MuonIcon("back") }
            }
            item(key = "header", contentType = "header") {
                Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    picture(96.dp)
                    Column(Modifier.weight(1f).padding(start = 16.dp)) {
                        Text(artistLabel(name), style = MaterialTheme.typography.headlineMedium,
                            fontWeight = FontWeight.Medium, maxLines = 3, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.semantics { heading() })
                        if (summary != null) Text(summary,
                            style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 4.dp))
                        if (sideways) buttons(PaddingValues(top = 12.dp))
                    }
                }
            }
            if (!sideways) item(key = "actions", contentType = "actions") { buttons(PAGE_ACTIONS_PADDING) }
            content()
        }
        PageToolbar(state, actionsIndex = pageActionsIndex(sideways), enabled = playable, backLabel = backLabel, back = back, playAll = playAll)
    }
}

@Composable
internal fun SectionHeading(text: String) {
    Text(text, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 8.dp).semantics { heading() })
}

/**
 * Only the covers move with the parallax: the titles under them stay put and readable. [subtitle]
 * replaces the song count under each title when given.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AlbumRow(albums: List<LibraryAlbum>, endpoint: ServerEndpoint?,
    subtitle: ((LibraryAlbum) -> String)? = null, open: (LibraryAlbum) -> Unit) {
    val state = rememberLazyListState()
    val parallax = remember(state) { CarouselParallaxScrollEffectState(state) }
    LazyRow(state = state, contentPadding = PaddingValues(horizontal = 12.dp)) {
        itemsIndexed(albums, key = { _, album -> album.key }, contentType = { _, _ -> "album" }) { index, album ->
            val cover = Modifier.carouselParallaxScrollEffect(index, parallax, COVER_SHAPE)
            if (subtitle == null) AlbumTile(album, endpoint, cover = cover) { open(album) }
            else AlbumTile(album, endpoint, subtitle = subtitle(album), cover = cover) { open(album) }
        }
    }
}

private val COVER_SHAPE = RoundedCornerShape(16.dp)

/** [cover] goes on the cover only, outside its shared-element hand-off, for [AlbumRow]'s parallax. */
@Composable
internal fun AlbumTile(album: LibraryAlbum, endpoint: ServerEndpoint?,
    subtitle: String = "${album.tracks.size} ${if (album.tracks.size == 1) "song" else "songs"}",
    modifier: Modifier = Modifier.width(164.dp), cover: Modifier = Modifier, open: () -> Unit) {
    // Padded inside its own press box, so a press lights room around the title as well as the cover.
    Column(modifier.then(springyClick("Open album", RoundedCornerShape(24.dp), open)).padding(8.dp)) {
        Artwork(albumArt(endpoint, album), cover.then(sharedPicture(albumPictureKey(album.key)))
            .fillMaxWidth().aspectRatio(1f).clip(COVER_SHAPE), coverSeed(album.title, album.artist))
        Text(albumLabel(album.title), style = MaterialTheme.typography.titleSmall, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 2.dp, top = 8.dp))
        Text(subtitle, overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, modifier = Modifier.padding(start = 2.dp, bottom = 4.dp))
    }
}
