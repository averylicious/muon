package dev.avery.muon

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.util.Locale
import kotlin.coroutines.CoroutineContext

/**
 * [owner] is exactly what [value] was made from. Show it only while [owner] equals what the screen would
 * ask for now: a result for an earlier snapshot, server, order or locale is then hidden in the same
 * composition the request changes, before any effect runs. Owners must compare snapshots and groups by
 * identity, never the lists they hold.
 */
internal class Projection<K, T>(val owner: K, val value: T)

internal fun <K, T> Projection<K, T>?.current(owner: K): T? = this?.takeIf { it.owner == owner }?.value

/** [origin] keeps a server change from reusing one snapshot's order. */
internal data class SongProjectionKey(val snapshot: LibrarySnapshot, val origin: String?,
    val order: SongOrder, val locale: Locale)

/** [groups] already carries its snapshot and server. */
internal data class ArtistProjectionKey(val groups: ArtistGroups, val order: ArtistOrder, val locale: Locale)
internal data class AlbumProjectionKey(val groups: AlbumGroups, val order: AlbumOrder, val locale: Locale)

/** What Search shows before anything is typed. */
internal class GroupBrowse(val groups: ArtistGroups, val artists: List<LibraryArtist>, val albums: List<LibraryAlbum>)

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
