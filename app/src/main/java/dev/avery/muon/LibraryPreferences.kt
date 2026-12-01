package dev.avery.muon

import android.content.Context
import android.content.SharedPreferences
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext

enum class LibraryView { Songs, Albums, Artists, Playlists }

internal fun libraryViewFrom(stored: String?): LibraryView =
    LibraryView.entries.firstOrNull { it.name == stored } ?: LibraryView.Songs

/** A refresh can empty or remove a playlist, so ask on every draw rather than keep the answer. */
internal fun openPlaylist(id: String?, playlists: List<TauonPlaylist>): TauonPlaylist? =
    id?.let { wanted -> playlists.firstOrNull { it.id == wanted && it.count > 0 } }

/** What to do with a selection that outlived the composition that made it. */
internal enum class StoredSelection {
    None,

    /** Not yet judgeable: no server is loaded, or its artists or albums are still being grouped. */
    Wait,

    Open,

    /** Forget it, rather than leave it to reappear. */
    Discard,
}

/**
 * A selection is bound to the server it was made on: elsewhere its identifier could name something else.
 *
 * [origin] is the load signal as well as the identity: `LibraryModel` publishes an endpoint only once a
 * load has finished, whether from Tauon or, with no playlists, from the saved copies. An app reopened
 * from scratch has a saved selection and a null origin for a moment, and discarding then would throw away
 * a choice about to become valid again. With a non-null origin the answer is final, even with no
 * playlists: the selection must not reappear if a later refresh brings that identifier back.
 */
internal fun storedSelection(savedOrigin: String?, savedId: String?, origin: String?,
    playlists: List<TauonPlaylist>): StoredSelection = when {
    savedId == null || savedOrigin == null -> StoredSelection.None
    origin == null -> StoredSelection.Wait
    savedOrigin != origin -> StoredSelection.Discard
    openPlaylist(savedId, playlists) == null -> StoredSelection.Discard
    else -> StoredSelection.Open
}

/** Kept apart from the connection preferences that `disconnect()` clears: these outlive the server. */
@Stable
class LibrarySettings(private val prefs: SharedPreferences) {
    var view by mutableStateOf(libraryViewFrom(prefs.getString(KEY_VIEW, null)))
        private set

    fun choose(choice: LibraryView) {
        if (choice == view) return
        view = choice
        prefs.edit().putString(KEY_VIEW, choice.name).apply()
    }

    var songOrder by mutableStateOf(songOrderFrom(prefs.getString(KEY_SONG_ORDER, null)))
        private set

    fun chooseSongOrder(choice: SongOrder) {
        if (choice == songOrder) return
        songOrder = choice
        prefs.edit().putString(KEY_SONG_ORDER, choice.name).apply()
    }

    var albumOrder by mutableStateOf(albumOrderFrom(prefs.getString(KEY_ALBUM_ORDER, null)))
        private set

    fun chooseAlbumOrder(choice: AlbumOrder) {
        if (choice == albumOrder) return
        albumOrder = choice
        prefs.edit().putString(KEY_ALBUM_ORDER, choice.name).apply()
    }

    var artistOrder by mutableStateOf(artistOrderFrom(prefs.getString(KEY_ARTIST_ORDER, null)))
        private set

    fun chooseArtistOrder(choice: ArtistOrder) {
        if (choice == artistOrder) return
        artistOrder = choice
        prefs.edit().putString(KEY_ARTIST_ORDER, choice.name).apply()
    }

    /** The server [recentAlbums] were played from; another server starts the list afresh. */
    var recentOrigin by mutableStateOf(prefs.getString(KEY_RECENT_ORIGIN, null))
        private set
    /** Album keys, most recent first. */
    var recentAlbums by mutableStateOf(prefs.getString(KEY_RECENT_ALBUMS, null)
        ?.split(RECENT_SEPARATOR)?.filter { it.isNotEmpty() }.orEmpty())
        private set

    fun played(origin: String, album: String) {
        val next = playedAlbum(if (origin == recentOrigin) recentAlbums else emptyList(), album)
        if (origin == recentOrigin && next == recentAlbums) return
        recentOrigin = origin
        recentAlbums = next
        prefs.edit().putString(KEY_RECENT_ORIGIN, origin)
            .putString(KEY_RECENT_ALBUMS, next.joinToString(RECENT_SEPARATOR)).apply()
    }

    private companion object {
        const val KEY_RECENT_ORIGIN = "recentOrigin"
        const val KEY_RECENT_ALBUMS = "recentAlbums"
        // Not escaped: a key whose tags contain it reloads as fragments that name no album.
        const val RECENT_SEPARATOR = "\u001F"
        const val KEY_VIEW = "view"
        const val KEY_SONG_ORDER = "songOrder"
        const val KEY_ARTIST_ORDER = "artistOrder"
        const val KEY_ALBUM_ORDER = "albumOrder"
    }
}

@Composable
fun rememberLibrarySettings(): LibrarySettings {
    val context = LocalContext.current
    return remember(context) {
        LibrarySettings(context.getSharedPreferences("library", Context.MODE_PRIVATE))
    }
}
