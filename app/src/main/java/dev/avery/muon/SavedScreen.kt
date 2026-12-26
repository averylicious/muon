package dev.avery.muon

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.togetherWith
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.graphics.Color
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.clickable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class SavedView(val source: List<SavedEntry>, val entries: List<SavedEntry>, val complete: Int)

private const val SAVE_PROGRESS_POLL_MS = 1_000L

/**
 * Every copy plays only from here, with no network: Muon can't tell whether a copy is still the song
 * Tauon has under the number it was saved from. Each is its own row, however many share a song's
 * details. Search, filter and sort pick the rows shown; a tap, Play and Shuffle queue exactly those rows.
 * [retryBlocker] says why Retry save can't start for a copy from that origin (null: any), or null when it can.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SavedCopies(library: SavedLibraryState, current: String?, playing: () -> Boolean, ready: Boolean, offline: Boolean,
    cardUnavailable: Boolean, play: (shown: List<SavedEntry>, SavedEntry) -> Unit,
    playAll: (shown: List<SavedEntry>, shuffle: Boolean) -> Unit, remove: (SavedEntry) -> Unit, refresh: () -> Unit,
    back: (() -> Unit)? = null, retryBlocker: (from: String?) -> String? = { RetryMatch.Blocked.NeedsTauon.reason },
    retry: (List<SavedEntry>) -> Unit = {}) {
    val colors = MaterialTheme.colorScheme
    val scroll = rememberLazyListState()
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    // The expanded title grows with the user's font scale, as in Settings.
    val fontScale = LocalDensity.current.fontScale.coerceIn(1f, 2f)
    var details by remember { mutableStateOf<SavedEntry?>(null) }
    var explain by remember { mutableStateOf(false) }
    var query by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf(SavedFilter.All) }
    var sort by rememberSaveable { mutableStateOf(SavedSort.Title) }
    val store = OfflineStore.current()
    val loaded = library as? SavedLibraryState.Ready
    val items = loaded?.items.orEmpty()
    val busy = library is SavedLibraryState.Loading
    val error = (library as? SavedLibraryState.Failed)?.message
    var view by remember { mutableStateOf<SavedView?>(null) }
    LaunchedEffect(items, query, filter, sort) {
        if (view != null && query.isNotBlank()) delay(SEARCH_DEBOUNCE_MS)
        view = withContext(Dispatchers.Default) {
            val job = currentCoroutineContext()
            val entries = filterAndSortSaved(items, query, filter, sort) { job.ensureActive() }
            SavedView(items, entries, entries.count { it.complete })
        }
    }
    val shown = view?.entries.orEmpty()
    val progress = rememberSavedProgress(items)
    val actions = SavedActions(play, playAll, remove, retryBlocker, retry)
    @Composable
    fun LazyItemScope.row(entry: SavedEntry, index: Int, size: Int) {
        val isCurrent = current == entry.ref.handle
        SavedRow(entry, isCurrent, if (isCurrent) playing() else false, ready, groupPlace(index, size),
            progress = progress[entry.ref.requestId], retryBlocked = retryBlocker(entry.from),
            retry = if (entry.canRetry) ({ retry(listOf(entry)) }) else null,
            open = { details = entry }, play = { play(shown, entry) },
            modifier = Modifier.animateItem(fadeInSpec = motionMedium(), placementSpec = motionSpatial(), fadeOutSpec = motionShort()))
    }
    Column(Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection)) {
        LargeFlexibleTopAppBar(
            title = { CollapsingTitle("On this device") },
            subtitle = {
                RollingText(loaded?.let { savedSummary(it.items.size.toLong(), it.downloadBytes, it.playedBytes, onCard = store?.card != null) }
                    ?: if (busy) "Loading…" else "Unavailable", LocalTextStyle.current, LocalContentColor.current)
            },
            navigationIcon = {
                if (back != null) IconButton(onClick = back, modifier = Modifier.semantics { contentDescription = "Back" }) {
                    MuonIcon("back")
                }
            },
            actions = {
                if (error != null) IconButton(onClick = refresh, modifier = Modifier.semantics { contentDescription = "Refresh list" }) {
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
        LazyColumn(Modifier.fillMaxSize(), state = scroll, contentPadding = PaddingValues(bottom = 24.dp + LocalUnderBars.current)) {
            savedNotices(library, cardUnavailable, items, actions, refresh = null)
            if (items.isEmpty()) {
                item(key = "empty") { SavedEmpty(busy, error != null, offline) }
                return@LazyColumn
            }
            item(key = "storage") { StorageCard { explain = true } }
            item(key = "search") { SavedSearchField(query) { query = it } }
            item(key = "filter") { SavedFilterBar(filter) { filter = it } }
            item(key = "play") { PlayAllButtons(ready && (view?.complete ?: 0) > 0, { shuffle -> playAll(shown, shuffle) }) }
            item(key = "sort") {
                SortBar(view?.let { savedCountLine(it.entries.size, items.size) }, SavedSort.entries, sort, { it.label }) { sort = it }
            }
            // Not while the list is still being worked out for newly loaded copies.
            if (view?.source === items && shown.isEmpty()) item(key = "no-match") {
                SavedNoMatch(filtered = filter != SavedFilter.All) { query = ""; filter = SavedFilter.All }
            }
            else itemsIndexed(shown, key = { _, it -> it.ref.handle }, contentType = { _, _ -> "saved" }) { i, it ->
                row(it, i, shown.size)
            }
        }
    }
    if (explain) ExplainSheet { explain = false }
    SavedCopySheets(details, current, playing, ready, readable = error == null, progress, retryBlocker, dismiss = { details = null },
        play = { play(shown, it) }, remove = remove, retry = { retry(listOf(it)) })
}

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

/** What stands in the way of some copies, above them. [refresh] is for a screen with no Refresh button of its own. */
internal fun LazyListScope.savedNotices(library: SavedLibraryState, cardUnavailable: Boolean, items: List<SavedEntry>,
    actions: SavedActions, refresh: (() -> Unit)?) {
    if (cardUnavailable) item(key = "card") {
        Notice("sd-card", "SD card unavailable", "Copies on it are hidden until reconnected.")
    }
    if (library is SavedLibraryState.Failed) item(key = "error") {
        if (refresh != null) ErrorCard(library.message, "Refresh", retry = refresh)
        else Text(library.message, color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodyMedium,
            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
    }
    val retryable = items.filter { it.canRetry }
    val banner = retryBannerText(retryable) ?: return
    item(key = "retry-all") {
        val eligible = retryable.filter { actions.retryBlocker(it.from) == null }
        val blocker = actions.retryBlocker(null) ?: if (eligible.isEmpty()) RetryMatch.Blocked.OtherServer.reason else null
        RetryAllNotice(banner, blocker) { actions.retry(eligible) }
    }
}

/** A copy's details, and the question its Delete asks. [readable] is false when the list could not be read, so nothing is deleted. */
@Composable
internal fun SavedCopySheets(details: SavedEntry?, current: String?, playing: () -> Boolean, ready: Boolean, readable: Boolean,
    progress: Map<String, ActiveDownloadProgress>, retryBlocker: (from: String?) -> String?, dismiss: () -> Unit,
    play: (SavedEntry) -> Unit, remove: (SavedEntry) -> Unit, retry: (SavedEntry) -> Unit) {
    var confirm by remember { mutableStateOf<SavedEntry?>(null) }
    details?.let { entry ->
        val isCurrent = current == entry.ref.handle
        SavedDetailsSheet(entry, if (isCurrent) playing() else null, canPlay = ready && entry.complete, canDelete = readable,
            progress = progress[entry.ref.requestId], retryBlocked = retryBlocker(entry.from),
            dismiss = dismiss, play = { play(entry) }, delete = { if (readable) confirm = entry }, retry = { retry(entry) })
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

@Composable
internal fun SavedSearchField(query: String, change: (String) -> Unit) {
    val keyboard = LocalSoftwareKeyboardController.current
    val colors = MaterialTheme.colorScheme
    TextField(query, change, singleLine = true,
        placeholder = { Text("Search saved songs", maxLines = 1, overflow = TextOverflow.Ellipsis) },
        leadingIcon = { MuonIcon("search") },
        trailingIcon = if (query.isEmpty()) null else ({
            IconButton(onClick = { change("") }, modifier = Modifier.semantics { contentDescription = "Clear search" }) {
                MuonIcon("close")
            }
        }),
        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide() }),
        shape = RoundedCornerShape(50),
        colors = TextFieldDefaults.colors(focusedContainerColor = colors.surfaceContainerHigh,
            unfocusedContainerColor = colors.surfaceContainerHigh, focusedIndicatorColor = Color.Transparent,
            unfocusedIndicatorColor = Color.Transparent),
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp))
}

