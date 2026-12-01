package dev.avery.muon

/** [failed] counts playlists not fetched this time, including those kept from an earlier load. */
internal data class LibraryLoad(val playlists: List<TauonPlaylist>, val tracks: Map<String, List<TauonTrack>>,
    val failed: Int)

/**
 * [previous] must be the same server's last library: a playlist that failed keeps its songs from it, so
 * a refresh never loses what was already on screen. One with nothing to keep is left out, rather than
 * shown as empty.
 */
internal fun combineLoad(lists: List<TauonPlaylist>, loaded: Map<String, List<TauonTrack>>,
    previous: Map<String, List<TauonTrack>>?): LibraryLoad {
    val tracks = linkedMapOf<String, List<TauonTrack>>()
    var failed = 0
    lists.forEach { list ->
        val songs = loaded[list.id] ?: previous?.get(list.id).also { failed++ }
        if (songs != null) tracks[list.id] = songs
    }
    return LibraryLoad(lists.filter { it.id in tracks }, tracks, failed)
}

internal fun partialLoadMessage(failed: Int, total: Int): String =
    "$failed of $total ${if (total == 1) "playlist" else "playlists"} didn't load. Retry to try again."

/**
 * The first occurrence in [order] wins. Pass it explicitly for a state map, whose own order can be stale
 * ([LibraryModel.allTracks]). Sequences avoid an intermediate list of every playlist occurrence.
 */
internal fun libraryTracks(byPlaylist: Map<String, List<TauonTrack>>,
    order: Iterable<String> = byPlaylist.keys): List<TauonTrack> =
    order.asSequence().flatMap { byPlaylist[it].orEmpty().asSequence() }.distinctBy { it.id }.toList()
