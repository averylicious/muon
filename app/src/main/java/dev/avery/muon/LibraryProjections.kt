package dev.avery.muon

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalLocale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.CoroutineContext

@Stable
internal class LibraryBrowseState(
    val all: List<TauonTrack>,
    val artists: List<LibraryArtist>?,
    val albums: List<LibraryAlbum>?,
    val songs: List<TauonTrack>?,
    val sortedArtists: List<LibraryArtist>?,
    val sortedAlbums: List<LibraryAlbum>?,
    val playingTrack: TauonTrack?,
    val playingLyrics: Boolean,
    val search: SearchResults,
    val foundArtists: List<LibraryArtist>,
    val foundAlbums: List<LibraryAlbum>,
    val browseArtists: List<LibraryArtist>,
    val browseAlbums: List<LibraryAlbum>,
)

@Composable
internal fun rememberLibraryBrowseState(
    model: LibraryModel,
    library: LibrarySettings,
    playingMediaId: String?,
    query: String,
    art: GroundArt,
    needsGroups: Boolean,
): LibraryBrowseState {
    // One object per library snapshot: the tracks everything lists, and the identity artist
    // grouping is keyed and checked on.
    val snapshot = model.librarySnapshot
    val all = snapshot.tracks
    // Which song each artwork address names, published before any of this library's artwork
    // loads, so a picture kept on disk is only ever shown for the song it was stored for.
    val identities = remember(snapshot, model.endpoint) {
        val ep = model.endpoint ?: return@remember emptyMap()
        snapshot.identities.takeIf { it.isNotEmpty() || all.isEmpty() } ?: artworkIdentities(ep, all)
    }
    SideEffect { ArtworkIdentities.publish(identities) }
    val origin = model.endpoint?.origin
    // Grouped off the main thread, once per library snapshot. Keyed on the same snapshot identity that
    // decides whether the groups still apply, so every snapshot the guard would refuse starts its own
    // grouping, and a newer one cancels an unfinished one.
    val groupsNeeded by rememberUpdatedState(needsGroups)
    var artistGroups by remember { mutableStateOf<ArtistGroups?>(null) }
    var albumGroups by remember { mutableStateOf<AlbumGroups?>(null) }
    var groupBrowse by remember { mutableStateOf<EmptyQueryBrowse?>(null) }
    LaunchedEffect(snapshot, origin) {
        val grouping = origin ?: run { artistGroups = null; albumGroups = null; groupBrowse = null; return@LaunchedEffect }
        // A new snapshot already hides the old groups. Drop their retained graph now, rather
        // than keeping it throughout replacement work. Superseded CPU loops must observe cancel.
        artistGroups = null; albumGroups = null; groupBrowse = null
        // When the view on screen does not read groups, let the Connect-to-header flight finish before competing with it.
        snapshotFlow { groupsNeeded || (!art.holdConnect && !art.arriving) }.first { it }
        val (grouped, albumsGrouped, browse) = withContext(Dispatchers.Default) {
            val job = currentCoroutineContext()
            val check = { job.ensureActive() }
            val artistsGrouped = groupArtists(snapshot.tracks, check)
            val albumsGrouped = groupAlbums(snapshot.tracks, check)
            Triple(artistsGrouped, albumsGrouped,
                topArtists(artistsGrouped, checkpoint = check) to newestAlbums(albumsGrouped, checkpoint = check))
        }
        val owner = ArtistGroups(grouping, snapshot, grouped)
        artistGroups = owner
        albumGroups = AlbumGroups(grouping, snapshot, albumsGrouped)
        groupBrowse = EmptyQueryBrowse(owner, browse.first, browse.second)
    }
    // The raw current groups, which validate saved pages and selections.
    val artists = currentArtists(artistGroups, origin, snapshot)
    val albums = currentAlbums(albumGroups, origin, snapshot)
    val artistSource = artistGroups?.takeIf { artists != null }
    val albumSource = albumGroups?.takeIf { albums != null }
    // The chosen orders are sorted on a worker, each tagged with what it was sorted from. A changed
    // snapshot, server, order or locale hides the old order in this same composition; the effect then
    // drops it, and a newer request cancels an unfinished sort. Null is loading.
    val locale = LocalLocale.current.platformLocale
    val songKey = SongProjectionKey(snapshot, origin, library.songOrder, locale)
    val preSorted = remember(songKey) { preSortedSongs(snapshot, songKey) }
    var songProjection by remember { mutableStateOf<Projection<SongProjectionKey, List<TauonTrack>>?>(null) }
    LaunchedEffect(songKey) {
        if (preSorted != null) {
            if (songProjection != null) songProjection = null
            return@LaunchedEffect
        }
        songProjection = null
        songProjection = projectSongs(songKey)
    }
    val songs = (preSorted ?: songProjection).current(songKey)
    val artistOrderKey = artistSource?.let { ArtistProjectionKey(it, library.artistOrder, locale) }
    var artistProjection by remember { mutableStateOf<Projection<ArtistProjectionKey, List<LibraryArtist>>?>(null) }
    LaunchedEffect(artistOrderKey) {
        artistProjection = null
        artistProjection = projectArtists(artistOrderKey ?: return@LaunchedEffect)
    }
    val sortedArtists = artistOrderKey?.let { artistProjection.current(it) }
    val albumOrderKey = albumSource?.let { AlbumProjectionKey(it, library.albumOrder, locale) }
    var albumProjection by remember { mutableStateOf<Projection<AlbumProjectionKey, List<LibraryAlbum>>?>(null) }
    LaunchedEffect(albumOrderKey) {
        albumProjection = null
        albumProjection = projectAlbums(albumOrderKey ?: return@LaunchedEffect)
    }
    val albumView = albumOrderKey?.let { key -> albumProjection?.takeIf { it.owner == key } }
    val sortedAlbums = albumView?.value
    val playingId = trackIdFromMediaId(playingMediaId, origin)
    // Read from the library: the player's item doesn't say whether Tauon has lyrics.
    val playingTrack = remember(playingId, snapshot) { playingId?.let { id -> snapshot.tracks.firstOrNull { it.id == id } } }
    // A saved copy has no library row; its lyrics are the ones kept with it.
    val savedLyricsKept by produceState(false, playingMediaId) {
        value = false
        val id = playingMediaId?.takeIf { isSavedHandle(it) } ?: return@produceState
        value = withContext(Dispatchers.IO) {
            runCatching { OfflineStore.hasSavedLyrics(id) }.getOrDefault(false)
        }
    }
    val playingLyrics = playingTrack?.hasLyrics == true || savedLyricsKept
    // Off the main thread and debounced, because filtering a large library would stall typing; hoisted
    // here so results survive a trip to another tab. Reset at once when the library changes: never offer
    // old server track IDs while the replacement library's search is still debouncing.
    val search by key(snapshot, origin) {
        produceState(SearchResults(), query, artistSource, albumView) {
            value = runSearch(value, query, all, artistSource, albumView, { value = it })
        }
    }
    // Only from the sources now current: a newer grouping or album order hides older matches.
    val foundArtists = if (artistSource != null && search.artistSource === artistSource) search.artists else emptyList()
    val foundAlbums = if (albumView != null && search.albumSource === albumView) search.albums else emptyList()
    val browse = groupBrowse?.takeIf { artistSource != null && it.groups === artistSource }
    return LibraryBrowseState(
        all = all,
        artists = artists,
        albums = albums,
        songs = songs,
        sortedArtists = sortedArtists,
        sortedAlbums = sortedAlbums,
        playingTrack = playingTrack,
        playingLyrics = playingLyrics,
        search = search,
        foundArtists = foundArtists,
        foundAlbums = foundAlbums,
        browseArtists = browse?.artists.orEmpty(),
        browseAlbums = browse?.albums.orEmpty(),
    )
}