// Three short labels share the width, so none is cut short on a narrow phone.
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SavedFilterBar(chosen: SavedFilter, choose: (SavedFilter) -> Unit) {
    val options = SavedFilter.entries
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp).selectableGroup(),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        options.forEachIndexed { index, option ->
            ToggleButton(checked = option == chosen, onCheckedChange = { choose(option) },
                shapes = when (index) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                contentPadding = PaddingValues(horizontal = 8.dp),
                // One choice of several, so it reads as a radio button.
                modifier = Modifier.weight(1f).semantics { role = Role.RadioButton }) {
                Text(option.label, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun SavedNoMatch(filtered: Boolean, clear: () -> Unit) {
    Column(Modifier.fillMaxWidth().padding(horizontal = 32.dp, vertical = 40.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Text("No matching copies", style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(8.dp))
        TextButton(onClick = clear) { Text(if (filtered) "Clear filters" else "Clear search") }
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

/**
 * The ⋮ and a long press open the same details sheet; a tap plays, or opens the sheet for a copy that
 * can't play yet. [marked] says whether each is a download or a cached copy, where no filter does.
 */
@Composable
internal fun SavedRow(entry: SavedEntry, current: Boolean, playing: Boolean, ready: Boolean, place: GroupPlace,
    progress: ActiveDownloadProgress?, retryBlocked: String?, retry: (() -> Unit)?,
    open: () -> Unit, play: () -> Unit, modifier: Modifier = Modifier, marked: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    val title = entry.title()
    val artist = entry.artistLine()
    val state = if (current) playing else null
    val status = entry.statusText(state, progress)
    val kept = entry.ref.source == SavedSource.Download
    val canRetry = retry != null && retryBlocked == null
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
            contentDescription = listOfNotNull(title, artist, duration?.let(::formatTime),
                if (!marked) null else if (kept) "Download" else "Cached").joinToString(", ")
            status?.let { stateDescription = it }
            onClick(if (playable) "Play" else "Song options") { tap(); true }
            onLongClick("More options") { open(); true }
            // The row is one node, so its Retry button is reached as an action.
            if (canRetry) customActions = listOf(CustomAccessibilityAction("Retry save") { retry?.invoke(); true })
        },
        onLongClick = open,
        colors = ListItemDefaults.segmentedColors(containerColor = ground, contentColor = ink,
            supportingContentColor = quiet, trailingContentColor = quiet),
        contentPadding = PaddingValues(start = 12.dp, end = 0.dp, top = 8.dp, bottom = 8.dp),
        leadingContent = { SavedCover(entry, Modifier.size(52.dp), current, playing, progress) },
        supportingContent = {
            Column {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (marked) MuonIcon(if (kept) "download" else "history", Modifier.padding(end = 4.dp).size(14.dp))
                    Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                }
                status?.let { StatusLine(statusIcon(entry, state), it, strong = current || !entry.complete) }
            }
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // In the duration's 44 dp slot, so ⋮ stays in line with the other rows.
                if (retry != null) Box(Modifier.width(44.dp), contentAlignment = Alignment.Center) {
                    FilledTonalIconButton(onClick = retry, enabled = canRetry, modifier = Modifier.size(40.dp)
                        .semantics { contentDescription = "Retry save" }) { MuonIcon("refresh", Modifier.size(20.dp)) }
                }
                else if (duration != null) Text(formatTime(duration), style = MaterialTheme.typography.labelSmall,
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
private fun SavedCover(entry: SavedEntry, modifier: Modifier, current: Boolean = false, playing: Boolean = false,
    progress: ActiveDownloadProgress? = null) {
    Box(modifier.clip(RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
        val cover = entry.coverUrl()
        val seed = entry.displaySong?.coverSeed() ?: entry.ref.handle.hashCode()
        if (cover != null) Artwork(cover, Modifier.fillMaxSize(), seed)
        else CoverPlaceholder(Modifier.fillMaxSize(), seed)
        if (current) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)))
            NowPlayingBars(playing, color = Color.White)
        } else if (entry.savingNow(progress)) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)))
            SavingRing(progress)
        }
    }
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
private fun RetryAllNotice(text: String, blocker: String?, retryAll: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(16.dp), color = colors.surfaceContainerHighest,
        modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp)) {
        Row(Modifier.padding(start = 14.dp, end = 14.dp, top = 14.dp, bottom = 8.dp)) {
            MuonIcon("refresh", Modifier.size(20.dp))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(text, style = MaterialTheme.typography.bodyMedium)
                Text(blocker ?: "Each starts over from Tauon as it is now.", style = MaterialTheme.typography.bodySmall,
                    color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 2.dp))
                FilledTonalButton(onClick = retryAll, enabled = blocker == null, modifier = Modifier.padding(top = 8.dp)) {
                    Text("Retry all")
                }
            }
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

// Offline, nothing new can be saved, so it says where copies come from instead of how to save one.
@Composable
internal fun SavedEmpty(busy: Boolean, failed: Boolean, offline: Boolean) {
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
    progress: ActiveDownloadProgress?, retryBlocked: String?,
    dismiss: () -> Unit, play: () -> Unit, delete: () -> Unit, retry: () -> Unit) {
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
                entry.statusText(playing, progress)?.let {
                    Fact(statusIcon(entry, playing), "Status", it,
                        if (entry.canRetry) retryBlocked ?: "Starts over from Tauon as it is now" else null)
                }
            }
            Row(Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 24.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (entry.canRetry) Button(enabled = retryBlocked == null, onClick = { choose(retry) }) {
                    MuonIcon("refresh", Modifier.size(18.dp)); Spacer(Modifier.width(8.dp)); Text("Retry save")
                }
                else Button(enabled = canPlay, onClick = { choose(play) }) {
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
