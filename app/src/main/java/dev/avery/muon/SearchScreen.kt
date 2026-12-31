package dev.avery.muon

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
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
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight

/** Enough state to tell "nothing typed" from "still searching" from "no matches". */
@Immutable
internal data class SearchResults(val tracks: List<TauonTrack> = emptyList(),
    val searching: Boolean = false, val completed: String = "",
    /** Matched against [completed], and shown only while their source is still the current one. */
    val artists: List<LibraryArtist> = emptyList(), val artistSource: ArtistGroups? = null,
    val albums: List<LibraryAlbum> = emptyList(), val albumSource: Projection<AlbumProjectionKey, List<LibraryAlbum>>? = null)

/**
 * [expanded] is the caller's, so a page opened from the results comes back to them. Collapsing the bar
 * keeps [query].
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchScreen(query: String, onQuery: (String) -> Unit, expanded: Boolean, onExpanded: (Boolean) -> Unit,
    searching: Boolean, topArtists: List<LibraryArtist>, newAlbums: List<LibraryAlbum>, pictures: CoverSource?,
    openArtist: (LibraryArtist) -> Unit, openAlbum: (LibraryAlbum) -> Unit,
    recent: List<String> = emptyList(), submit: (String) -> Unit = {}, clearRecent: () -> Unit = {},
    shortcuts: List<SearchShortcut> = emptyList(), inBar: Boolean = false, hint: String = SEARCH_HINT, counts: String? = null,
    header: TopAppBarState = rememberTopAppBarState(), art: GroundArt? = null, note: (@Composable () -> Unit)? = null, results: @Composable () -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    // Leaving for a page puts the keyboard away first, so it is not waiting over the page.
    val toArtist = { a: LibraryArtist -> keyboard?.hide(); openArtist(a) }
    val toAlbum = { a: LibraryAlbum -> keyboard?.hide(); openAlbum(a) }
    val again = { text: String -> onQuery(text); onExpanded(true) }
    if (inBar) {
        AnimatedContent(expanded, transitionSpec = { fadeIn(motionMedium()) togetherWith fadeOut(motionShort()) using null }, label = "search page") { typing ->
            if (!typing) SearchTop(counts, header, art) {
                SearchBrowse(topArtists, newAlbums, pictures, toArtist, toAlbum, Modifier.fillMaxSize(), recent, again, clearRecent, shortcuts = shortcuts, note = note)
            } else Column(Modifier.fillMaxSize()) {
                Box(Modifier.fillMaxWidth().height(2.dp)) { if (searching) LinearProgressIndicator(Modifier.fillMaxSize()) }
                if (query.isBlank()) SearchSuggestions(topArtists, newAlbums, pictures, toArtist, toAlbum, recent, again, clearRecent)
                else results()
            }
        }
        return
    }
    val inset by animateDpAsState(if (expanded) 0.dp else 16.dp, motionSpatialFull(), label = "search bar inset")
    // See-through bars let the browse page scroll on under the pill; a solid one keeps it below.
    val look = glassLook(LocalBarSurface.current, backdropOnThisPhone)
    val under = look != GlassLook.Solid
    val colors = MaterialTheme.colorScheme
    Box(Modifier.fillMaxSize()) {
        if (!expanded) SearchBrowse(topArtists, newAlbums, pictures, toArtist, toAlbum,
            Modifier.fillMaxSize().padding(top = if (under) 0.dp else SEARCH_BAR_ROOM), recent, again, clearRecent,
            top = if (under) SEARCH_BAR_ROOM else 0.dp, shortcuts, note)
        // Behind the collapsed pill: with Android 17 QPR2's backdrop, a uniform blur faded out downwards;
        // when Tinted, a band of the page's own colour.
        if (under && !expanded) Box(Modifier.align(Alignment.TopCenter).fillMaxWidth().height(SEARCH_BAR_ROOM + SEARCH_EDGE_FADE)
            .fadedBackdropBlur(SEARCH_EDGE_BLUR, SEARCH_FADE_HOLD, enabled = look == GlassLook.Glass)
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
                    placeholder = { Text(hint, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingIcon = {
                        if (expanded) IconButton(onClick = { onExpanded(false) }, shapes = IconButtonDefaults.shapes(),
                            modifier = Modifier.semantics { contentDescription = "Back" }) { MuonIcon("back") }
                        else MuonIcon("search")
                    },
                    trailingIcon = {
                        if (query.isNotEmpty()) IconButton(onClick = { onQuery("") }, shapes = IconButtonDefaults.shapes(),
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
            modifier = Modifier.align(Alignment.TopCenter).fillMaxWidth().padding(horizontal = inset),
        ) {
            // Reserved either way, so starting a search does not shift the results under the finger.
            Box(Modifier.fillMaxWidth().height(2.dp)) {
                if (searching) LinearProgressIndicator(Modifier.fillMaxSize())
            }
            if (query.isBlank()) SearchSuggestions(topArtists, newAlbums, pictures, toArtist, toAlbum, recent, again, clearRecent)
            else results()
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SearchTop(counts: String?, bar: TopAppBarState, art: GroundArt?, content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val height = libraryHeaderHeight(maxHeight.value, LocalDensity.current.fontScale)
        SideEffect { art?.headerFits = height != null }
        val scroll = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(bar)
        // Clear, for the art behind the page, as Library's.
        val colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent)
        Column(Modifier.fillMaxSize().then(if (height != null) Modifier.nestedScroll(scroll.nestedScrollConnection) else Modifier)) {
            if (height == null) TopAppBar(title = { Text("Search", style = MaterialTheme.typography.barTitle) }, colors = colors, windowInsets = WindowInsets(0))
            else LargeTopAppBar(title = {
                if (inCollapsedBarSlot()) Text("Search", style = MaterialTheme.typography.barTitle, maxLines = 1)
                else Column {
                    Text("Search", style = MaterialTheme.typography.screenTitle, maxLines = 1)
                    if (counts != null) Text(counts, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }, colors = colors, expandedHeight = height.dp, windowInsets = WindowInsets(0), scrollBehavior = scroll)
            content()
        }
    }
}

internal const val SEARCH_HINT = "Search songs, artists, albums"

/** The collapsed bar's height and the space around it. */
private val SEARCH_BAR_ROOM = 80.dp