/** [mediaId] is Muon's `<origin>/<id>`; null for another server's. */
internal fun trackIdFromMediaId(mediaId: String?, origin: String?): Long? {
    if (mediaId == null || origin == null || !mediaId.startsWith("$origin/")) return null
    return mediaId.substring(origin.length + 1).toLongOrNull()
}

/**
 * [owner] is exactly what [value] was made from. Show it only while [owner] equals what the screen would
 * ask for now: a result for an earlier snapshot, server, order or locale is then hidden in the same
 * composition the request changes, before any effect runs. Owners must compare snapshots and groups by
 * identity, never the lists they hold.
 */
internal class Projection<K, T>(val owner: K, val value: T)

internal fun <K, T> Projection<K, T>?.current(owner: K): T? = this?.takeIf { it.owner == owner }?.value

internal fun preSortedSongs(snapshot: LibrarySnapshot, key: SongProjectionKey): Projection<SongProjectionKey, List<TauonTrack>>? =
    snapshot.initialSongs?.takeIf { it.origin == key.origin && it.order == key.order && it.locale == key.locale }
        ?.let { Projection(key, it.tracks) }

/** [origin] keeps a server change from reusing one snapshot's order. */
internal data class SongProjectionKey(val snapshot: LibrarySnapshot, val origin: String?,
    val order: SongOrder, val locale: Locale)

