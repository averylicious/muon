package dev.avery.muon

internal const val SEARCH_DEBOUNCE_MS = 120L

/** What the Remixes shortcut searches for. */
internal const val REMIXES = "remix"

/** Scans the whole library: call off the main thread and keep it allocation-light. */
internal fun searchTracks(tracks: List<TauonTrack>, query: String, checkpoint: () -> Unit = {}): List<TauonTrack> {
    val needle = query.trim()
    if (needle.isEmpty()) return emptyList()
    return tracks.filter {
        checkpoint()
        it.title.contains(needle, ignoreCase = true) ||
            it.artist.contains(needle, ignoreCase = true) ||
            it.album.contains(needle, ignoreCase = true)
    }
}

/** [completed] is the query that actually finished, not the one being typed. */
internal fun searchEmpty(query: String, searching: Boolean, completed: String): Empty = when {
    query.isBlank() -> Empty("Your library, one search away.")
    searching || completed.isBlank() -> Empty("Searching…")
    else -> Empty("Nothing matches \u201c$completed\u201d", "search")
}

/** The songs below already hold the rest. */
internal const val SEARCH_ARTIST_LIMIT = 4

internal const val SEARCH_ALBUM_LIMIT = 12

internal fun searchArtists(artists: List<LibraryArtist>, query: String, limit: Int = SEARCH_ARTIST_LIMIT,
    checkpoint: () -> Unit = {}): List<LibraryArtist> {
    val needle = query.trim()
    if (needle.isEmpty()) return emptyList()
    return artists.filter { checkpoint(); it.name.contains(needle, ignoreCase = true) }
        .sortedWith(compareBy<LibraryArtist> { !it.name.trim().startsWith(needle, ignoreCase = true) }
            .thenByDescending { it.tracks.size }.checked(checkpoint))
        .take(limit)
}

internal fun searchAlbums(albums: List<LibraryAlbum>, query: String, limit: Int = SEARCH_ALBUM_LIMIT,
    checkpoint: () -> Unit = {}): List<LibraryAlbum> {
    val needle = query.trim()
    if (needle.isEmpty()) return emptyList()
    return albums.filter { checkpoint(); it.title.contains(needle, ignoreCase = true) || it.artist.contains(needle, ignoreCase = true) }
        .sortedWith(compareBy<LibraryAlbum> { !it.title.trim().startsWith(needle, ignoreCase = true) }.checked(checkpoint))
        .take(limit)
}
