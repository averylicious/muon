package dev.avery.muon

import java.text.Collator

/**
 * Copies whose tags name one album or artist. A way to browse, never identity: two copies of what looks like
 * one song stay two, as in [SavedEntry]. [artist] is an album's; blank labels stay blank, as in [LibraryAlbum].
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
 * Groups and orders as the live library does. The IDs here only count the copies in the order they were
 * saved, so the live rules' newest is the last one saved, and an album saved whole keeps its own order.
 */
internal fun groupSaved(items: List<SavedEntry>, albumOrder: AlbumOrder, artistOrder: ArtistOrder,
    collator: Collator = libraryCollator(), checkpoint: () -> Unit = {}): SavedGroups {
    val saved = items.sortedBy { checkpoint(); it.addedMs }
    val tracks = saved.mapIndexed { index, entry ->
        checkpoint()
        entry.displaySong?.copy(id = index.toLong())
            ?: TauonTrack(index.toLong(), entry.title(), "", "", 0, playable = entry.complete, hasLyrics = false)
    }
    fun copies(of: List<TauonTrack>) = of.map { saved[it.id.toInt()] }
    return SavedGroups(
        sortAlbums(groupAlbums(tracks, checkpoint), albumOrder, collator, checkpoint)
            .map { SavedGroup(it.key, it.title, it.artist, copies(it.tracks)) },
        sortArtists(groupArtists(tracks, checkpoint), artistOrder, collator, checkpoint)
            .map { SavedGroup(it.key, it.name, "", copies(it.tracks)) })
}

/** Offline has no playlists, and choosing another view there would lose the one used with Tauon. */
internal val OFFLINE_VIEWS = listOf(LibraryView.Songs, LibraryView.Albums, LibraryView.Artists)

internal fun offlineView(chosen: LibraryView): LibraryView = if (chosen in OFFLINE_VIEWS) chosen else LibraryView.Songs

internal fun offlineSubtitle(count: Int, onCard: Boolean): String {
    val songs = artistSongCount(count)
    return if (onCard) "Offline · $songs saved" else "Offline · $songs on this phone"
}
