package dev.avery.muon

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.material3.TopAppBarState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/**
 * The copies on this device as a library of their own, so Search works on them as it does on Tauon's. A track's
 * ID here is its copy's place in [copies], oldest first, and means nothing to Tauon.
 */
internal class SavedCatalog(val copies: List<SavedEntry>, val tracks: List<TauonTrack>, val artists: List<LibraryArtist>,
    val albums: List<LibraryAlbum>) : CoverSource {
    override fun cover(track: TauonTrack): String? = copies.getOrNull(track.id.toInt())?.coverUrl()

    fun copiesOf(tracks: List<TauonTrack>): List<SavedEntry> = tracks.map { copies[it.id.toInt()] }
}

/** Off the main thread. */
internal fun savedCatalog(items: List<SavedEntry>, checkpoint: () -> Unit = {}): SavedCatalog {
    val copies = items.sortedBy { checkpoint(); it.addedMs }
    val tracks = copies.mapIndexed { index, entry ->
        checkpoint()
        entry.displaySong?.copy(id = index.toLong(), playable = entry.complete)
            ?: TauonTrack(index.toLong(), entry.title(), "", "", 0, playable = entry.complete, hasLyrics = false)
    }
    return SavedCatalog(copies, tracks, groupArtists(tracks, checkpoint), groupAlbums(tracks, checkpoint))
}

/** What [completed] found in [catalog], whose tracks these are. [songs] are in the order they are shown and queued. */
internal class SavedFound(val catalog: SavedCatalog, val completed: String, val best: SearchMatch?, val artists: List<LibraryArtist>, val albums: List<LibraryAlbum>,
    val songs: List<SavedEntry>)

internal fun findSaved(catalog: SavedCatalog, query: String, checkpoint: () -> Unit = {}): SavedFound {
    val needle = query.trim()
    val tracks = searchTracks(catalog.tracks, needle, checkpoint)
    val artists = searchArtists(catalog.artists, needle, checkpoint = checkpoint)
    val albums = searchAlbums(catalog.albums, needle, checkpoint = checkpoint)
    return SavedFound(catalog, needle, bestMatch(needle, artists, albums, tracks), artists, albums,
        sortSavedEntries(catalog.copiesOf(tracks), SongOrder.Title, checkpoint = checkpoint))
}

/** Search over saved songs, as the Library then shows; [note] says so while Tauon can't be reached. [open] takes the key of a [SavedGroup]. */
@Composable
internal fun OfflineSearch(library: SavedLibraryState, query: String, onQuery: (String) -> Unit, expanded: Boolean, onExpanded: (Boolean) -> Unit,
    recent: RecentSearches, inBar: Boolean, header: TopAppBarState, art: GroundArt, current: String?, playing: () -> Boolean, ready: Boolean,
    cardUnavailable: Boolean, actions: SavedActions, note: OfflineNote?, rise: MenuRise, open: (String) -> Unit) {
    val items = (library as? SavedLibraryState.Ready)?.items.orEmpty()
    val catalog by produceState<SavedCatalog?>(null, items) {
        value = withContext(Dispatchers.Default) { val job = currentCoroutineContext(); savedCatalog(items) { job.ensureActive() } }
    }
    val found by produceState<SavedFound?>(null, catalog, query) {
        val from = catalog
        if (from == null || query.isBlank()) { value = null; return@produceState }
        if (value != null) delay(SEARCH_DEBOUNCE_MS)
        value = withContext(Dispatchers.Default) { val job = currentCoroutineContext(); findSaved(from, query) { job.ensureActive() } }
    }
    val artists = remember(catalog) { topArtists(catalog?.artists.orEmpty()) }
    val albums = remember(catalog) { newestAlbums(catalog?.albums.orEmpty()) }
    val keyboard = LocalSoftwareKeyboardController.current
    val progress = rememberSavedProgress(items)
    var details by remember { mutableStateOf<Pair<SavedEntry, List<SavedEntry>>?>(null) }
    fun chosen() { keyboard?.hide(); recent.remember(query) }
    val toArtist = { artist: LibraryArtist -> chosen(); open(artist.key) }
    val toAlbum = { album: LibraryAlbum -> chosen(); open(album.key) }
    SearchScreen(query, onQuery, expanded, onExpanded, searching = false, artists, albums, catalog, toArtist, toAlbum,
        recent = recent.items, submit = recent::remember, clearRecent = recent::clear, inBar = inBar, hint = SAVED_SEARCH_HINT,
        counts = savedSubtitle(items.size, away = note != null, cardOut = cardUnavailable), header = header, art = art,
        note = note?.let { { OfflineNoteRow(it, Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) } }) {
        val shown = found
        if (shown == null || shown.songs.isEmpty() && shown.artists.isEmpty() && shown.albums.isEmpty())
            EmptyMessageList(searchEmptyText(query, searching = shown == null, shown?.completed.orEmpty()))
        else LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 16.dp + LocalUnderBars.current)) {
            searchCollection(shown.best, shown.artists, shown.albums, shown.catalog, ready, play = { match ->
                chosen()
                when (match) {
                    is SearchMatch.Artist -> actions.playAll(shown.catalog.copiesOf(match.artist.tracks), false)
                    is SearchMatch.Album -> actions.playAll(shown.catalog.copiesOf(match.album.tracks), false)
                    is SearchMatch.Song -> actions.play(shown.songs, shown.catalog.copiesOf(listOf(match.track)).first())
                }
            }, toArtist, toAlbum)
            itemsIndexed(shown.songs, key = { _, it -> it.ref.handle }, contentType = { _, _ -> "saved" }) { i, entry ->
                OfflineRow(entry, shown.songs, i, current, playing, ready, progress, actions) { details = entry to shown.songs }
            }
        }
    }
    // Held here, as the sheet lets go of it before its Play runs.
    val opened = details
    SavedCopySheets(opened?.first, rise, ready, library !is SavedLibraryState.Failed, progress, actions.retryBlocker,
        places = { entry -> catalog?.placesOf(entry, toAlbum, toArtist).orEmpty() }, dismiss = { details = null },
        play = { entry -> actions.play(opened?.second ?: listOf(entry), entry) }, remove = actions.remove, retry = { actions.retry(listOf(it)) })
}

private fun SavedCatalog.placesOf(entry: SavedEntry, openAlbum: (LibraryAlbum) -> Unit, openArtist: (LibraryArtist) -> Unit): List<SongPlace> {
    val track = tracks.getOrNull(copies.indexOfFirst { it.ref == entry.ref }) ?: return emptyList()
    return songPlaces(this, songAlbum(track, albums), songArtists(track, artists), openAlbum, openArtist)
}

internal const val SAVED_SEARCH_HINT = "Search saved songs"
