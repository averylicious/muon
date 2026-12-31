package dev.avery.muon

import androidx.compose.ui.graphics.Color
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

private const val SAVE_PROGRESS_POLL_MS = 1_000L

/** Polls only while something may be saving, and only while the caller is on screen. */
@Composable
internal fun rememberSavedProgress(items: List<SavedEntry>): Map<String, ActiveDownloadProgress> {
    val saving = items.any { it.mightBeSaving }
    var progress by remember { mutableStateOf<Map<String, ActiveDownloadProgress>>(emptyMap()) }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(saving, lifecycle) {
        if (!saving) { progress = emptyMap(); return@LaunchedEffect }
        pollSavedProgressWhileStarted(lifecycle, { OfflineStore.activeDownloadProgress() }) { progress = it }
    }
    return progress
}

internal suspend fun pollSavedProgressWhileStarted(
    lifecycle: Lifecycle,
    sample: () -> Map<String, ActiveDownloadProgress>,
    onProgress: (Map<String, ActiveDownloadProgress>) -> Unit,
) {
    lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
        while (true) {
            onProgress(sample())
            delay(SAVE_PROGRESS_POLL_MS)
        }
    }
}

/** What stands in the way of some copies, above them. */
internal fun LazyListScope.savedNotices(library: SavedLibraryState, cardUnavailable: Boolean, items: List<SavedEntry>,
    actions: SavedActions, refresh: () -> Unit) {
    if (cardUnavailable) item(key = "card") {
        Notice("sd-card", "SD card isn't connected", "Downloads on it are hidden until you put it back.",
            Modifier.swapOwn().padding(horizontal = 16.dp, vertical = 4.dp))
    }
    if (library is SavedLibraryState.Failed) item(key = "error") {
        ErrorCard(library.message, "Retry", retry = refresh)
    }
    val retryable = items.filter { it.canRetry }
    val banner = retryBannerText(retryable) ?: return
    item(key = "retry-all") {
        RetryAllNotice(banner, actions.retryBlocker()) { actions.retry(retryable) }
    }
}

/** A copy's details, and the question its Delete asks. [readable] is false when the list could not be read, so nothing is deleted. */
@Composable
internal fun SavedCopySheets(details: SavedEntry?, rise: MenuRise, ready: Boolean, readable: Boolean,
    progress: Map<String, ActiveDownloadProgress>, retryBlocker: () -> String?, places: (SavedEntry) -> List<SongPlace>, dismiss: () -> Unit,
    play: (SavedEntry) -> Unit, remove: (SavedEntry) -> Unit, retry: (SavedEntry) -> Unit) {
    var confirm by remember { mutableStateOf<SavedEntry?>(null) }
    details?.let { entry ->
        val blocked = retryBlocker()
        val actions = listOfNotNull(
            if (ready && entry.complete) MenuAction("play", "Play", entry.displaySong?.durationMs?.takeIf { it > 0 }?.let(::formatTime), leads = true) { play(entry) } else null,
            if (entry.canRetry && blocked == null) MenuAction("refresh", "Retry download") { retry(entry) } else null,
            if (readable) MenuAction("delete", if (entry.ref.source == SavedSource.Played) "Delete cached copy" else "Delete download", "Frees ${songSize(entry.bytes)}") { confirm = entry } else null)
        SongSheet(entry.title(), entry.artistLine(), entry.coverUrl(), entry.displaySong?.coverSeed() ?: entry.ref.handle.hashCode(),
            rise, dismiss, actions, remember(entry) { places(entry) }, about = { Kept(entry) },
            alert = entry.saveTrouble(progress[entry.ref.requestId])?.let { what ->
                { Notice("info", what, if (!entry.canRetry) null else blocked ?: if (entry.complete) "The cached copy still plays" else "Retry starts over from Tauon") }
            })
    }
    confirm?.let { entry ->
        val played = entry.ref.source == SavedSource.Played
        val where = if (entry.ref.shelf == SavedShelf.Card) "the SD card" else "this phone"
        MuonDialog("delete", if (played) "Delete cached copy?" else "Delete download?",
            "Deletes “${entry.title()}” from $where. Your Tauon library isn't changed.", close = { confirm = null },
            confirm = "Delete", onConfirm = { confirm = null; remove(entry) }, other = "Cancel")
    }
}

@Composable
internal fun SavedNoMatch(clear: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("No matching songs", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = clear, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.TextButtonContentPadding) { Text("Show all") }
    }
}

/** One decimal, as in "9.4 MB", since most songs are a few megabytes. */
internal fun songSize(bytes: Long): String = when {
    bytes >= 100_000_000 -> formatBytes(bytes)
    bytes >= 1_000_000 -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1e6)
    else -> formatBytes(bytes)
}

/**
 * The ⋮ and a long press open the same details sheet; a tap plays, or opens the sheet for a copy that
 * can't play yet. The mark by the length says whether it is a download or a cached copy.
 */
