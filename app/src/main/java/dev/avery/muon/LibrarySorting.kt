package dev.avery.muon

import java.text.CollationKey
import java.text.Collator
import java.util.Locale

/** Recently added is the default because adding a song is liking it. */
enum class SongOrder(val label: String, val short: String) { Added("Recently added", "New"), Title("A–Z", "A–Z") }

enum class ArtistOrder(val label: String, val short: String) { MostSongs("Most songs", "Most"), Name("A–Z", "A–Z") }

internal fun songOrderFrom(stored: String?): SongOrder =
    SongOrder.entries.firstOrNull { it.name == stored } ?: SongOrder.Added

internal fun artistOrderFrom(stored: String?): ArtistOrder =
    ArtistOrder.entries.firstOrNull { it.name == stored } ?: ArtistOrder.MostSongs

/**
 * Case and accents do not scatter names ("élan" sits among the e's), as plain string comparison would.
 * A collator is not safe to share between threads, so each sort takes its own.
 */
internal fun libraryCollator(locale: Locale = Locale.getDefault()): Collator = Collator.getInstance(locale)

/**
 * Recently added relies on Tauon numbering tracks from a running counter as they join its library (seen
 * in `t_jellyfin.py`), so a higher ID is a newer addition; a full rescan in Tauon renumbers in scan order.
 * A–Z ties break on that ID, newest first, so the order is the same every time.
 */
internal fun sortSongs(tracks: List<TauonTrack>, order: SongOrder,
    collator: Collator = libraryCollator(), checkpoint: () -> Unit = {}): List<TauonTrack> = when (order) {
    SongOrder.Added -> tracks.sortedWith(compareByDescending<TauonTrack> { it.id }.checked(checkpoint))
    SongOrder.Title -> tracks.map { checkpoint(); SortKey(it, it.title, it.artist, collator) }
        .sortedWith(byName<TauonTrack>().thenByDescending { it.item.id }.checked(checkpoint))
        .map { checkpoint(); it.item }
}

/** The unknown artist, a blank name, goes last in either order: it is not somebody to look for. */
internal fun sortArtists(artists: List<LibraryArtist>, order: ArtistOrder,
    collator: Collator = libraryCollator(), checkpoint: () -> Unit = {}): List<LibraryArtist> {
    val keyed = artists.map { checkpoint(); SortKey(it, it.name, "", collator) }
    val comparator: Comparator<SortKey<LibraryArtist>> = when (order) {
        ArtistOrder.MostSongs -> compareBy<SortKey<LibraryArtist>> { it.blank }
            .thenByDescending { it.item.tracks.size }.then(byName<LibraryArtist>())
        ArtistOrder.Name -> byName<LibraryArtist>()
    }
    return keyed.sortedWith(comparator.thenBy { it.item.key }.checked(checkpoint)).map { checkpoint(); it.item }
}

/**
 * [checkpoint] may throw to abandon a superseded sort; a check only before the sort would leave the whole
 * sort of a large library to run.
 */
internal fun <T> Comparator<T>.checked(checkpoint: () -> Unit): Comparator<T> =
    Comparator { a, b -> checkpoint(); compare(a, b) }

private class SortKey<T>(val item: T, name: String, second: String, collator: Collator) {
    val blank = name.isBlank()
    val name: CollationKey = collator.getCollationKey(name.trim())
    val second: CollationKey = collator.getCollationKey(second.trim())
}

private fun <T> byName(): Comparator<SortKey<T>> =
    compareBy<SortKey<T>> { it.blank }.thenBy { it.name }.thenBy { it.second }
