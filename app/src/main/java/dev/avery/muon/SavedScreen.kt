package dev.avery.muon

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.togetherWith
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.Color
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * Every copy plays only from here, with no network: Muon can't tell whether a copy is still the song
 * Tauon has under the number it was saved from. Each is its own row, however many share a song's
 * details. Downloads and the played-song cache are shown apart, on the page shown only (see
 * [savedPageSections]); the catalog's own order and paging are unchanged, so playing a row still
 * queues in that order.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SavedCopies(entries: List<SavedEntry>, current: String?, playing: Boolean, ready: Boolean, offline: Boolean,
    cardUnavailable: Boolean, play: (SavedEntry) -> Unit, remove: (SavedEntry) -> Unit, count: Long, offset: Long, busy: Boolean,
    error: String?, page: (Long) -> Unit, refresh: () -> Unit, preparing: Boolean, cancelPlayback: () -> Unit, back: (() -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val scroll = rememberLazyListState()
    LaunchedEffect(offset) { scroll.scrollToItem(0) }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    // The expanded title grows with the user's font scale, as in Settings.
    val fontScale = LocalDensity.current.fontScale.coerceIn(1f, 2f)
    var confirm by remember { mutableStateOf<SavedEntry?>(null) }
    var details by remember { mutableStateOf<SavedEntry?>(null) }
    var explain by remember { mutableStateOf(false) }
    var listeningChosen by rememberSaveable { mutableStateOf(false) }
    val store = OfflineStore.current()
    // Preparing never blocks a tap: a newer one replaces the pending one.
    val playable = ready && !busy && error == null
    val deletable = !busy && error == null
    val sections = remember(entries) { savedPageSections(entries) }
    val paged = savedPaged(count, offset)
    val listeningForced = savedListeningShown(false, sections, current)
    val listeningShown = savedListeningShown(listeningChosen, sections, current)
    val end = minOf(count, offset + SAVED_PAGE_SIZE)
    @Composable
    fun LazyItemScope.row(entry: SavedEntry, index: Int, size: Int) {
        SavedRow(entry, current == entry.ref.handle, playing, playable, groupPlace(index, size),
            open = { details = entry }, play = { play(entry) },
            modifier = Modifier.animateItem(fadeInSpec = motionMedium(), placementSpec = motionSpatial(), fadeOutSpec = motionShort()))
    }
    Column(Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection)) {
        LargeFlexibleTopAppBar(
            title = { CollapsingTitle("On this device") },
            subtitle = {
                RollingText(savedSummary(count, DownloadMarks.bytes.takeIf { DownloadMarks.bytesKnown }, PlayedCacheState.used,
                    onCard = store?.card != null), LocalTextStyle.current, LocalContentColor.current)
            },
            navigationIcon = {
                if (back != null) IconButton(onClick = back, modifier = Modifier.semantics { contentDescription = "Back" }) {
                    MuonIcon("back")
                }
            },
            actions = {
                if (error != null) IconButton(enabled = !busy, onClick = refresh, modifier = Modifier.semantics { contentDescription = "Refresh list" }) {
                    MuonIcon("refresh")
                }
            },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background,
                scrolledContainerColor = colors.background),
            expandedHeight = TopAppBarDefaults.LargeFlexibleAppBarWithSubtitleExpandedHeight * fontScale,
            // The scaffold already applied the status bar inset to this content.
            windowInsets = WindowInsets(0, 0, 0, 0),
            scrollBehavior = scrollBehavior,
        )
        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth().semantics { contentDescription = "Loading" })
        Box(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize(), state = scroll, contentPadding = PaddingValues(bottom = 24.dp + LocalUnderBars.current)) {
            if (cardUnavailable) item(key = "card") {
                Notice("sd-card", "SD card unavailable", "Copies on it are hidden until reconnected.")
            }
            if (error != null) item(key = "error") {
                Text(error, color = colors.error, style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            }
            if (entries.isEmpty()) {
                item(key = "empty") { SavedEmpty(busy, error != null, offline) }
                return@LazyColumn
            }
            item(key = "storage") { StorageCard { explain = true } }
            if (paged) item(key = "page-top") { SavedPageBar(offset, end, count, busy, page) }
            if (sections.downloads.isNotEmpty()) {
                item(key = "downloads") { SectionHeading("Downloads", sections.downloads.size) }
                itemsIndexed(sections.downloads, key = { _, it -> it.ref.handle }, contentType = { _, _ -> "saved" }) { i, it ->
                    row(it, i, sections.downloads.size)
                }
            }
            if (sections.listening.isNotEmpty()) {
                item(key = "listening") {
                    ListeningHeading(sections.listening.size, listeningShown,
                        toggle = if (listeningForced) null else ({ listeningChosen = !listeningChosen }))
                }
                if (listeningShown) itemsIndexed(sections.listening, key = { _, it -> it.ref.handle }, contentType = { _, _ -> "saved" }) { i, it ->
                    row(it, i, sections.listening.size)
                }
            }
            if (paged) item(key = "page-bottom") { SavedPageBar(offset, end, count, busy, page) }
            else item(key = "total") {
                Text("$count on this device", style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    textAlign = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(vertical = 12.dp))
            }
        }
        PreparingPill(preparing, cancelPlayback, Modifier.align(Alignment.BottomCenter)
            .padding(start = 16.dp, end = 16.dp, bottom = 12.dp + LocalUnderBars.current))
        }
    }
    if (explain) ExplainSheet { explain = false }
    details?.let { entry ->
        val isCurrent = current == entry.ref.handle
        SavedDetailsSheet(entry, if (isCurrent) playing else null, canPlay = playable && entry.complete, canDelete = deletable,
            dismiss = { details = null }, play = { play(entry) }, delete = { if (!busy && error == null) confirm = entry })
    }
    confirm?.let { entry ->
        val played = entry.ref.source == SavedSource.Played
        val where = if (entry.ref.shelf == SavedShelf.Card) "SD card" else "phone"
        AlertDialog(onDismissRequest = { confirm = null },
            title = { Text(if (played) "Delete cached copy?" else "Delete download?") },
            text = {
                Text("Deletes “${entry.title()}” from this $where. Your Tauon library isn't changed.")
            },
            confirmButton = { TextButton(onClick = { confirm = null; remove(entry) }) { Text("Delete") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Cancel") } })
    }
}

/** Floats above the bars: as a row in the list it would push every copy down and back up on each tap. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PreparingPill(preparing: Boolean, cancel: () -> Unit, modifier: Modifier) {
    var shown by remember { mutableStateOf(false) }
    LaunchedEffect(preparing) {
        if (!preparing) { shown = false; return@LaunchedEffect }
        delay(PREPARING_SHOWN_AFTER_MS)
        shown = true
    }
    val colors = MaterialTheme.colorScheme
    AnimatedVisibility(shown, modifier,
        enter = fadeIn(motionShort()) + slideInVertically(motionSpatial()) { it / 2 },
        exit = fadeOut(motionShort()) + slideOutVertically(motionSpatial()) { it / 2 }) {
        Surface(shape = RoundedCornerShape(50), color = colors.inverseSurface, contentColor = colors.inverseOnSurface,
            shadowElevation = 6.dp) {
            Row(Modifier.padding(start = 14.dp, end = 4.dp).heightIn(min = 52.dp), verticalAlignment = Alignment.CenterVertically) {
                LoadingIndicator(Modifier.size(28.dp), color = colors.inversePrimary)
                Spacer(Modifier.width(10.dp))
                Text("Preparing playback…", style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.width(4.dp))
                TextButton(onClick = cancel, colors = ButtonDefaults.textButtonColors(contentColor = colors.inversePrimary)) { Text("Cancel") }
            }
        }
    }
}

@Composable
private fun RollingText(text: String, style: TextStyle, color: Color) {
    AnimatedContent(text, transitionSpec = {
        (slideInVertically(motionSpatial()) { it / 2 } + fadeIn(motionMedium()))
            .togetherWith(slideOutVertically(motionSpatial()) { -it / 2 } + fadeOut(motionShort()))
            .using(SizeTransform(clip = false))
    }, label = "rolling text") { shown -> Text(shown, style = style, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis) }
}

internal fun savedSummary(count: Long, downloadBytes: Long?, cacheBytes: Long, onCard: Boolean): String {
    val songs = "$count ${if (count == 1L) "song" else "songs"}"
    val size = downloadBytes?.let { " · ${formatBytes(it + cacheBytes)}" } ?: ""
    return songs + size + if (onCard) " · phone and SD card" else " · this phone"
}

/** One decimal, as in "9.4 MB", since most songs are a few megabytes. */
internal fun songSize(bytes: Long): String = when {
    bytes >= 100_000_000 -> formatBytes(bytes)
    bytes >= 1_000_000 -> String.format(java.util.Locale.ROOT, "%.1f MB", bytes / 1e6)
    else -> formatBytes(bytes)
}

/** So a quick start doesn't flash the pill. */
internal const val PREPARING_SHOWN_AFTER_MS = 300L

/** How long kept copies must stop changing before the list reloads in the background. */
internal const val SAVED_CHANGES_SETTLE_MS = 1_500L

/**
 * The ⋮ and a long press open the same details sheet; a tap plays, or opens the sheet for a copy that
 * can't play yet.
 */
@Composable
private fun SavedRow(entry: SavedEntry, current: Boolean, playing: Boolean, ready: Boolean, place: GroupPlace,
    open: () -> Unit, play: () -> Unit, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val title = entry.title()
    val artist = entry.artistLine()
    val state = if (current) playing else null
    val status = entry.statusText(state)
    val duration = entry.displaySong?.durationMs?.takeIf { it > 0 }
    val playable = ready && entry.complete
    val tap = if (playable) play else open
    val shape = groupShape(place, current)
    val ground = rowGround(current, if (current) colors.secondaryContainer else colors.surfaceContainerLow)
    val ink = if (current) colors.onSecondaryContainer else colors.onSurface
    val quiet = if (current) colors.onSecondaryContainer.copy(alpha = 0.8f) else colors.onSurfaceVariant
    val outer = if (place.startsGroup) modifier else modifier.padding(top = GROUP_GAP)
    // One accessibility node per row, as in TrackRow.
    SegmentedListItem(onClick = tap, shapes = ListItemDefaults.shapes(shape = shape),
        modifier = outer.fillMaxWidth().padding(horizontal = GROUP_INSET).clearAndSetSemantics {
            contentDescription = listOfNotNull(title, artist, duration?.let(::formatTime)).joinToString(", ")
            status?.let { stateDescription = it }
            onClick(if (playable) "Play" else "Song options") { tap(); true }
            onLongClick("More options") { open(); true }
        },
        onLongClick = open,
        colors = ListItemDefaults.segmentedColors(containerColor = ground, contentColor = ink,
            supportingContentColor = quiet, trailingContentColor = quiet),
        contentPadding = PaddingValues(start = 12.dp, end = 0.dp, top = 8.dp, bottom = 8.dp),
        leadingContent = { SavedCover(entry, Modifier.size(52.dp), current, playing) },
        supportingContent = {
            Column {
                Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                status?.let { StatusLine(statusIcon(entry, state), it, strong = current || !entry.complete) }
            }
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (duration != null) Text(formatTime(duration), style = MaterialTheme.typography.labelSmall,
                    textAlign = TextAlign.End, maxLines = 1, softWrap = false, modifier = Modifier.widthIn(min = 44.dp))
                SongMenuButton(title, artist, quiet, open)
            }
        },
        verticalAlignment = Alignment.CenterVertically) {
        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontWeight = if (current) FontWeight.SemiBold else FontWeight.Medium)
    }
}

