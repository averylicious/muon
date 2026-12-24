package dev.avery.muon

import java.text.Collator

enum class AlbumOrder(val label: String, val short: String) { Added("Recently added", "New"), Title("A–Z", "A–Z") }

/** Which albums are listed; [described] is what a screen reader hears, as the views above are named Albums too. */
enum class AlbumKind(val label: String, val described: String) {
    All("All", "All albums"), Albums("Albums", "Only albums"), Singles("Singles", "Only singles");

    fun lists(songs: Int): Boolean = when (this) { All -> true; Albums -> songs > 1; Singles -> songs <= 1 }
}

internal fun albumKindFrom(stored: String?): AlbumKind =
    AlbumKind.entries.firstOrNull { it.name == stored } ?: AlbumKind.All

internal fun albumOrderFrom(stored: String?): AlbumOrder =
    AlbumOrder.entries.firstOrNull { it.name == stored } ?: AlbumOrder.Added

internal fun albumLabel(title: String): String = title.ifBlank { "Unknown album" }

/** Recently added goes by each album's highest track ID; [sortSongs] says why that is the newest. */
internal fun sortAlbums(albums: List<LibraryAlbum>, order: AlbumOrder,
    collator: Collator = libraryCollator(), checkpoint: () -> Unit = {}): List<LibraryAlbum> = when (order) {
    AlbumOrder.Added -> {
        val keyed = albums.map { album ->
            checkpoint()
            var newest: Long? = null
            for (track in album.tracks) { checkpoint(); if (newest == null || track.id > newest) newest = track.id }
            album to (newest ?: -1L)
        }
        keyed.sortedWith(compareByDescending<Pair<LibraryAlbum, Long>> { it.second }.checked(checkpoint))
            .map { checkpoint(); it.first }
    }
    AlbumOrder.Title -> {
        val keyed = albums.map { checkpoint(); Triple(it, collator.getCollationKey(it.title.trim()), collator.getCollationKey(it.artist.trim())) }
        keyed.sortedWith(compareBy<Triple<LibraryAlbum, java.text.CollationKey, java.text.CollationKey>> { it.first.title.isBlank() }
            .thenBy { it.second }.thenBy { it.third }.thenBy { it.first.key }.checked(checkpoint)).map { checkpoint(); it.first }
    }
}

internal fun albumSummary(tracks: List<TauonTrack>): String =
    queueSummary(tracks.size, queueLength(tracks.map { it.durationMs.takeIf { d -> d > 0 } }))

/** A line each. */
internal fun albumFacts(tracks: List<TauonTrack>): List<String> = albumSummary(tracks).split(", ")

/** Those of the album's own credits that perform in the library, in credit order. */
internal fun albumArtists(album: LibraryAlbum, artists: List<LibraryArtist>?): List<LibraryArtist> {
    if (artists == null || album.artist.isBlank()) return emptyList()
    return artistKeys(album.artist).mapNotNull { key -> artists.firstOrNull { it.key == key } }
}

internal class AlbumGroups(val origin: String, val snapshot: LibrarySnapshot, val albums: List<LibraryAlbum>)

/** Null while grouping; see [currentArtists]. */
internal fun currentAlbums(groups: AlbumGroups?, origin: String?, snapshot: LibrarySnapshot): List<LibraryAlbum>? =
    groups?.takeIf { origin != null && it.origin == origin && it.snapshot == snapshot }?.albums

internal fun storedAlbum(savedOrigin: String?, savedKey: String?, origin: String?,
    albums: List<LibraryAlbum>?): StoredSelection = when {
    savedKey == null || savedOrigin == null -> StoredSelection.None
    origin == null -> StoredSelection.Wait
    savedOrigin != origin -> StoredSelection.Discard
    albums == null -> StoredSelection.Wait
    albums.none { it.key == savedKey } -> StoredSelection.Discard
    else -> StoredSelection.Open
}
