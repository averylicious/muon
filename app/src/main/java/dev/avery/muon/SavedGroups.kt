package dev.avery.muon

import java.text.Collator

/**
 * Copies whose tags name one album or artist, grouped after [savedLibraryReady]. [artist] is an album's;
 * blank labels stay blank, as in [LibraryAlbum].
 */
internal data class SavedGroup(val key: String, val name: String, val artist: String, val copies: List<SavedEntry>) {
    fun albumFace() = AlbumFace(key, name, artist, copies.firstNotNullOfOrNull { it.coverUrl() })

    /** An artist's newest covers, one from each album, as [artistCoverTracks] picks them. */
    fun covers(count: Int): List<String> = savedCovers(copies.asReversed(), count)

    val playable: Boolean get() = copies.any { it.complete }
}

internal fun savedCovers(copies: List<SavedEntry>, count: Int): List<String> = copies.filter { it.coverUrl() != null }
    .distinctBy { copy -> copy.displaySong?.let(::albumKey) ?: copy.ref.handle }.take(count).mapNotNull { it.coverUrl() }

/** [groupArtists]' keys start so, and [groupAlbums]' never do. */
internal fun isArtistGroup(key: String): Boolean = key.startsWith("artist:")

internal class SavedGroups(val albums: List<SavedGroup>, val artists: List<SavedGroup>) {
    fun find(key: String?): SavedGroup? = key?.let { wanted -> albums.firstOrNull { it.key == wanted } ?: artists.firstOrNull { it.key == wanted } }
}

/**
 * Orders saved albums or artists as the live library does. The IDs in [catalog] count copies in the
 * order they were saved, so newest is the last one saved and an album saved whole keeps its order.
 */
internal fun sortSavedAlbums(catalog: SavedCatalog, order: AlbumOrder, collator: Collator = libraryCollator(),
    checkpoint: () -> Unit = {}): List<SavedGroup> =
    sortAlbums(catalog.albums, order, collator, checkpoint).map { SavedGroup(it.key, it.title, it.artist, catalog.copiesOf(it.tracks)) }

internal fun sortSavedArtists(catalog: SavedCatalog, order: ArtistOrder, collator: Collator = libraryCollator(),
    checkpoint: () -> Unit = {}): List<SavedGroup> =
    sortArtists(catalog.artists, order, collator, checkpoint).map { SavedGroup(it.key, it.name, "", catalog.copiesOf(it.tracks)) }

/** Saved songs have no playlists, and choosing another view there would lose the one used with Tauon. */
internal val OFFLINE_VIEWS = listOf(LibraryView.Songs, LibraryView.Albums, LibraryView.Artists)

internal fun offlineView(chosen: LibraryView): LibraryView = if (chosen in OFFLINE_VIEWS) chosen else LibraryView.Songs

/** [away] while Tauon can't be reached. Without the card, whose songs aren't counted, it says where these are. */
internal fun savedSubtitle(count: Int, away: Boolean, cardOut: Boolean): String =
    (if (away) "Offline · " else "") + artistSongCount(count) + if (cardOut) " on this phone" else if (away) "" else " offline"