private fun statusIcon(entry: SavedEntry, playing: Boolean?): String = when {
    !entry.complete || entry.stoppedAfterRestart -> if (entry.state != null && entry.complete) "info" else "download"
    playing != null -> if (playing) "pause" else "play"
    entry.ref.shelf == SavedShelf.Card -> "sd-card"
    else -> "info"
}

/** In words with an icon beside them, never colour alone. */
@Composable
private fun StatusLine(icon: String, text: String, strong: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
        MuonIcon(icon, Modifier.size(14.dp))
        Spacer(Modifier.width(4.dp))
        Text(text, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontWeight = if (strong) FontWeight.Medium else FontWeight.Normal,
            color = if (strong) LocalContentColor.current else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun SavedCover(entry: SavedEntry, modifier: Modifier, current: Boolean = false, playing: Boolean = false) {
    Box(modifier.clip(RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
        if (entry.ownCover) Artwork(savedArtUrl(entry.ref.requestId), Modifier.fillMaxSize())
        else CoverPlaceholder(Modifier.fillMaxSize())
        if (current) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)))
            NowPlayingBars(playing, color = Color.White)
        }
    }
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun StorageCard(why: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val used = PlayedCacheState.used
    val limit = PlayedCacheState.limit
    val share by animateFloatAsState(if (limit > 0) (used.toFloat() / limit).coerceIn(0f, 1f) else 0f, motionSpatial(), label = "cache share")
    Surface(shape = RoundedCornerShape(26.dp), color = colors.surfaceContainer,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp)) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 16.dp, bottom = 6.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
            val downloads = DownloadMarks.done.takeIf { DownloadMarks.countsKnown }
            CardLine("download", downloads?.let { "Downloads · $it" } ?: "Downloads",
                if (DownloadMarks.bytesKnown && DownloadMarks.bytes > 0) "${formatBytes(DownloadMarks.bytes)} · kept until deleted"
                else "Kept until deleted")
            CardLine("history", "Played-song cache",
                "${formatBytes(used)} of ${formatBytes(limit)} · oldest removed when full") {
                // Still: the wave shows the fill, and nothing on this page moves on its own.
                LinearWavyProgressIndicator(progress = { share }, waveSpeed = 0.dp,
                    modifier = Modifier.fillMaxWidth().padding(top = 8.dp))
            }
            Row(Modifier.clip(RoundedCornerShape(12.dp)).clickable(onClickLabel = "Why", onClick = why)
                .heightIn(min = 40.dp).padding(end = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                MuonIcon("info", Modifier.size(18.dp))
                Spacer(Modifier.width(8.dp))
                Text("Offline only · Why?", style = MaterialTheme.typography.labelLarge, color = colors.primary)
            }
        }
    }
}

