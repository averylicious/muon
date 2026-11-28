package dev.avery.muon

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.blur.BlurRadiusSpec
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/** Results plus enough state to tell "nothing typed" from "still searching" from "no matches". */
@Immutable
internal data class SearchResults(val tracks: List<TauonTrack> = emptyList(),
    val searching: Boolean = false, val completed: String = "",
    /** Matched against [completed], and shown only while their source is still the current one. */
    val artists: List<LibraryArtist> = emptyList(), val artistSource: ArtistGroups? = null,
    val albums: List<LibraryAlbum> = emptyList(), val albumSource: Projection<AlbumProjectionKey, List<LibraryAlbum>>? = null)

/**
 * The Search tab (#48, mockups 07 to 09): a Material 3 search bar, a filled pill at rest, over a
 * browse of the library — its biggest artists and newest albums — since Muon keeps no search history.
 * Tapping the bar expands it to fill the screen with the keyboard up: before typing it suggests from
 * the library, and once there is a query it shows [results]. Back, or the arrow, returns to the bar
 * and keeps the query; the cross empties it.
 *
 * [expanded] is the caller's, so a page opened from the results comes back to them.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchScreen(query: String, onQuery: (String) -> Unit, expanded: Boolean, onExpanded: (Boolean) -> Unit,
    searching: Boolean, topArtists: List<LibraryArtist>, newAlbums: List<LibraryAlbum>, endpoint: ServerEndpoint?,
    openArtist: (LibraryArtist) -> Unit, openAlbum: (LibraryAlbum) -> Unit,
    recent: List<String> = emptyList(), submit: (String) -> Unit = {}, clearRecent: () -> Unit = {},
    glass: SearchGlass = SearchGlass.Today, results: @Composable () -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    // Leaving for a page puts the keyboard away first, so it is not waiting over the page.
    val toArtist = { a: LibraryArtist -> keyboard?.hide(); openArtist(a) }
    val toAlbum = { a: LibraryAlbum -> keyboard?.hide(); openAlbum(a) }
    // A recent search runs again: its words go back in the field, which opens with them.
    val again = { text: String -> onQuery(text); onExpanded(true) }
    val inset by animateDpAsState(if (expanded) 0.dp else 16.dp, motionSpatialFull(), label = "search bar inset")
    // Glass or see-through bars let the browse page scroll on under the pill (the Gen 4 mockup); a
    // solid one keeps the page below it, as before.
    val look = glassLook(LocalBarSurface.current, backdropOnThisPhone)
    val under = look != GlassLook.Solid
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize()) {
        if (!expanded) SearchBrowse(topArtists, newAlbums, endpoint, toArtist, toAlbum,
            Modifier.fillMaxSize().padding(top = if (under) 0.dp else SEARCH_BAR_ROOM), recent, again, clearRecent,
            top = if (under) SEARCH_BAR_ROOM else 0.dp)
        // Behind the collapsed pill: on 37.2 a blur that fades out downwards, so rows dissolve into the
        // top instead of meeting an edge; when Tinted, a band of the page's own colour.
        if (under && !expanded) Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(SEARCH_BAR_ROOM + SEARCH_EDGE_FADE)
            .backdropBlur(if (glass == SearchGlass.Uniform) BlurRadiusSpec.uniform(SEARCH_EDGE_BLUR)
                else BlurRadiusSpec.verticalGradient(SEARCH_EDGE_BLUR, 0.dp), RectangleShape, enabled = look == GlassLook.Glass)
            .background(if (look == GlassLook.Glass) Brush.verticalGradient(0f to colors.background.copy(alpha = 0.8f),
                0.6f to colors.background.copy(alpha = 0.6f), 1f to Color.Transparent)
                else Brush.verticalGradient(0f to colors.background.copy(alpha = TINTED_TINT),
                    SEARCH_BAR_ROOM / (SEARCH_BAR_ROOM + SEARCH_EDGE_FADE) to colors.background.copy(alpha = TINTED_TINT),
                    1f to Color.Transparent)))
        val pill = SearchBarDefaults.colors().containerColor
        SearchBar(
            inputField = {
                SearchBarDefaults.InputField(query = query, onQueryChange = onQuery,
                    onSearch = { keyboard?.hide(); submit(it) }, expanded = expanded, onExpandedChange = onExpanded,
                    placeholder = { Text("Search songs, artists, albums", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = {
                        if (expanded) IconButton(onClick = { onExpanded(false) },
                            modifier = Modifier.semantics { contentDescription = "Back" }) { MuonIcon("back") }
                        else MuonIcon("search")
                    },
                    trailingIcon = {
                        if (query.isNotEmpty()) IconButton(onClick = { onQuery("") },
                            modifier = Modifier.semantics { contentDescription = "Clear search" }) { MuonIcon("close") }
                    })
            },
            expanded = expanded, onExpandedChange = onExpanded,
            // Opened, the bar is the whole page, so only the collapsed pill is see-through.
            colors = SearchBarDefaults.colors(containerColor = if (expanded) pill else pill.copy(alpha = when (look) {
                GlassLook.Glass -> SEARCH_PILL_GLASS_TINT
                GlassLook.Tinted -> TINTED_TINT
                GlassLook.Solid -> 1f
            })),
            // The tab already sits inside the app's insets.
            windowInsets = WindowInsets(0),
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(horizontal = inset)
                .backdropBlur(BlurRadiusSpec.uniform(SEARCH_PILL_BLUR), SearchBarDefaults.inputFieldShape,
                    enabled = look == GlassLook.Glass && !expanded && glass == SearchGlass.Today),
        ) {
            // Reserved either way, so starting a search does not shift the results under the finger.
            Box(Modifier.fillMaxWidth().height(2.dp)) {
                if (searching) LinearProgressIndicator(Modifier.fillMaxSize())
            }
            if (query.isBlank()) SearchSuggestions(topArtists, newAlbums, endpoint, toArtist, toAlbum, recent, again, clearRecent)
            else results()
        }
    }
}

/** Room the collapsed bar takes at the top: its height and the space around it. */
private val SEARCH_BAR_ROOM = 80.dp