/** How far the soft edge reaches below [SEARCH_BAR_ROOM] before the page shows sharp, and its blur at the top. */
private val SEARCH_EDGE_FADE = 24.dp
private val SEARCH_EDGE_BLUR = 16.dp
private const val SEARCH_PILL_GLASS_TINT = 0.62f

/** Full blur reaches about 73 of the band's 104 dp, past the pill, then fades. */
private const val SEARCH_FADE_HOLD = 0.7f

@Composable
private fun ArtistAvatarRow(artists: List<LibraryArtist>, pictures: CoverSource?, openArtist: (LibraryArtist) -> Unit) {
    val masks = rememberArtistMasks(80.dp)
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        items(artists, key = { it.key }, contentType = { "artist" }) { artist ->
            val mask = masks.ofArtist(artist.key)
            Column(Modifier.width(96.dp).then(springyClick("Open artist", RoundedCornerShape(16.dp)) { openArtist(artist) }).padding(vertical = 4.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                ArtistAvatar(artist, side = 80.dp, pictures = pictures, shape = mask.shape, covers = 1, mask = mask)
                Text(artistLabel(artist.name), style = MaterialTheme.typography.labelLarge, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                    modifier = Modifier.padding(top = 6.dp, start = 4.dp, end = 4.dp))
            }
        }
    }
}

