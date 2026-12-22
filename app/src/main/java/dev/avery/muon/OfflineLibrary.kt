@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)

package dev.avery.muon

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Where the lists were, kept by the caller so they outlive an open page and a trip to another tab. */
internal class OfflinePlaces(val songs: LazyListState, val albums: LazyGridState, val artists: LazyListState, val bar: TopAppBarState)

/** Why the library is offline, and the one thing to do about it. */
internal class OfflineNote(val text: String, val asking: Boolean, val action: String, val act: () -> Unit)

/** What the rows and pages do with copies; [play] queues the copies shown, from the one tapped. */
internal class SavedActions(val play: (shown: List<SavedEntry>, SavedEntry) -> Unit,
    val playAll: (shown: List<SavedEntry>, shuffle: Boolean) -> Unit, val remove: (SavedEntry) -> Unit,
    val retryBlocker: (from: String?) -> String?, val retry: (List<SavedEntry>) -> Unit)

/**
 * Library while Tauon can't be reached: the same views and header, over the copies on this device alone.
 * [open] is the key of the [SavedGroup] whose page shows. [backEnabled] is false while something above the
 * page owns Back.
 */
@Composable
internal fun OfflineLibrary(library: SavedLibraryState, settings: LibrarySettings, places: OfflinePlaces, art: GroundArt,
    titled: Boolean, note: OfflineNote, current: String?, playing: () -> Boolean, ready: Boolean, cardUnavailable: Boolean,
    actions: SavedActions, refresh: () -> Unit, reconnect: () -> Unit, open: String?, choose: (String?) -> Unit, backEnabled: Boolean) {
    val items = (library as? SavedLibraryState.Ready)?.items.orEmpty()
    val readable = library !is SavedLibraryState.Failed
    var groups by remember { mutableStateOf<SavedGroups?>(null) }
    LaunchedEffect(items, settings.albumOrder, settings.artistOrder) {
        groups = withContext(Dispatchers.Default) {
            val job = currentCoroutineContext()
            groupSaved(items, settings.albumOrder, settings.artistOrder) { job.ensureActive() }
        }
    }
    val progress = rememberSavedProgress(items)
    var details by remember { mutableStateOf<Pair<SavedEntry, List<SavedEntry>>?>(null) }
    // Deleting a group's last copy leaves its page nothing to show.
    LaunchedEffect(groups, open, library) {
        if (open != null && library is SavedLibraryState.Ready && groups != null && groups?.find(open) == null) choose(null)
    }
    @Composable
    fun LazyItemScope.row(entry: SavedEntry, shown: List<SavedEntry>, index: Int) {
        val isCurrent = current == entry.ref.handle
        SavedRow(entry, isCurrent, if (isCurrent) playing() else false, ready, groupPlace(index, shown.size),
            progress = progress[entry.ref.requestId], retryBlocked = actions.retryBlocker(entry.from),
            retry = if (entry.canRetry) ({ actions.retry(listOf(entry)) }) else null, marked = true,
            open = { details = entry to shown }, play = { actions.play(shown, entry) },
            modifier = Modifier.animateItem(fadeInSpec = motionMedium(), placementSpec = motionSpatial(), fadeOutSpec = motionShort()))
    }
    val page = if (open == null) LibraryPage.Top else if (isArtistGroup(open)) LibraryPage.Artist(open) else LibraryPage.Album(open)
    val state = remember { SeekableTransitionState<LibraryPage>(page) }
    val peek = remember { BackPeek() }
    val peekScope = rememberCoroutineScope()
    LaunchedEffect(page) {
        peek.navigate(page) { if (peek.active) state.animatePreparedTo(page) else state.animateTo(page) }
    }
    PredictiveBackHandler(open != null && backEnabled) { events ->
        val from = page
        val gesture = peek.begin(origin = from, destination = LibraryPage.Top)
        val toOrigin: suspend () -> Unit = { state.animatePreparedTo(from) }
        try {
            events.collect { event ->
                peek.step(peekScope, gesture, event.progress, toDestination = { state.animatePreparedTo(LibraryPage.Top) }, toOrigin = toOrigin)
            }
            if (peek.owns(gesture)) { peek.commit(peekScope); choose(null) }
        } catch (cancelled: CancellationException) {
            peek.cancelGesture(peekScope, gesture, toOrigin)
            throw cancelled
        }
    }
    val shift = with(LocalDensity.current) { LIBRARY_PAGE_SHIFT.roundToPx() }
    val direction = LocalLayoutDirection.current
    rememberTransition(state, label = "offline page").AnimatedContent(contentKey = { it.key },
        transitionSpec = { libraryPageTransform(shift, backGesture = peek.active) }) { shownPage ->
        val leaving = transition.targetState != EnterExitState.Visible
        val entering = !leaving && transition.currentState != transition.targetState
        Box(Modifier.fillMaxSize().leaving(leaving)
            .then(if (peek.active) Modifier.peekPage(peek, shownPage, entering, direction) else Modifier)) {
            if (shownPage != LibraryPage.Top) {
                val group = keptWhileLeaving(leaving, groups?.find(shownPage.groupKey()))
                SavedGroupPage(group, artist = shownPage is LibraryPage.Artist, ready, back = { choose(null) },
                    playAll = { shuffle -> group?.let { actions.playAll(it.copies, shuffle) } }) { entry, index -> row(entry, group?.copies.orEmpty(), index) }
            } else {
                var finding by rememberSaveable { mutableStateOf(false) }
                var query by rememberSaveable { mutableStateOf("") }
                val view = offlineView(settings.view)
                LibraryTop(items.size, view, { chosen ->
                    if (chosen != LibraryView.Songs) { finding = false; query = "" }
                    settings.choose(chosen)
                },
                    // The note shows the asking; the pull's own spinner would sit on top of it.
                    refreshing = false, refresh = reconnect, bar = places.bar, titled = titled,
                    subtitle = offlineSubtitle(items.size, onCard = OfflineStore.current()?.card != null), offline = true, art = art, views = OFFLINE_VIEWS,
                    beside = {
                        FilledTonalIconToggleButton(checked = finding, onCheckedChange = {
                            finding = it; query = ""
                            if (it) settings.choose(LibraryView.Songs)
                        }, modifier = Modifier.semantics { contentDescription = "Search saved songs" }) { MuonIcon("search") }
                    }) {
                    when (view) {
                        LibraryView.Albums -> SavedAlbumGrid(groups?.albums, places.albums, settings, note, choose)
                        LibraryView.Artists -> SavedArtistRows(groups?.artists, places.artists, settings, note, choose)
                        else -> SavedSongs(items, library, places.songs, note, ready, cardUnavailable, actions, refresh,
                            query.takeIf { finding }, { query = it }) { entry, shown, index -> row(entry, shown, index) }
                    }
                }
            }
        }
    }
    SavedCopySheets(details?.first, current, playing, ready, readable, progress, actions.retryBlocker, dismiss = { details = null },
        play = { entry -> actions.play(details?.second ?: listOf(entry), entry) }, remove = actions.remove, retry = { actions.retry(listOf(it)) })
}

