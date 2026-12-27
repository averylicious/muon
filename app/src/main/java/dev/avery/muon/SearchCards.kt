package dev.avery.muon

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The one result a search most likely meant. */
internal sealed interface SearchMatch {
    data class Artist(val artist: LibraryArtist) : SearchMatch
    data class Album(val album: LibraryAlbum) : SearchMatch
    data class Song(val track: TauonTrack) : SearchMatch
}

/** 4 for the same words, 3 for a start in whole words, 2 for any start, 1 for the start of a later word, else 0. */
internal fun searchCloseness(name: String, query: String): Int {
    val text = name.trim()
    val needle = query.trim()
    if (needle.isEmpty() || !text.contains(needle, ignoreCase = true)) return 0
    if (text.length == needle.length) return 4
    if (text.startsWith(needle, ignoreCase = true)) return if (text[needle.length].isLetterOrDigit()) 2 else 3
    var at = text.indexOf(needle, ignoreCase = true)
    while (at > 0) {
        if (!text[at - 1].isLetterOrDigit()) return 1
        at = text.indexOf(needle, at + 1, ignoreCase = true)
    }
    return 0
}

/**
 * Null when nothing matches at the start of a word. Of equally close ones an artist comes first, then an album;
 * but an album of one song gives way to the song, which it usually shares its name with.
 */
internal fun bestMatch(query: String, artists: List<LibraryArtist>, albums: List<LibraryAlbum>, tracks: List<TauonTrack>): SearchMatch? {
    val artist = artists.maxByOrNull { searchCloseness(it.name, query) }
    val album = albums.closest(query) { it.title }
    val song = tracks.closest(query) { it.title }
    val ranked = listOfNotNull(
        artist?.let { SearchMatch.Artist(it) to searchCloseness(it.name, query) },
        album?.takeIf { it.tracks.size > 1 }?.let { SearchMatch.Album(it) to searchCloseness(it.title, query) },
        song?.let { SearchMatch.Song(it) to searchCloseness(it.title, query) },
        album?.takeIf { it.tracks.size <= 1 }?.let { SearchMatch.Album(it) to searchCloseness(it.title, query) },
    )
    return ranked.maxByOrNull { it.second }?.takeIf { it.second > 0 }?.first
}

// A match at a later word leads only when it is the only one: "remix" is in a great many titles.
private inline fun <T> List<T>.closest(query: String, title: (T) -> String): T? {
    val near = map { it to searchCloseness(title(it), query) }
    val best = near.maxByOrNull { it.second } ?: return null
    return best.first.takeIf { best.second > 1 || near.count { it.second == 1 } == 1 }
}

/** In its cover's colours, with the cover running off the end. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BestMatchCard(match: SearchMatch, pictures: CoverSource?, canPlay: Boolean, play: () -> Unit, open: () -> Unit) {
    val (title, kind, key) = when (match) {
        is SearchMatch.Artist -> Triple(artistLabel(match.artist.name), "Artist · ${artistSongCount(match.artist.tracks.size)}", match.artist.key)
        is SearchMatch.Album -> Triple(albumLabel(match.album.title), "Album · ${artistLabel(displayCredits(match.album.artist))}", match.album.key)
        is SearchMatch.Song -> Triple(match.track.title.ifBlank { "Untitled" }, "Song · ${artistLabel(displayCredits(match.track.artist))}", match.track.album)
    }
    val cover = when (match) {
        is SearchMatch.Artist -> artistCoverTracks(match.artist, 1).firstOrNull()
        is SearchMatch.Album -> match.album.tracks.firstOrNull()
        is SearchMatch.Song -> match.track
    }?.let { pictures?.cover(it) }
    val opens = when (match) {
        is SearchMatch.Artist -> "Open artist"
        is SearchMatch.Album -> "Open album"
        is SearchMatch.Song -> "Play"
    }
    CoverTheme(cover) {
        val colors = MaterialTheme.colorScheme
        val mask = rememberArtistMasks(128.dp).ofArtist(key)
        Surface(onClick = open, shape = RoundedCornerShape(30.dp), color = colors.primaryContainer, contentColor = colors.onPrimaryContainer,
            modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp).semantics { onClick(label = opens) { open(); true } }) {
            Box(Modifier.heightIn(min = 92.dp)) {
                Artwork(cover, Modifier.align(Alignment.CenterEnd).requiredSize(128.dp).offset(x = 22.dp).clearAndSetSemantics {}, mask = mask)
                Row(Modifier.fillMaxWidth().align(Alignment.CenterStart).padding(start = 18.dp, end = 116.dp, top = 12.dp, bottom = 12.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(title, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(kind, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                    FilledIconButton(onClick = play, enabled = canPlay, shape = MaterialShapes.Cookie9Sided.toShape(),
                        modifier = Modifier.size(48.dp).semantics { contentDescription = "Play $title" }) { MuonIcon("play", Modifier.size(20.dp)) }
                }
            }
        }
    }
}

internal class SearchShortcut(val title: String, val detail: String, val covers: List<String>, val go: () -> Unit)

@Composable
internal fun SearchShortcuts(shortcuts: List<SearchShortcut>) {
    val masks = rememberArtistMasks(58.dp)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(horizontal = 12.dp)) {
        val columns = playlistColumns(maxWidth.value, LocalDensity.current.fontScale)
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            shortcuts.chunked(columns).forEach { row ->
                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    row.forEach { ShortcutCard(it, masks, Modifier.weight(1f)) }
                    if (row.size < columns) Spacer(Modifier.weight((columns - row.size).toFloat()))
                }
            }
        }
    }
}

@Composable
private fun ShortcutCard(shortcut: SearchShortcut, masks: List<ShapeMask>, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(onClick = shortcut.go, shape = RoundedCornerShape(28.dp), color = colors.surfaceContainerHigh, modifier = modifier) {
        Box(Modifier.heightIn(min = 118.dp)) {
            // From the front one, at the end, backwards.
            Box(Modifier.align(Alignment.BottomEnd).padding(end = 8.dp).offset(y = 8.dp).clearAndSetSemantics {}) {
                shortcut.covers.take(3).forEachIndexed { i, cover ->
                    Artwork(cover, Modifier.align(Alignment.BottomEnd).padding(end = 36.dp * i).size(58.dp), mask = masks.ofArtist(cover))
                }
            }
            Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 62.dp)) {
                Text(shortcut.title, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(shortcut.detail, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}
