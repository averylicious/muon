package dev.avery.muon

import android.content.Context
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import java.io.File
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** How many of the live library's [total] songs are on this device, by the copy that is listed for each. */
internal data class LibraryShare(val downloads: Int, val played: Int, val total: Int) {
    val saved: Int get() = downloads + played
}

/** Null without a library to compare with. Songs Tauon can't play can't be saved, so they don't count. */
internal fun libraryShare(items: List<SavedEntry>, library: List<TauonTrack>, origin: String): LibraryShare? {
    val songs = library.filter { it.playable }
    if (songs.isEmpty()) return null
    val kept = HashMap<SavedSongKey, SavedSource>()
    for (item in items) if (item.complete) item.songKey()?.let { kept[it] = item.ref.source }
    val sources = songs.mapNotNull { kept[SavedSongKey.of(origin, it)] }
    val downloads = sources.count { it == SavedSource.Download }
    return LibraryShare(downloads, sources.size - downloads, songs.size)
}

/** [saved] counts every complete copy listed, also one whose song has left the library. */
internal fun savedHeadline(share: LibraryShare?, saved: Int): String = when {
    saved == 0 -> "No songs saved yet"
    share == null -> "$saved ${if (saved == 1) "song" else "songs"} saved"
    share.saved == share.total && share.total > 1 -> "All ${share.total} songs saved"
    else -> "${share.saved} of ${share.total} ${if (share.total == 1) "song" else "songs"} saved"
}

/** What Muon keeps, in bytes. [played] has its own covers and lyrics in it, as its limit counts them. */
internal data class StorageUse(val downloads: Long, val played: Long, val extras: Long, val card: Long) {
    val total: Long get() = downloads + played + extras
    /** Only downloads go to the card; everything else stays here. */
    val phone: Long get() = total - card
}

/** Downloads' covers and lyrics, and what is cached of both for live songs. Reads folders: off the main thread. */
internal fun coverAndLyricsBytes(context: Context): Long =
    listOf(File(context.filesDir, "downloads-art"), File(context.filesDir, "downloads-lyrics"),
        File(context.cacheDir, "artwork"), File(context.cacheDir, "synced-lyrics"))
        .sumOf { folder -> folder.walk().filter { it.isFile }.sumOf { it.length() } }

/** A part's share of a bar: its true share, but never less than a visible sliver. */
internal fun storageShare(part: Long, total: Long): Float =
    if (part <= 0 || total <= 0) 0f else maxOf(part.toFloat() / total, 0.015f).coerceAtMost(1f)