private fun LibraryPage.groupKey(): String? = when (this) {
    is LibraryPage.Artist -> artistKey
    is LibraryPage.Album -> albumKey
    else -> null
}

@Composable
private fun OfflineNoteRow(note: OfflineNote, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(28.dp), color = colors.secondaryContainer, contentColor = colors.onSecondaryContainer,
        modifier = modifier.fillMaxWidth()) {
        Row(Modifier.heightIn(min = 56.dp).padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            if (note.asking) LoadingIndicator(Modifier.size(28.dp), color = colors.onSecondaryContainer)
            else MuonIcon("wifi", Modifier.size(24.dp))
            Text(note.text, style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.weight(1f).padding(horizontal = 12.dp).semantics { liveRegion = LiveRegionMode.Polite })
            Button(onClick = note.act, contentPadding = PaddingValues(horizontal = 16.dp)) { Text(note.action, maxLines = 1, softWrap = false) }
        }
    }
}

private fun LazyListScope.noteItem(note: OfflineNote) =
    item(key = "note", contentType = "note") { OfflineNoteRow(note, Modifier.padding(horizontal = 12.dp, vertical = 6.dp)) }

private class SavedMatches(val source: List<SavedEntry>, val entries: List<SavedEntry>)

// [query] is null while the search field is away.
@Composable
private fun SavedSongs(items: List<SavedEntry>, library: SavedLibraryState, state: LazyListState, note: OfflineNote, ready: Boolean,
    cardUnavailable: Boolean, actions: SavedActions, refresh: () -> Unit, query: String?, search: (String) -> Unit,
    row: @Composable LazyItemScope.(SavedEntry, List<SavedEntry>, Int) -> Unit) {
    var sort by rememberSaveable { mutableStateOf(SavedSort.Title) }
    var matches by remember { mutableStateOf<SavedMatches?>(null) }
    LaunchedEffect(items, query, sort) {
        if (matches != null && !query.isNullOrBlank()) delay(SEARCH_DEBOUNCE_MS)
        matches = withContext(Dispatchers.Default) {
            val job = currentCoroutineContext()
            SavedMatches(items, filterAndSortSaved(items, query.orEmpty(), SavedFilter.All, sort) { job.ensureActive() })
        }
    }
    val shown = matches?.entries.orEmpty()
    val complete = remember(shown) { shown.count { it.complete } }
    LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(bottom = 24.dp + LocalUnderBars.current)) {
        noteItem(note)
        savedNotices(library, cardUnavailable, items, actions, refresh)
        if (items.isEmpty()) {
            item(key = "empty") { SavedEmpty(busy = library is SavedLibraryState.Loading, failed = library is SavedLibraryState.Failed, offline = true) }
            return@LazyColumn
        }
        if (query != null) item(key = "search") { SavedSearchField(query, search) }
        item(key = "play", contentType = "play") {
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                Button(onClick = { actions.playAll(shown, false) }, enabled = ready && complete > 0, modifier = Modifier.weight(1f).heightIn(min = 56.dp),
                    shape = RoundedCornerShape(topStart = 28.dp, bottomStart = 28.dp, topEnd = 10.dp, bottomEnd = 10.dp)) {
                    MuonIcon("play", Modifier.size(20.dp))
                    Text("Play $complete", maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 8.dp))
                }
                FilledTonalButton(onClick = { actions.playAll(shown, true) }, enabled = ready && complete > 0, shape = RoundedCornerShape(10.dp),
                    contentPadding = PaddingValues(0.dp), modifier = Modifier.width(72.dp).heightIn(min = 56.dp).semantics { contentDescription = "Shuffle" }) {
                    MuonIcon("shuffle", Modifier.size(22.dp))
                }
                OrderButton(SavedSort.entries, sort, { it.label }, Modifier.heightIn(min = 56.dp),
                    RoundedCornerShape(topStart = 10.dp, bottomStart = 10.dp, topEnd = 28.dp, bottomEnd = 28.dp)) { sort = it }
            }
        }
        // Not while the list is still being worked out for newly loaded copies.
        if (matches?.source === items && shown.isEmpty()) item(key = "no-match") { SavedNoMatch(filtered = false) { search("") } }
        else itemsIndexed(shown, key = { _, it -> it.ref.handle }, contentType = { _, _ -> "saved" }) { i, it -> row(it, shown, i) }
    }
}