@Composable
internal fun SavedRow(entry: SavedEntry, current: Boolean, playing: Boolean, ready: Boolean, place: GroupPlace, beside: Int,
    progress: ActiveDownloadProgress?, retryBlocked: String?, retry: (() -> Unit)?,
    open: () -> Unit, play: () -> Unit, modifier: Modifier = Modifier) {
    val title = entry.title()
    val artist = entry.artistLine()
    val album = entry.displaySong?.album.orEmpty()
    val trouble = entry.saveTrouble(progress)
    val kept = entry.ref.source == SavedSource.Download
    val canRetry = retry != null && retryBlocked == null
    val duration = entry.displaySong?.durationMs?.takeIf { it > 0 }
    val playable = ready && entry.complete
    val tap = if (playable) play else open
    // One accessibility node per row, as in TrackRow.
    val heard = modifier.then(if (place.startsGroup) Modifier else Modifier.padding(top = GROUP_GAP)).clearAndSetSemantics {
        contentDescription = listOfNotNull(title, artist, album.trim().ifBlank { null }, duration?.let(::formatTime),
            if (kept) "Download" else "Cached").joinToString(", ")
        entry.statusText(if (current) playing else null, progress)?.let { stateDescription = it }
        onClick(if (playable) "Play" else "More options") { tap(); true }
        onLongClick("More options") { open(); true }
        // The row is one node, so its Retry button is reached as an action.
        if (canRetry) customActions = listOf(CustomAccessibilityAction("Retry download") { retry?.invoke(); true })
    }
    SongRowFrame(title, artist, LocalSongLook.current.takeIf { it != SongLook.Today } ?: SongLook.Blend, current, playing, enabled = true, place, beside, heard, open, tap,
        cover = { SavedCover(entry, saving = !current && entry.savingNow(progress), progress) },
        beforeMenu = {
            if (retry != null) FilledTonalIconButton(onClick = retry, shapes = IconButtonDefaults.shapes(), enabled = canRetry, modifier = Modifier.padding(start = 8.dp).size(40.dp)
                .semantics { contentDescription = "Retry download" }) { MuonIcon("refresh", Modifier.size(20.dp)) }
        }) { soft ->
        Text(trouble ?: trackSubtitle(artist, album, playable = true), color = soft, style = MaterialTheme.typography.bodyMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = Modifier.weight(1f).padding(end = if (retry == null) 12.dp else 0.dp))
        // Retry takes their place.
        if (retry == null) {
            if (trouble == null) CompositionLocalProvider(LocalContentColor provides soft) { MuonIcon(if (kept) "download" else "history", Modifier.padding(end = 4.dp).size(15.dp)) }
            if (duration != null) SongLength(duration, soft)
        }
    }
}

@Composable
private fun SavedCover(entry: SavedEntry, saving: Boolean, progress: ActiveDownloadProgress?) {
    val cover = entry.coverUrl()
    val seed = entry.displaySong?.coverSeed() ?: entry.ref.handle.hashCode()
    if (cover != null) Artwork(cover, Modifier.fillMaxSize(), seed) else CoverPlaceholder(Modifier.fillMaxSize(), seed)
    if (saving) Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)), contentAlignment = Alignment.Center) { SavingRing(progress) }
}

// 36 dp keeps the default wave at seven even bumps; a known length shows how far, an unknown one spins.
@Composable
private fun SavingRing(progress: ActiveDownloadProgress?) {
    val track = Color.White.copy(alpha = 0.28f)
    val percent = progress?.percentDownloaded ?: -1f
    if (percent >= 0f) {
        val shown by animateFloatAsState((percent / 100f).coerceIn(0f, 1f), WavyProgressIndicatorDefaults.ProgressAnimationSpec,
            label = "save progress")
        CircularWavyProgressIndicator(progress = { shown }, modifier = Modifier.size(36.dp), color = Color.White, trackColor = track)
    } else CircularWavyProgressIndicator(Modifier.size(36.dp), color = Color.White, trackColor = track)
}

// How it is kept, where, and what it takes.
@Composable
private fun Kept(entry: SavedEntry) {
    val played = entry.ref.source == SavedSource.Played
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 4.dp)) {
        MuonIcon(if (played) "history" else "download", Modifier.size(16.dp))
        Text(listOf(if (played) "Cached" else "Download", if (entry.ref.shelf == SavedShelf.Card) "SD card" else "Phone", songSize(entry.bytes)).joinToString(" · "),
            style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 6.dp))
    }
}

@Composable
private fun RetryAllNotice(text: String, blocker: String?, retryAll: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(16.dp), color = colors.surfaceContainerHighest,
        modifier = Modifier.swapOwn().fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(Modifier.padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 8.dp)) {
            MuonIcon("refresh", Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(text, style = MaterialTheme.typography.bodyMedium)
                Text(blocker ?: "Starts each download over from Tauon.", style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                FilledTonalButton(onClick = retryAll, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.ContentPadding, enabled = blocker == null, modifier = Modifier.padding(top = 8.dp)) {
                    Text("Retry all")
                }
            }
        }
    }
}

@Composable
internal fun Notice(icon: String, title: String, body: String?, modifier: Modifier = Modifier.padding(horizontal = 16.dp, vertical = 4.dp)) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(16.dp), color = colors.surfaceContainerHighest,
        modifier = modifier.fillMaxWidth()) {
        Row(Modifier.padding(14.dp)) {
            MuonIcon(icon, Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall)
                if (body != null) Text(body, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        }
    }
}

// With Tauon away, nothing new can be saved, so it says where copies come from instead of how to save one.
@Composable
internal fun SavedEmpty(busy: Boolean, failed: Boolean, away: Boolean) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.swapOwn().fillMaxWidth().padding(vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (busy) { Text("Loading…", style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant); return@Column }
        if (failed) { Text("Couldn't load offline songs.", style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant); return@Column }
        EmptyScreen("download", "No offline songs yet",
            below = if (away) "Songs you download or play while connected to Tauon appear here" else "Long-press a song to download it")
    }
}
