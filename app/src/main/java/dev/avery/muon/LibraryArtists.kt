package dev.avery.muon

/**
 * No word is treated specially: "The Weeknd" is `TW`. Words split on the same whitespace as
 * [String.isBlank], so exactly the blank names give nothing. Each initial stays one code point: the
 * uppercase mapping is the simple, locale-independent one, so `ß` does not become `SS`.
 */
internal fun artistInitials(name: String): String = buildString {
    var words = 0
    var inWord = false
    var i = 0
    while (i < name.length && words < 2) {
        val point = name.codePointAt(i)
        val space = Character.isWhitespace(point) || Character.isSpaceChar(point)
        if (!space && !inWord) { appendCodePoint(Character.toUpperCase(point)); words++ }
        inWord = !space
        i += Character.charCount(point)
    }
}

internal fun artistLabel(name: String): String = name.ifBlank { "Unknown artist" }

internal fun artistSongCount(count: Int): String = "$count ${if (count == 1) "song" else "songs"}"

/** Primary, secondary or tertiary container. Pass the grouping key, which is stable across refreshes. */
internal fun artistTone(key: String): Int = Math.floorMod(key.hashCode(), 3)

/**
 * Compared by identity: this is both the key that restarts grouping and the test for whether finished
 * groups still apply, so the two can never disagree. Comparing contents would also cost a pass over the
 * whole library on every composition.
 */
internal class LibrarySnapshot(val tracks: List<TauonTrack>) {
    override fun equals(other: Any?): Boolean = other is LibrarySnapshot && other.tracks === tracks
    override fun hashCode(): Int = System.identityHashCode(tracks)
}

internal class ArtistGroups(val origin: String, val snapshot: LibrarySnapshot, val artists: List<LibraryArtist>)

/**
 * Null while still grouping. After a refresh, a disconnect or a server change, nothing from the
 * previous library is offered, even for the moment before the new grouping finishes.
 */
internal fun currentArtists(groups: ArtistGroups?, origin: String?, snapshot: LibrarySnapshot): List<LibraryArtist>? =
    groups?.takeIf { origin != null && it.origin == origin && it.snapshot == snapshot }?.artists

/** [storedSelection]'s terms; null [artists] are still being grouped. */
internal fun storedArtist(savedOrigin: String?, savedKey: String?, origin: String?,
    artists: List<LibraryArtist>?): StoredSelection = when {
    savedKey == null || savedOrigin == null -> StoredSelection.None
    origin == null -> StoredSelection.Wait
    savedOrigin != origin -> StoredSelection.Discard
    artists == null -> StoredSelection.Wait
    artists.none { it.key == savedKey } -> StoredSelection.Discard
    else -> StoredSelection.Open
}

/**
 * A selection still waiting keeps its page rather than dropping back to the list: Back stays able to
 * close it, so it cannot reappear by itself once the grouping arrives.
 */
internal fun artistPageShown(selection: StoredSelection, connected: Boolean): Boolean =
    connected && (selection == StoredSelection.Open || selection == StoredSelection.Wait)

/** Includes compilations and other artists' albums they guest on. */
internal fun artistAlbums(artist: LibraryArtist, albums: List<LibraryAlbum>): List<LibraryAlbum> {
    val ids = artist.tracks.mapTo(HashSet()) { it.id }
    return sortAlbums(albums.filter { album -> album.tracks.any { it.id in ids } }, AlbumOrder.Added)
}

/**
 * Songs with no album tag share one group per album artist, so a run of untagged singles gives one
 * cover, not several.
 */
internal fun artistCoverTracks(artist: LibraryArtist, count: Int): List<TauonTrack> {
    if (count <= 0 || artist.tracks.isEmpty()) return emptyList()
    if (count == 1) return listOf(artist.tracks.maxBy { it.id })
    return playlistCoverTracks(artist.tracks.sortedByDescending { it.id }, count)
}

internal fun playlistCoverTracks(tracks: List<TauonTrack>, count: Int): List<TauonTrack> {
    if (count <= 0 || tracks.isEmpty()) return emptyList()
    val seen = HashSet<String>(count * 2)
    val picked = ArrayList<TauonTrack>(count)
    for (track in tracks) {
        if (seen.add(trackAlbumKey(track))) {
            picked += track
            if (picked.size == count) break
        }
    }
    return picked
}

/** For Search's header; what is not grouped yet is left out. */
internal fun libraryCounts(songs: Int, albums: Int?, artists: Int?): String? = if (songs == 0) null else listOfNotNull(artistSongCount(songs),
    albums?.let { "$it ${if (it == 1) "album" else "albums"}" }, artists?.let { "$it ${if (it == 1) "artist" else "artists"}" }).joinToString(", ")

internal fun artistSummary(albums: Int, songs: Int): String {
    val count = "$songs ${if (songs == 1) "song" else "songs"}"
    return if (albums <= 0) count else "$albums ${if (albums == 1) "album" else "albums"}, $count"
}