@Composable
private fun SavedAlbumGrid(albums: List<SavedGroup>?, state: LazyGridState, settings: LibrarySettings, note: OfflineNote, open: (String) -> Unit) {
    LazyVerticalGrid(GridCells.Adaptive(160.dp), Modifier.fillMaxSize(), state = state,
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 8.dp + LocalUnderBars.current)) {
        item(key = "note", span = { GridItemSpan(maxLineSpan) }, contentType = "note") { OfflineNoteRow(note, Modifier.padding(vertical = 6.dp)) }
        if (albums == null) return@LazyVerticalGrid
        item(key = "sort", span = { GridItemSpan(maxLineSpan) }, contentType = "sort") {
            SortBar("${albums.size} ${if (albums.size == 1) "album" else "albums"}", AlbumOrder.entries, settings.albumOrder, { it.label }, 12.dp) {
                settings.chooseAlbumOrder(it)
            }
        }
        items(albums, key = { it.key }, contentType = { "album" }) { album ->
            Column(springyClick("Open album", RoundedCornerShape(24.dp)) { open(album.key) }.padding(8.dp)) {
                Artwork(album.cover, Modifier.fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)))
                Text(albumLabel(album.name), style = MaterialTheme.typography.titleSmall, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 2.dp, top = 8.dp))
                Text(artistLabel(displayCredits(album.artist)), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 2.dp, bottom = 4.dp))
            }
        }
    }
}