/** [groups] already carries its snapshot and server. */
internal data class ArtistProjectionKey(val groups: ArtistGroups, val order: ArtistOrder, val locale: Locale)
internal data class AlbumProjectionKey(val groups: AlbumGroups, val order: AlbumOrder, val locale: Locale)

internal class EmptyQueryBrowse(val groups: ArtistGroups, val artists: List<LibraryArtist>, val albums: List<LibraryAlbum>)

internal suspend fun projectSongs(key: SongProjectionKey, worker: CoroutineContext = Dispatchers.Default) =
    withContext(worker) {
        val job = currentCoroutineContext()
        Projection(key, sortSongs(key.snapshot.tracks, key.order, libraryCollator(key.locale)) { job.ensureActive() })
    }

internal suspend fun projectArtists(key: ArtistProjectionKey, worker: CoroutineContext = Dispatchers.Default) =
    withContext(worker) {
        val job = currentCoroutineContext()
        Projection(key, sortArtists(key.groups.artists, key.order, libraryCollator(key.locale)) { job.ensureActive() })
    }

internal suspend fun projectAlbums(key: AlbumProjectionKey, worker: CoroutineContext = Dispatchers.Default) =
    withContext(worker) {
        val job = currentCoroutineContext()
        Projection(key, sortAlbums(key.groups.albums, key.order, libraryCollator(key.locale)) { job.ensureActive() })
    }

/**
 * Pass the raw artist groups: their order breaks ties. When only the artist/album sources changed, the
 * finished songs are reused at once and [SearchResults.completed] stays the same, so the saved results
 * list keeps its place. [previous] must come from the same snapshot.
 */
internal suspend fun runSearch(previous: SearchResults, query: String, tracks: List<TauonTrack>,
    artists: ArtistGroups?, albums: Projection<AlbumProjectionKey, List<LibraryAlbum>>?,
    searching: (SearchResults) -> Unit, worker: CoroutineContext = Dispatchers.Default): SearchResults {
    val needle = query.trim()
    if (needle.isEmpty()) return SearchResults()
    val again = previous.completed == needle
    if (!again) {
        searching(previous.copy(searching = true))
        delay(SEARCH_DEBOUNCE_MS)
    }
    return withContext(worker) {
        val job = currentCoroutineContext()
        val check = { job.ensureActive() }
        SearchResults(if (again) previous.tracks else searchTracks(tracks, needle, check),
            searching = false, completed = needle,
            artists = artists?.let { searchArtists(it.artists, needle, checkpoint = check) }.orEmpty(), artistSource = artists,
            albums = albums?.let { searchAlbums(it.value, needle, checkpoint = check) }.orEmpty(), albumSource = albums)
    }
}