@Composable
private fun CardLine(icon: String, title: String, body: String, extra: @Composable ColumnScope.() -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    Row(verticalAlignment = Alignment.Top) {
        Box(Modifier.size(34.dp).clip(RoundedCornerShape(12.dp)).background(colors.secondaryContainer), contentAlignment = Alignment.Center) {
            MuonIcon(icon, Modifier.size(18.dp))
        }
        Column(Modifier.weight(1f).padding(start = 12.dp)) {
            RollingText(title, MaterialTheme.typography.titleSmall, colors.onSurface)
            RollingText(body, MaterialTheme.typography.bodySmall, colors.onSurfaceVariant)
            extra()
        }
    }
}

@Composable
private fun Notice(icon: String, title: String, body: String) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(16.dp), color = colors.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(Modifier.padding(14.dp)) {
            MuonIcon(icon, Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Column {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(body, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
private fun SectionHeading(label: String, size: Int) {
    Text("$label · $size", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 4.dp).semantics { heading() })
}

/** [toggle] is null while the section must stay open. */
@Composable
private fun ListeningHeading(size: Int, shown: Boolean, toggle: (() -> Unit)?) {
    val colors = MaterialTheme.colorScheme
    val turn by animateFloatAsState(if (shown) 180f else 0f, motionSpatial(), label = "chevron")
    Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 12.dp, top = 16.dp, bottom = 8.dp).heightIn(min = 40.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Text("Played-song cache · $size", style = MaterialTheme.typography.titleSmall, color = colors.primary,
            modifier = Modifier.weight(1f).semantics { heading() })
        if (toggle != null) Surface(onClick = toggle, shape = RoundedCornerShape(50), color = colors.secondaryContainer,
            contentColor = colors.onSecondaryContainer, modifier = Modifier.semantics { contentDescription = if (shown) "Hide" else "Show" }) {
            Row(Modifier.padding(start = 12.dp, end = 8.dp, top = 6.dp, bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Text(if (shown) "Hide" else "Show", style = MaterialTheme.typography.labelLarge)
                Icon(painterResource(R.drawable.ic_collapse), contentDescription = null,
                    modifier = Modifier.padding(start = 2.dp).size(18.dp).rotate(turn))
            }
        }
    }
}

@Composable
private fun SavedPageBar(offset: Long, end: Long, count: Long, busy: Boolean, page: (Long) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        TextButton(enabled = !busy && offset > 0, onClick = { page(maxOf(0, offset - SAVED_PAGE_SIZE)) }) { Text("Previous") }
        Text("${offset + 1}–$end of $count", style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center, modifier = Modifier.weight(1f))
        TextButton(enabled = !busy && offset + SAVED_PAGE_SIZE < count, onClick = { page(offset + SAVED_PAGE_SIZE) }) { Text("Next") }
    }
}

// Offline, nothing new can be saved, so it says where copies come from instead of how to save one.
@Composable
private fun SavedEmpty(busy: Boolean, failed: Boolean, offline: Boolean) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 48.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        if (busy) { Text("Loading…", style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant); return@Column }
        if (failed) { Text("Couldn't load saved copies.", style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant); return@Column }
        CoverPlaceholder(Modifier.size(96.dp).clip(RoundedCornerShape(28.dp)))
        Spacer(Modifier.height(20.dp))
        Text("Nothing on this device yet", style = MaterialTheme.typography.titleLarge, textAlign = TextAlign.Center)
        Spacer(Modifier.height(8.dp))
        Text(if (offline) "Songs you save or play while connected to Tauon appear here."
            else "Long-press any song to save a copy.", style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant, textAlign = TextAlign.Center)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun ExplainSheet(dismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = sheet) {
        Column(Modifier.verticalScroll(rememberScrollState()).padding(start = 24.dp, end = 24.dp, bottom = 24.dp)) {
            Text("Why these play offline only", style = MaterialTheme.typography.titleLarge, modifier = Modifier.semantics { heading() })
            Spacer(Modifier.height(12.dp))
            Text("Tauon can reuse track numbers when its library changes, so Muon can't confirm a saved copy still matches the live song. Saved copies play only from this device and can be deleted anytime.",
                style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(16.dp))
            FilledTonalButton(onClick = { scope.launch { sheet.hide(); dismiss() } }) { Text("Got it") }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SavedDetailsSheet(entry: SavedEntry, playing: Boolean?, canPlay: Boolean, canDelete: Boolean,
    dismiss: () -> Unit, play: () -> Unit, delete: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    fun choose(action: () -> Unit) { scope.launch { sheet.hide(); dismiss(); action() } }
    val played = entry.ref.source == SavedSource.Played
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = sheet) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, bottom = 16.dp), verticalAlignment = Alignment.CenterVertically) {
                SavedCover(entry, Modifier.size(64.dp))
                Column(Modifier.weight(1f).padding(start = 16.dp)) {
                    Text(entry.title(), style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Medium,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                    Text(entry.artistLine(), style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                        maxLines = 2, overflow = TextOverflow.Ellipsis)
                }
            }
            HorizontalDivider(Modifier.padding(horizontal = 24.dp))
            Column(Modifier.padding(horizontal = 24.dp, vertical = 8.dp)) {
                Fact(if (played) "history" else "download", "Kept as", if (played) "Played-song cache" else "Download",
                    if (played) "Removed when the cache is full" else "Kept until deleted")
                Fact(if (entry.ref.shelf == SavedShelf.Card) "sd-card" else "phone", "Stored on",
                    (if (entry.ref.shelf == SavedShelf.Card) "SD card" else "Phone") + " · " + songSize(entry.bytes), null)
                Fact("info", "Plays from", "This device only", "Not matched to Tauon's live library")
                entry.statusText(playing)?.let { Fact(statusIcon(entry, playing), "Status", it, null) }
            }
            Row(Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = canPlay, onClick = { choose(play) }) {
                    MuonIcon("play", Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Play")
                }
                OutlinedButton(enabled = canDelete, onClick = { choose(delete) }) {
                    MuonIcon("delete", Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Delete")
                }
            }
        }
    }
}

@Composable
private fun Fact(icon: String, label: String, value: String, supporting: String?) {
    val colors = MaterialTheme.colorScheme
    Column(Modifier.padding(top = 12.dp)) {
        Text(label, style = MaterialTheme.typography.labelMedium, color = colors.onSurfaceVariant)
        Row(Modifier.padding(top = 2.dp)) {
            MuonIcon(icon, Modifier.padding(top = 2.dp).size(18.dp))
            Spacer(Modifier.width(8.dp))
            Column {
                Text(value, style = MaterialTheme.typography.bodyLarge)
                supporting?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant) }
            }
        }
    }
}