@Composable
private fun SavedArtistRows(artists: List<SavedGroup>?, state: LazyListState, settings: LibrarySettings, note: OfflineNote, open: (String) -> Unit) {
    LazyColumn(Modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(bottom = 12.dp + LocalUnderBars.current)) {
        noteItem(note)
        if (artists == null) return@LazyColumn
        item(key = "sort", contentType = "sort") {
            SortBar("${artists.size} ${if (artists.size == 1) "artist" else "artists"}", ArtistOrder.entries, settings.artistOrder, { it.label }) {
                settings.chooseArtistOrder(it)
            }
        }
        items(artists, key = { it.key }, contentType = { "artist" }) { artist ->
            ListItem(onClick = { open(artist.key) }, supportingContent = { Text(artistSongCount(artist.copies.size)) },
                leadingContent = { SavedArtistPicture(artist, large = false) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.semantics { onClick(label = "Open artist") { open(artist.key); true } },
            ) { Text(artistLabel(artist.name), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

@Composable
private fun SavedArtistPicture(artist: SavedGroup, large: Boolean) {
    val side = if (large) 96.dp else 40.dp
    val cover = artist.cover
    if (cover != null) Artwork(cover, Modifier.size(side).clip(CircleShape))
    else ArtistAvatar(LibraryArtist(artist.key, artist.name, emptyList()), side)
}

// [group] is null while the copies are being read.
@Composable
private fun SavedGroupPage(group: SavedGroup?, artist: Boolean, ready: Boolean, back: () -> Unit, playAll: (shuffle: Boolean) -> Unit,
    row: @Composable LazyItemScope.(SavedEntry, Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    LazyColumn(Modifier.fillMaxSize(), state = rememberLazyListState(), contentPadding = PaddingValues(bottom = 24.dp + LocalUnderBars.current)) {
        item(key = "back", contentType = "back") {
            IconButton(onClick = back, modifier = Modifier.padding(start = 8.dp)
                .semantics { contentDescription = if (artist) "Back to artists" else "Back to albums" }) { MuonIcon("back") }
        }
        if (group == null) return@LazyColumn
        val count = "${artistSongCount(group.copies.size)} on this device"
        item(key = "header", contentType = "header") {
            if (artist) Row(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                SavedArtistPicture(group, large = true)
                Column(Modifier.weight(1f).padding(start = 16.dp)) {
                    Text(artistLabel(group.name), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Medium, maxLines = 3,
                        overflow = TextOverflow.Ellipsis, modifier = Modifier.semantics { heading() })
                    Text(count, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                }
            } else Column(Modifier.fillMaxWidth().padding(horizontal = 20.dp, vertical = 4.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                Artwork(group.cover, Modifier.widthIn(max = 280.dp).fillMaxWidth(0.62f).aspectRatio(1f).clip(RoundedCornerShape(32.dp)))
                Text(albumLabel(group.name), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Medium, maxLines = 3,
                    overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 16.dp).semantics { heading() })
                Text("${artistLabel(displayCredits(group.artist))} · $count", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant,
                    maxLines = 2, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
            }
        }
        item(key = "actions", contentType = "actions") { PlayAllButtons(ready && group.playable, playAll) }
        itemsIndexed(group.copies, key = { _, it -> it.ref.handle }, contentType = { _, _ -> "saved" }) { i, it -> row(it, i) }
    }
}