@Composable
private fun SearchBrowse(artists: List<LibraryArtist>, albums: List<LibraryAlbum>, pictures: CoverSource?,
    openArtist: (LibraryArtist) -> Unit, openAlbum: (LibraryAlbum) -> Unit, modifier: Modifier,
    recent: List<String>, again: (String) -> Unit, clearRecent: () -> Unit, top: Dp = 0.dp, shortcuts: List<SearchShortcut> = emptyList(), note: (@Composable () -> Unit)? = null) {
    if (artists.isEmpty() && albums.isEmpty() && recent.isEmpty() && shortcuts.isEmpty() && note == null) {
        Box(modifier.padding(bottom = LocalUnderBars.current).padding(32.dp), contentAlignment = Alignment.Center) {
            Text("Your library, one search away.", color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        return
    }
    val albumRows = remember(albums) { albums.chunked(3) }
    LazyColumn(modifier, contentPadding = PaddingValues(top = top, bottom = 16.dp + LocalUnderBars.current)) {
        if (note != null) item(key = "note", contentType = "note") { note() }
        if (recent.isNotEmpty()) item(key = "recent", contentType = "recent") { RecentSearchChips(recent, again, clearRecent) }
        if (shortcuts.isNotEmpty()) {
            item(key = "shortcuts-label", contentType = "label") { SectionHeading("Shortcuts") }
            item(key = "shortcuts", contentType = "shortcuts") { SearchShortcuts(shortcuts) }
        }
        if (artists.isNotEmpty()) {
            item(key = "artists-label", contentType = "label") { SectionHeading("Artists") }
            item(key = "artists", contentType = "artists") { ArtistAvatarRow(artists, pictures, openArtist) }
        }
        if (albums.isNotEmpty()) {
            item(key = "albums-label", contentType = "label") { SectionHeading("Albums") }
            items(albumRows, key = { row -> "albums:" + row.first().key }, contentType = { "album-row" }) { row ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
                    row.forEach { album ->
                        AlbumTile(album, pictures, subtitle = artistLabel(displayCredits(album.artist)),
                            modifier = Modifier.weight(1f)) { openAlbum(album) }
                    }
                    // A short last row keeps the tiles the same size as the rows above.
                    repeat(3 - row.size) { Spacer(Modifier.weight(1f)) }
                }
            }
        }
    }
}

@Composable
private fun SearchSuggestions(artists: List<LibraryArtist>, albums: List<LibraryAlbum>, pictures: CoverSource?,
    openArtist: (LibraryArtist) -> Unit, openAlbum: (LibraryAlbum) -> Unit,
    recent: List<String>, again: (String) -> Unit, clearRecent: () -> Unit) {
    val suggestions = remember(artists, albums) { searchSuggestions(artists, albums) }
    val masks = rememberArtistMasks(48.dp)
    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp + LocalUnderBars.current)) {
        if (recent.isNotEmpty()) item(key = "recent", contentType = "recent") { RecentSearchChips(recent, again, clearRecent) }
        if (suggestions.isNotEmpty()) item(key = "label", contentType = "label") {
            SectionHeading("From your library")
        }
        items(suggestions, key = { it.fold({ a -> a.key }, { a -> a.key }) },
            contentType = { it.fold({ "artist" }, { "album" }) }) { suggestion ->
            suggestion.fold({ artist ->
                val mask = masks.ofArtist(artist.key)
                ListItem(onClick = { openArtist(artist) },
                    supportingContent = { Text("Artist") }, leadingContent = { ArtistAvatar(artist, side = 48.dp, pictures = pictures, shape = mask.shape, covers = 1, mask = mask) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 8.dp)
                        .semantics { onClick(label = "Open artist") { openArtist(artist); true } }) {
                    Text(artistLabel(artist.name), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }, { album ->
                ListItem(onClick = { openAlbum(album) },
                    supportingContent = { Text("Album · ${artistLabel(displayCredits(album.artist))}", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    leadingContent = { Artwork(albumArt(pictures, album), Modifier.size(48.dp).clip(RoundedCornerShape(10.dp)), coverSeed(album.title, album.artist), seedTheme = true) },
                    colors = ListItemDefaults.colors(containerColor = Color.Transparent),
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 8.dp)
                        .semantics { onClick(label = "Open album") { openAlbum(album); true } }) {
                    Text(albumLabel(album.title), maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            })
        }
    }
}

@Composable
private fun RecentSearchChips(recent: List<String>, again: (String) -> Unit, clear: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().animateContentSize(motionSpatial())) {
        Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 12.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Recent searches", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium,
                modifier = Modifier.weight(1f).semantics { heading() })
            TextButton(onClick = clear, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.TextButtonContentPadding, modifier = Modifier.semantics { contentDescription = "Clear recent searches" }) { Text("Clear") }
        }
        FlowRow(Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            recent.forEach { text ->
                key(text) {
                    val press = remember { MutableInteractionSource() }
                    SuggestionChip(onClick = { again(text) }, label = { Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        icon = { MuonIcon("history", Modifier.size(SuggestionChipDefaults.IconSize)) },
                        shape = heldShape(press), interactionSource = press, border = null,
                        colors = SuggestionChipDefaults.suggestionChipColors(containerColor = colors.secondaryContainer,
                            labelColor = colors.onSecondaryContainer, iconContentColor = colors.onSecondaryContainer),
                        // Without a height, each row keeps 48 dp for the finger and stands further from the next than the chips do.
                        modifier = Modifier.height(40.dp).semantics { contentDescription = "Search again for $text" })
                }
            }
        }
    }
}

internal sealed interface SearchSuggestion {
    data class Artist(val artist: LibraryArtist) : SearchSuggestion
    data class Album(val album: LibraryAlbum) : SearchSuggestion
}

private inline fun <R> SearchSuggestion.fold(artist: (LibraryArtist) -> R, album: (LibraryAlbum) -> R): R = when (this) {
    is SearchSuggestion.Artist -> artist(this.artist)
    is SearchSuggestion.Album -> album(this.album)
}

/** Up to [each] artists and [each] albums, alternating from an artist. */
internal fun searchSuggestions(artists: List<LibraryArtist>, albums: List<LibraryAlbum>, each: Int = 3): List<SearchSuggestion> {
    val a = artists.take(each).map { SearchSuggestion.Artist(it) }
    val b = albums.take(each).map { SearchSuggestion.Album(it) }
    return (0 until maxOf(a.size, b.size)).flatMap { listOfNotNull(a.getOrNull(it), b.getOrNull(it)) }
}

internal fun topArtists(artists: List<LibraryArtist>, count: Int = 10, checkpoint: () -> Unit = {}): List<LibraryArtist> =
    artists.filter { checkpoint(); it.name.isNotBlank() }
        .sortedWith(compareByDescending<LibraryArtist> { it.tracks.size }.checked(checkpoint)).take(count)

internal fun newestAlbums(albums: List<LibraryAlbum>, count: Int = 9, checkpoint: () -> Unit = {}): List<LibraryAlbum> =
    sortAlbums(albums.filter { checkpoint(); it.title.isNotBlank() }, AlbumOrder.Added, checkpoint = checkpoint).take(count)

/** Adds nothing, not even the Songs heading, when only songs matched. [best] has its own place above the shelves. */
internal fun LazyListScope.searchCollection(best: SearchMatch?, foundArtists: List<LibraryArtist>, foundAlbums: List<LibraryAlbum>,
    pictures: CoverSource?, canPlay: Boolean, play: (SearchMatch) -> Unit, openArtist: (LibraryArtist) -> Unit, openAlbum: (LibraryAlbum) -> Unit) {
    if (best != null) item(key = "search:best", contentType = "best") {
        BestMatchCard(best, pictures, canPlay, play = { play(best) }) {
            when (best) {
                is SearchMatch.Artist -> openArtist(best.artist)
                is SearchMatch.Album -> openAlbum(best.album)
                is SearchMatch.Song -> play(best)
            }
        }
    }
    val artists = foundArtists.filter { it != (best as? SearchMatch.Artist)?.artist }
    val albums = foundAlbums.filter { it != (best as? SearchMatch.Album)?.album }
    if (best == null && artists.isEmpty() && albums.isEmpty()) return
    if (artists.isNotEmpty()) {
        item(key = "search:artists", contentType = "label") { SectionHeading("Artists") }
        item(key = "search:artist-row", contentType = "artists") { ArtistAvatarRow(artists, pictures, openArtist) }
    }
    if (albums.isNotEmpty()) {
        item(key = "search:albums", contentType = "label") { SectionHeading("Albums") }
        item(key = "search:album-row", contentType = "albums") {
            AlbumRow(albums, pictures, subtitle = { artistLabel(displayCredits(it.artist)) }, open = openAlbum)
        }
    }
    item(key = "search:songs", contentType = "label") { SectionHeading("Songs") }
}