/** Below that room, how far the soft edge reaches before the page shows sharp, and its blur at the top. */
private val SEARCH_EDGE_FADE = 24.dp
private val SEARCH_EDGE_BLUR = 16.dp
private val SEARCH_PILL_BLUR = 20.dp
private const val SEARCH_PILL_GLASS_TINT = 0.62f

/** Artists as round avatars in a row that scrolls sideways, each opening its page. */
@Composable
private fun ArtistAvatarRow(artists: List<LibraryArtist>, endpoint: ServerEndpoint?, openArtist: (LibraryArtist) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(artists, key = { it.key }, contentType = { "artist" }) { artist ->
            Column(Modifier.width(96.dp).clip(RoundedCornerShape(16.dp))
                .clickable(onClickLabel = "Open artist") { openArtist(artist) }.padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                ArtistAvatar(artist, side = 80.dp, endpoint = endpoint)
                Text(artistLabel(artist.name), style = MaterialTheme.typography.labelLarge, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp, start = 4.dp, end = 4.dp))
            }
        }
    }
}

/** At rest: the artists with the most songs, then the newest albums, three to a row. */
@Composable
private fun SearchBrowse(artists: List<LibraryArtist>, albums: List<LibraryAlbum>, endpoint: ServerEndpoint?,
    openArtist: (LibraryArtist) -> Unit, openAlbum: (LibraryAlbum) -> Unit, modifier: Modifier,
    recent: List<String>, again: (String) -> Unit, clearRecent: () -> Unit, top: Dp = 0.dp) {
    if (artists.isEmpty() && albums.isEmpty() && recent.isEmpty()) {
        Box(modifier.padding(bottom = LocalUnderBars.current).padding(32.dp), contentAlignment = Alignment.Center) {
            Text("Your collection, one search away.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    LazyColumn(modifier, contentPadding = PaddingValues(top = top, bottom = 16.dp + LocalUnderBars.current)) {
        if (recent.isNotEmpty()) item(key = "recent", contentType = "recent") { RecentSearchChips(recent, again, clearRecent) }
        if (artists.isNotEmpty()) {
            item(key = "artists-label", contentType = "label") { SectionHeading("Artists") }
            item(key = "artists", contentType = "artists") { ArtistAvatarRow(artists, endpoint, openArtist) }
        }
        if (albums.isNotEmpty()) {
            item(key = "albums-label", contentType = "label") { SectionHeading("Albums") }
            items(albums.chunked(3), key = { row -> "albums:" + row.first().key }, contentType = { "album-row" }) { row ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    row.forEach { album ->
                        AlbumTile(album, endpoint, subtitle = artistLabel(displayCredits(album.artist)),
                            modifier = Modifier.weight(1f)) { openAlbum(album) }
                    }
                    // A short last row keeps the tiles the same size as the rows above.
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

/** Before typing: a few artists and albums from the library to jump to, alternating. */
@Composable
private fun SearchSuggestions(artists: List<LibraryArtist>, albums: List<LibraryAlbum>, endpoint: ServerEndpoint?,
    openArtist: (LibraryArtist) -> Unit, openAlbum: (LibraryAlbum) -> Unit,
    recent: List<String>, again: (String) -> Unit, clearRecent: () -> Unit) {
    val suggestions = remember(artists, albums) { searchSuggestions(artists, albums) }
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp + LocalUnderBars.current)) {
        if (recent.isNotEmpty()) item(key = "recent", contentType = "recent") { RecentSearchChips(recent, again, clearRecent) }
        if (suggestions.isNotEmpty()) item(key = "label", contentType = "label") {
            Text("From your library", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 16.dp, bottom = 4.dp))
        }
        items(suggestions, key = { it.fold({ a -> a.key }, { a -> a.key }) }) { suggestion ->
            suggestion.fold({ artist ->
                ListItem(headlineContent = { Text(artistLabel(artist.name), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text("Artist") }, leadingContent = { ArtistAvatar(artist, side = 48.dp, endpoint = endpoint) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.padding(horizontal = 8.dp).clip(RoundedCornerShape(16.dp))
                        .clickable(onClickLabel = "Open artist") { openArtist(artist) })
            }, { album ->
                ListItem(headlineContent = { Text(albumLabel(album.title), maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    supportingContent = { Text("Album · ${artistLabel(displayCredits(album.artist))}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { Artwork(albumArt(endpoint, album), Modifier.size(48.dp).clip(RoundedCornerShape(10.dp))) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    modifier = Modifier.padding(horizontal = 8.dp).clip(RoundedCornerShape(16.dp))
                        .clickable(onClickLabel = "Open album") { openAlbum(album) })
            })
        }
    }
}

/**
 * The searches made on this phone, newest first, as chips (the Refined mockup): a tap runs one again,
 * and Clear forgets them all. They change in place as searches are added, removed or cleared.
 */
@Composable
private fun RecentSearchChips(recent: List<String>, again: (String) -> Unit, clear: () -> Unit) {
    Column(Modifier.fillMaxWidth().animateContentSize(motionSpatial())) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Recent searches", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
                modifier = Modifier.weight(1f).semantics { heading() })
            TextButton(onClick = clear, modifier = Modifier.semantics { contentDescription = "Clear recent searches" }) { Text("Clear") }
        }
        FlowRow(Modifier.fillMaxWidth().padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            recent.forEach { text ->
                key(text) {
                    SuggestionChip(onClick = { again(text) }, label = { Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        icon = { MuonIcon("history", Modifier.size(SuggestionChipDefaults.IconSize)) },
                        modifier = Modifier.semantics { contentDescription = "Search again for $text" })
                }
            }
        }
    }
}

/** One suggestion before typing: an artist or an album. */
internal sealed interface SearchSuggestion {
    data class Artist(val artist: LibraryArtist) : SearchSuggestion
    data class Album(val album: LibraryAlbum) : SearchSuggestion
}

private inline fun <R> SearchSuggestion.fold(artist: (LibraryArtist) -> R, album: (LibraryAlbum) -> R): R = when (this) {
    is SearchSuggestion.Artist -> artist(this.artist)
    is SearchSuggestion.Album -> album(this.album)
}

/** Up to [each] artists and [each] albums, alternating from an artist, as the mockup's list does. */
internal fun searchSuggestions(artists: List<LibraryArtist>, albums: List<LibraryAlbum>, each: Int = 3): List<SearchSuggestion> {
    val a = artists.take(each).map { SearchSuggestion.Artist(it) }
    val b = albums.take(each).map { SearchSuggestion.Album(it) }
    return (0 until maxOf(a.size, b.size)).flatMap { listOfNotNull(a.getOrNull(it), b.getOrNull(it)) }
}

/** The browse at rest and the suggestions: the artists with the most songs, and the newest albums. */
internal fun topArtists(artists: List<LibraryArtist>, count: Int = 10, checkpoint: () -> Unit = {}): List<LibraryArtist> =
    artists.filter { checkpoint(); it.name.isNotBlank() }
        .sortedWith(compareByDescending<LibraryArtist> { it.tracks.size }.checked(checkpoint)).take(count)

internal fun newestAlbums(albums: List<LibraryAlbum>, count: Int = 9, checkpoint: () -> Unit = {}): List<LibraryAlbum> =
    sortAlbums(albums.filter { checkpoint(); it.title.isNotBlank() }, AlbumOrder.Added, checkpoint = checkpoint).take(count)

/**
 * Above a search's songs: the artists and albums it matched, each opening its page, so an album can
 * be found and played as a whole rather than one song at a time. Nothing is added when neither matched,
 * and the songs keep the screen to themselves.
 */
internal fun LazyListScope.searchCollection(artists: List<LibraryArtist>, albums: List<LibraryAlbum>,
    endpoint: ServerEndpoint?, openArtist: (LibraryArtist) -> Unit, openAlbum: (LibraryAlbum) -> Unit) {
    if (artists.isEmpty() && albums.isEmpty()) return
    if (artists.isNotEmpty()) {
        item(key = "search:artists", contentType = "label") { SectionHeading("Artists") }
        // The matched artists as the same row of avatars as at rest (the Refined mockup).
        item(key = "search:artist-row", contentType = "artists") { ArtistAvatarRow(artists, endpoint, openArtist) }
    }
    if (albums.isNotEmpty()) {
        item(key = "search:albums", contentType = "label") { SectionHeading("Albums") }
        item(key = "search:album-row", contentType = "albums") {
            AlbumRow(albums, endpoint, subtitle = { artistLabel(displayCredits(it.artist)) }, open = openAlbum)
        }
    }
    item(key = "search:songs", contentType = "label") { SectionHeading("Songs") }
}
