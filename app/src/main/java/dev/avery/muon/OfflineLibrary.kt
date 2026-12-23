@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalSharedTransitionApi::class)

package dev.avery.muon

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** Where the lists were, kept by the caller so they outlive an open page and a trip to another tab. */
internal class OfflinePlaces(val songs: LazyListState, val albums: LazyListState, val artists: LazyListState, val bar: TopAppBarState)

/** [shown] is the list the copy stands in, which playing it queues. */
@Composable
internal fun LazyItemScope.OfflineRow(entry: SavedEntry, shown: List<SavedEntry>, index: Int, current: String?, playing: () -> Boolean, ready: Boolean,
    progress: Map<String, ActiveDownloadProgress>, actions: SavedActions, open: () -> Unit) {
    val isCurrent = current == entry.ref.handle
    SavedRow(entry, isCurrent, if (isCurrent) playing() else false, ready, groupPlace(index, shown.size),
        progress = progress[entry.ref.requestId], retryBlocked = actions.retryBlocker(entry.from),
        retry = if (entry.canRetry) ({ actions.retry(listOf(entry)) }) else null, marked = true,
        open = open, play = { actions.play(shown, entry) },
        modifier = Modifier.animateItem(fadeInSpec = motionMedium(), placementSpec = motionSpatial(), fadeOutSpec = motionShort()))
}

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
    actions: SavedActions, refresh: () -> Unit, reconnect: () -> Unit, open: String?, choose: (String?) -> Unit, backEnabled: Boolean, fromSearch: Boolean = false) {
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
    fun LazyItemScope.row(entry: SavedEntry, shown: List<SavedEntry>, index: Int) =
        OfflineRow(entry, shown, index, current, playing, ready, progress, actions) { details = entry to shown }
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
    val pages = rememberTransition(state, label = "offline page")
    SharedTransitionLayout {
    val shared = this
    val above = LocalAbovePage.current
    pages.AnimatedContent(Modifier.reachingUp(above), contentKey = { it.key },
        transitionSpec = { libraryPageTransform(shift, backGesture = peek.active) }) { shownPage ->
        val leaving = transition.targetState != EnterExitState.Visible
        val entering = !leaving && transition.currentState != transition.targetState
        // Not during a Back gesture, as in the online Library (BackPeek.active).
        CompositionLocalProvider(LocalSharedMotion provides if (peek.active) null else SharedMotion(shared, this)) {
        Box(Modifier.fillMaxSize().leaving(leaving)
            .then(if (peek.active) Modifier.peekPage(peek, shownPage, entering, direction) else Modifier).padding(top = above)) {
            if (shownPage != LibraryPage.Top) {
                val group = keptWhileLeaving(leaving, groups?.find(shownPage.groupKey()))
                SavedGroupPage(group, artist = shownPage is LibraryPage.Artist, ready, fromSearch, back = { choose(null) },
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
                        LibraryView.Albums -> SavedAlbums(groups?.albums, places.albums, settings, note, choose)
                        LibraryView.Artists -> SavedArtists(groups?.artists, places.artists, settings, note, choose)
                        else -> SavedSongs(items, library, places.songs, note, ready, cardUnavailable, actions, refresh,
                            query.takeIf { finding }, { query = it }) { entry, shown, index -> row(entry, shown, index) }
                    }
                }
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
internal fun OfflineNoteRow(note: OfflineNote, modifier: Modifier = Modifier) {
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

// [inset]: room the container already leaves, as in [SortBar].
private fun LazyListScope.noteItem(note: OfflineNote, inset: Dp = 0.dp) =
    item(key = "note", contentType = "note") { OfflineNoteRow(note, Modifier.padding(horizontal = 12.dp - inset, vertical = 6.dp)) }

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
private fun SavedAlbums(albums: List<SavedGroup>?, state: LazyListState, settings: LibrarySettings, note: OfflineNote, open: (String) -> Unit) =
    AlbumTiles(albums.orEmpty(), { it.key }, SavedGroup::albumFace, state, leadItems = if (albums != null) 2 else 1, lead = {
        noteItem(note, ALBUM_TILE_INSET)
        if (albums != null) item(key = "sort", contentType = "sort") {
            SortBar("${albums.size} ${if (albums.size == 1) "album" else "albums"}", AlbumOrder.entries, settings.albumOrder, { it.label }, ALBUM_TILE_INSET) {
                settings.chooseAlbumOrder(it)
            }
        }
    }) { open(it.key) }

@Composable
private fun SavedArtists(artists: List<SavedGroup>?, state: LazyListState, settings: LibrarySettings, note: OfflineNote, open: (String) -> Unit) =
    ArtistTiles(artists.orEmpty(), { it.key }, { it.name }, { it.copies.size }, state, podium = settings.artistOrder == ArtistOrder.MostSongs,
        picture = { artist, side, mask -> SavedArtistPicture(artist, side, mask.shape, mask) }, leadItems = if (artists != null) 2 else 1, lead = {
        noteItem(note, ARTIST_TILE_INSET)
        if (artists != null) item(key = "sort", contentType = "sort") {
            SortBar("${artists.size} ${if (artists.size == 1) "artist" else "artists"}", ArtistOrder.entries, settings.artistOrder, { it.label }, ARTIST_TILE_INSET) {
                settings.chooseArtistOrder(it)
            }
        }
    }) { open(it.key) }

@Composable
private fun SavedArtistPicture(artist: SavedGroup, side: Dp, shape: Shape, mask: ShapeMask? = null) {
    val cover = remember(artist) { artist.covers(1) }
    ArtistPicture(artist.key, artist.name, cover, side, sharedPicture(artistPictureKey(artist.key)), shape, mask)
}

// [group] is null while the copies are being read.
@Composable
private fun SavedGroupPage(group: SavedGroup?, artist: Boolean, ready: Boolean, fromSearch: Boolean, back: () -> Unit, playAll: (shuffle: Boolean) -> Unit,
    row: @Composable LazyItemScope.(SavedEntry, Int) -> Unit) {
    val playable = ready && group?.playable == true
    val count = group?.let { "${artistSongCount(it.copies.size)} on this device" }
    val buttons: @Composable (PaddingValues) -> Unit = { PlayAllButtons(playable, playAll, padding = it) }
    val copies: LazyListScope.() -> Unit = {
        itemsIndexed(group?.copies.orEmpty(), key = { _, it -> it.ref.handle }, contentType = { _, _ -> "saved" }) { i, it -> row(it, i) }
    }
    if (artist) ArtistFrame(group?.name.orEmpty(), count, playable, rememberLazyListState(), if (fromSearch) "Back to search" else "Back to artists", back, playAll,
        picture = { side -> if (group != null) SavedArtistPicture(group, side, artistShape(group.key)) }, buttons, copies)
    else AlbumFrame(group?.albumFace(), "", count.orEmpty(), playable, if (fromSearch) "Back to search" else "Back to albums", back, playAll, buttons, copies)
}