/** [library] is null while the live library isn't there to compare with; [cardFree] is null without a card. */
@Composable
internal fun StorageBreakdown(saved: SavedLibraryState, library: List<TauonTrack>?, origin: String?, played: Long,
    phoneFree: Long, cardFree: Long?, context: Context) {
    val ready = saved as? SavedLibraryState.Ready
    val share by produceState<LibraryShare?>(null, ready, library, origin) {
        value = if (ready == null || library == null || origin == null) null
            else withContext(Dispatchers.Default) { libraryShare(ready.items, library, origin) }
    }
    val extras by produceState<Long?>(null, ready) {
        if (ready != null) value = withContext(Dispatchers.IO) { runCatching { coverAndLyricsBytes(context) }.getOrDefault(0L) }
    }
    Surface(shape = RoundedCornerShape(20.dp), color = rowGround(), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 18.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            val other = extras
            if (ready == null || other == null) {
                Text(if (saved is SavedLibraryState.Failed) "Totals unavailable" else "Loading totals…",
                    style = MaterialTheme.typography.titleLarge)
                return@Column
            }
            val use = StorageUse(ready.downloadBytes, played, other, ready.cardBytes)
            val whole = share?.let { it.saved == it.total } == true
            Row(Modifier.fillMaxWidth().heightIn(min = 28.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(savedHeadline(share, ready.completeCount), style = MaterialTheme.typography.titleLarge,
                    modifier = Modifier.weight(1f))
                if (whole) Surface(shape = CircleShape, color = MaterialTheme.colorScheme.primary, modifier = Modifier.size(28.dp)) {
                    Box(contentAlignment = Alignment.Center) { MuonIcon("check", Modifier.size(18.dp)) }
                }
            }
            share?.let { LibraryBar(it) }
            Column(Modifier.padding(top = 4.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AmountRow("Downloads", formatBytes(use.downloads), songs = ready.completeCount - ready.playedCount) {
                    Mark(CircleShape, MaterialTheme.colorScheme.primary, MaterialTheme.colorScheme.primary)
                }
                AmountRow("Played songs", formatBytes(use.played), songs = ready.playedCount) {
                    Mark(CircleShape, MaterialTheme.colorScheme.secondaryContainer, MaterialTheme.colorScheme.primary)
                }
                AmountRow("Covers and lyrics", formatBytes(use.extras)) {
                    Mark(RoundedCornerShape(3.dp), Color.Transparent, MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 2.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                AmountRow("Muon uses", formatBytes(use.total), strong = true)
                if (cardFree != null) AmountRow("SD card", formatBytes(use.card), free = cardFree) { PlaceIcon("sd-card") }
                // Without a card this would only repeat the total.
                AmountRow("This phone", formatBytes(use.phone).takeIf { cardFree != null }, free = phoneFree) { PlaceIcon("phone") }
            }
        }
    }
}

// Told apart by fill and outline, not by color. The headline already says what it shows.
@Composable
private fun LibraryBar(share: LibraryShare) {
    val colors = MaterialTheme.colorScheme
    val downloads by animateFloatAsState(storageShare(share.downloads.toLong(), share.total.toLong()), motionSpatialFull(), label = "downloads")
    val played by animateFloatAsState(storageShare(share.played.toLong(), share.total.toLong()), motionSpatialFull(), label = "played songs")
    val rest = 1f - downloads - played
    val shape = RoundedCornerShape(8.dp)
    Row(Modifier.fillMaxWidth().padding(vertical = 4.dp).height(16.dp).clearAndSetSemantics {},
        horizontalArrangement = Arrangement.spacedBy(3.dp)) {
        if (downloads > 0f) Box(Modifier.fillMaxHeight().weight(downloads).background(colors.primary, shape))
        if (played > 0f) Box(Modifier.fillMaxHeight().weight(played).background(colors.secondaryContainer, shape)
            .border(2.dp, colors.primary, shape))
        if (rest > 0.001f) Box(Modifier.fillMaxHeight().weight(rest).background(colors.surfaceVariant, shape))
    }
}

@Composable
private fun Mark(shape: Shape, fill: Color, line: Color) =
    Box(Modifier.size(12.dp).background(fill, shape).border(2.dp, line, shape))

@Composable
private fun PlaceIcon(kind: String) =
    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurfaceVariant) {
        MuonIcon(kind, Modifier.size(18.dp))
    }

@Composable
private fun AmountRow(name: String, amount: String?, songs: Int = 0, free: Long? = null, strong: Boolean = false,
    mark: (@Composable () -> Unit)? = null) {
    val quiet = SpanStyle(color = MaterialTheme.colorScheme.onSurfaceVariant)
    val bold = SpanStyle(fontWeight = FontWeight.SemiBold)
    Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
        if (mark != null) Box(Modifier.width(26.dp), contentAlignment = Alignment.CenterStart) { mark() }
        Text(buildAnnotatedString {
            if (strong) withStyle(bold) { append(name) } else append(name)
            if (songs > 0) withStyle(quiet) { append(" · $songs ${if (songs == 1) "song" else "songs"}") }
        }, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f).padding(end = 8.dp))
        Text(buildAnnotatedString {
            if (amount != null) withStyle(bold) { append(amount) }
            if (free != null) withStyle(quiet) { append((if (amount != null) " · " else "") + "${formatBytes(free)} free") }
        }, style = MaterialTheme.typography.bodyMedium)
    }
}
