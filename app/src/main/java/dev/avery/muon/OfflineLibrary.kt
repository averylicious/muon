@file:OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class, ExperimentalSharedTransitionApi::class)

package dev.avery.muon

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyItemScope
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlin.coroutines.cancellation.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** What the lists show and where they were, kept by the caller so both outlive an open page, another tab and a look at the live Library. */
internal class OfflinePlaces(val songs: LazyListState, val albums: LazyListState, val artists: LazyListState, val bar: TopAppBarState) {
    val listed = mutableStateOf<Worked<SavedShown>?>(null)
    val catalog = mutableStateOf<Worked<SavedCatalog>?>(null)
    val albumGroups = mutableStateOf<Worked<List<SavedGroup>?>?>(null)
    val artistGroups = mutableStateOf<Worked<List<SavedGroup>?>?>(null)
}

/** A [value] and the objects it was made [from]. */
internal class Worked<T>(private val from: List<Any?>, val value: T) {
    fun madeFrom(these: List<Any?>) = from.indices.all { from[it] === these[it] }
}

// Does [work] off the main thread, unless [kept] was made from the same objects. While a page shows, it keeps the last
// value until the next is ready; a page that opens never starts from an outdated one.
@Composable
private fun <T> workedOut(kept: MutableState<Worked<T>?>, vararg from: Any?, work: (checkpoint: () -> Unit) -> T): T? {
    val these = from.asList()
    val outdated = remember(kept) { kept.value?.takeUnless { it.madeFrom(these) } }
    LaunchedEffect(*from) {
        if (kept.value?.madeFrom(these) != true) kept.value = Worked(these, withContext(Dispatchers.Default) { val job = currentCoroutineContext(); work { job.ensureActive() } })
    }
    return kept.value?.takeIf { it !== outdated }?.value
}

@Composable
private fun listedSongs(places: OfflinePlaces, items: List<SavedEntry>, only: SavedFilter?, settings: LibrarySettings, locale: Locale): SavedShown? =
    workedOut(places.listed, items, only, settings.songOrder, locale) { checkpoint ->
        SavedShown(items, only, filterAndSortSaved(items, only, settings.songOrder, libraryCollator(locale), checkpoint))
    }

/** Has the songs in order before [OfflineLibrary] opens, which on a slow phone would otherwise stand still halfway into the switch. */
@Composable
internal fun PrepareOfflineSongs(library: SavedLibraryState, settings: LibrarySettings, places: OfflinePlaces) {
    listedSongs(places, (library as? SavedLibraryState.Ready)?.items.orEmpty(), only = null, settings, LocalLocale.current.platformLocale)
}

@Composable
internal fun rememberOfflinePlaces(): OfflinePlaces {
    val songs = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val albums = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val artists = rememberSaveable(saver = LazyListState.Saver) { LazyListState() }
    val bar = rememberSaveable(saver = TopAppBarState.Saver) { TopAppBarState(-Float.MAX_VALUE, 0f, 0f) }
    return remember(songs, albums, artists, bar) { OfflinePlaces(songs, albums, artists, bar) }
}

/** [shown] is the list the copy stands in, which playing it queues. */
@Composable
internal fun LazyItemScope.OfflineRow(entry: SavedEntry, shown: List<SavedEntry>, index: Int, current: String?, playing: () -> Boolean, ready: Boolean,
    progress: Map<String, ActiveDownloadProgress>, actions: SavedActions, arriving: Modifier = Modifier, open: () -> Unit) {
    fun plays(at: Int) = current != null && shown.getOrNull(at)?.ref?.handle == current
    val isCurrent = current == entry.ref.handle
    val arrival = LocalArrival.current
    // Its own fade on top of the arrival's would leave the list empty for longer.
    val arrives = remember { arrival?.resting == false }
    SavedRow(entry, isCurrent, if (isCurrent) playing() else false, ready, groupPlace(index, shown.size), beside = if (plays(index - 1)) 1 else if (plays(index + 1)) -1 else 0,
        progress = progress[entry.ref.requestId], retryBlocked = actions.retryBlocker(),
        retry = if (entry.canRetry) ({ actions.retry(listOf(entry)) }) else null,
        open = open, play = { actions.play(shown, entry) },
        modifier = Modifier.animateItem(fadeInSpec = if (arrives) null else motionMedium(), placementSpec = motionSpatial(), fadeOutSpec = motionShort()).then(arriving))
}

/** What the rows and pages do with copies; [play] queues the copies shown, from the one tapped. */
internal class SavedActions(val play: (shown: List<SavedEntry>, SavedEntry) -> Unit,
    val playAll: (shown: List<SavedEntry>, shuffle: Boolean) -> Unit, val remove: (SavedEntry) -> Unit,
    val retryBlocker: () -> String?, val retry: (List<SavedEntry>) -> Unit)

/**
 * Library over saved songs alone: chosen with [saved], or because Tauon can't be reached, which [note] then says.
 * [open] is the key of the [SavedGroup] whose page shows. [backEnabled] is false while something above the
 * page owns Back.
 */
@Composable
internal fun OfflineLibrary(library: SavedLibraryState, settings: LibrarySettings, places: OfflinePlaces, art: GroundArt,
    titled: Boolean, note: OfflineNote?, saved: SavedSwitch?, current: String?, playing: () -> Boolean, ready: Boolean, cardUnavailable: Boolean,
    actions: SavedActions, refresh: () -> Unit, reconnect: () -> Unit, open: String?, choose: (String?) -> Unit, backEnabled: Boolean, rise: MenuRise, fromSearch: Boolean = false) {
    val items = (library as? SavedLibraryState.Ready)?.items.orEmpty()
    val readable = library !is SavedLibraryState.Failed
    val locale = LocalLocale.current.platformLocale
    // Hoisted above the view switch so Songs, Albums and Artists survive switching without an empty frame.
    var only by rememberSaveable { mutableStateOf<SavedFilter?>(null) }
    val listed = listedSongs(places, items, only, settings, locale)
    val catalog = workedOut(places.catalog, items) { savedCatalog(items, it) }
    val albums = workedOut(places.albumGroups, catalog, settings.albumOrder, locale) { checkpoint -> catalog?.let { sortSavedAlbums(it, settings.albumOrder, libraryCollator(locale), checkpoint) } }
    val artists = workedOut(places.artistGroups, catalog, settings.artistOrder, locale) { checkpoint -> catalog?.let { sortSavedArtists(it, settings.artistOrder, libraryCollator(locale), checkpoint) } }
    val groups = remember(albums, artists) {
        val albumList = albums
        val artistList = artists
        if (albumList != null && artistList != null) SavedGroups(albumList, artistList) else null
    }
    val progress = rememberSavedProgress(items)
    var details by remember { mutableStateOf<Pair<SavedEntry, List<SavedEntry>>?>(null) }
    // Deleting a group's last copy leaves its page nothing to show.
    LaunchedEffect(groups, open, library) {
        if (open != null && library is SavedLibraryState.Ready && groups != null && groups?.find(open) == null) choose(null)
    }
    @Composable
    fun LazyItemScope.row(entry: SavedEntry, shown: List<SavedEntry>, index: Int, arriving: Modifier = Modifier) =
        OfflineRow(entry, shown, index, current, playing, ready, progress, actions, arriving) { details = entry to shown }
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
        Box((if (shownPage == LibraryPage.Top) Modifier else Modifier.swapPage()).fillMaxSize().leaving(leaving)
            .then(if (peek.active) Modifier.peekPage(peek, shownPage, entering, direction) else Modifier).padding(top = above)) {
            if (shownPage != LibraryPage.Top) {
                val group = keptWhileLeaving(leaving, groups?.find(shownPage.groupKey()))
                SavedGroupPage(group, artist = shownPage is LibraryPage.Artist, ready, fromSearch, back = { choose(null) },
                    playAll = { shuffle -> group?.let { actions.playAll(it.copies, shuffle) } }) { entry, index -> row(entry, group?.copies.orEmpty(), index) }
            } else {
                val view = offlineView(settings.view)
                LibraryTop(items.size, view, settings::choose,
                    // The note shows the asking; the pull's own spinner would sit on top of it.
                    refreshing = false, refresh = reconnect, bar = places.bar, titled = titled,
                    subtitle = savedSubtitle(items.size, away = note != null, cardOut = cardUnavailable), offline = true, art = art, views = OFFLINE_VIEWS,
                    // Songs already on screen move to their new places instead.
                    order = when (view) { LibraryView.Albums -> settings.albumOrder; LibraryView.Artists -> settings.artistOrder; else -> null },
                    saved = saved, ready = library !is SavedLibraryState.Ready || when (view) { LibraryView.Albums -> albums != null; LibraryView.Artists -> artists != null; else -> listed?.source === items && listed?.filter == only }) {
                    when (view) {
                        LibraryView.Albums -> SavedAlbums(albums, places.albums, settings, note, choose)
                        LibraryView.Artists -> SavedArtists(artists, places.artists, settings, note, choose)
                        else -> SavedSongs(items, listed?.entries.orEmpty(), listed?.source === items && listed?.filter == only,
                            only, { only = it }, library, places.songs, settings, note, ready, cardUnavailable, actions, refresh) { entry, shown, index -> row(entry, shown, index, arriving(places.songs, index)) }
                    }
                }
            }
        }
        }
    }
    }
    // Held here, as the sheet lets go of it before its Play runs.
    val opened = details
    SavedCopySheets(opened?.first, rise, ready, readable, progress, actions.retryBlocker,
        places = { entry -> groups?.placesOf(entry, except = open, choose).orEmpty() }, dismiss = { details = null },
        play = { entry -> actions.play(opened?.second ?: listOf(entry), entry) }, remove = actions.remove, retry = { actions.retry(listOf(it)) })
}

private fun SavedGroups.placesOf(entry: SavedEntry, except: String?, open: (String) -> Unit): List<SongPlace> {
    fun List<SavedGroup>.around() = filter { group -> group.key != except && group.copies.any { it.ref == entry.ref } }
    return albums.around().map { a -> albumPlace(a.name, a.copies.size, { open(a.key) }) { a.albumFace().cover to coverSeed(a.name, a.artist) } } +
        artists.around().map { a -> SongPlace(artistLabel(a.name), "Artist", true, { open(a.key) }) { SavedArtistPicture(a, 42.dp, artistShape(a.key)) } }
}

private fun LibraryPage.groupKey(): String? = when (this) {
    is LibraryPage.Artist -> artistKey
    is LibraryPage.Album -> albumKey
    else -> null
}

// [inset]: room the container already leaves, as in [SortBar].
private fun LazyListScope.noteItem(note: OfflineNote?, inset: Dp = 0.dp) {
    if (note != null) item(key = "note", contentType = "note") { OfflineNoteRow(note, Modifier.swapOwn().padding(horizontal = 12.dp - inset, vertical = 6.dp)) }
}

internal class SavedShown(val source: List<SavedEntry>, val filter: SavedFilter?, val entries: List<SavedEntry>)

@Composable
private fun SavedSongs(items: List<SavedEntry>, shown: List<SavedEntry>, settled: Boolean, only: SavedFilter?, chooseOnly: (SavedFilter?) -> Unit,
    library: SavedLibraryState, state: LazyListState, settings: LibrarySettings, note: OfflineNote?, ready: Boolean,
    cardUnavailable: Boolean, actions: SavedActions, refresh: () -> Unit,
    row: @Composable LazyItemScope.(SavedEntry, List<SavedEntry>, Int) -> Unit) {
    val order = settings.songOrder
    PulledList(state, shown.size, { i -> if (order == SongOrder.Title) shown.getOrNull(i)?.let { sectionLetter(it.title()) }.orEmpty() else placeIn(i) }) { modifier ->
    LazyColumn(modifier.fillMaxSize(), state = state, contentPadding = PaddingValues(bottom = 24.dp + LocalUnderBars.current)) {
        if (items.isNotEmpty()) item(key = "sort", contentType = "sort") {
            SortBar(null, SongOrder.entries, order, { it.label }, beside = {
                ShuffleAllButton(ready && (if (settled) shown else items).any { it.complete }) { actions.playAll(shown, true) }
            }, short = { it.short }, filter = { room -> SavedFilters(only, room, chooseOnly) }) { settings.chooseSongOrder(it) }
        }
        noteItem(note)
        savedNotices(library, cardUnavailable, items, actions, refresh)
        if (items.isEmpty()) {
            item(key = "empty") { SavedEmpty(busy = library is SavedLibraryState.Loading, failed = library is SavedLibraryState.Failed, away = note != null) }
            return@LazyColumn
        }
        // Not while the list is still being worked out for newly loaded copies.
        if (settled && shown.isEmpty()) item(key = "no-match") { SavedNoMatch { chooseOnly(null) } }
        else itemsIndexed(shown, key = { _, it -> it.ref.handle }, contentType = { _, _ -> "saved" }) { i, it -> row(it, shown, i) }
    }
    }
}

// Tapping the chosen one again shows every song.
@Composable
private fun SavedFilters(chosen: SavedFilter?, modifier: Modifier, choose: (SavedFilter?) -> Unit) =
    Row(modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        SavedFilter.entries.forEach { one ->
            ToggleButton(checked = chosen == one, onCheckedChange = { choose(one.takeIf { on -> on != chosen }) },
                colors = ToggleButtonDefaults.colors(containerColor = MaterialTheme.colorScheme.secondaryContainer,
                    contentColor = MaterialTheme.colorScheme.onSecondaryContainer),
                contentPadding = PaddingValues(horizontal = 14.dp)) { Text(one.label, maxLines = 1, softWrap = false) }
        }
    }

@Composable
private fun SavedAlbums(albums: List<SavedGroup>?, state: LazyListState, settings: LibrarySettings, note: OfflineNote?, open: (String) -> Unit) =
    AlbumTiles(albums.orEmpty(), { it.key }, SavedGroup::albumFace, { it.copies.size }, state, byLetter = settings.albumOrder == AlbumOrder.Title, leadItems = 1 + listOfNotNull(note).size, lead = {
        item(key = "sort", contentType = "sort") {
            SortBar(albums?.let { "${it.size} ${if (it.size == 1) "album" else "albums"}" }, AlbumOrder.entries, settings.albumOrder, { it.label }, ALBUM_TILE_INSET, short = { it.short }) {
                settings.chooseAlbumOrder(it)
            }
        }
        noteItem(note, ALBUM_TILE_INSET)
    }) { open(it.key) }

@Composable
private fun SavedArtists(artists: List<SavedGroup>?, state: LazyListState, settings: LibrarySettings, note: OfflineNote?, open: (String) -> Unit) =
    ArtistTiles(artists.orEmpty(), { it.key }, { it.name }, { it.copies.size }, state, podium = settings.artistOrder == ArtistOrder.MostSongs, byLetter = settings.artistOrder == ArtistOrder.Name,
        picture = { artist, side, mask -> SavedArtistPicture(artist, side, mask.shape, mask) }, leadItems = 1 + listOfNotNull(note).size, lead = {
        item(key = "sort", contentType = "sort") {
            SortBar(artists?.let { "${it.size} ${if (it.size == 1) "artist" else "artists"}" }, ArtistOrder.entries, settings.artistOrder, { it.label }, ARTIST_TILE_INSET, short = { it.short }) {
                settings.chooseArtistOrder(it)
            }
        }
        noteItem(note, ARTIST_TILE_INSET)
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
    val count = group?.let { "${artistSongCount(it.copies.size)} offline" }
    val buttons: @Composable (PaddingValues) -> Unit = { PlayAllButtons(playable, playAll, padding = it) }
    val copies: LazyListScope.() -> Unit = {
        itemsIndexed(group?.copies.orEmpty(), key = { _, it -> it.ref.handle }, contentType = { _, _ -> "saved" }) { i, it -> row(it, i) }
    }
    if (artist) ArtistFrame(group?.name.orEmpty(), count, playable, rememberLazyListState(), if (fromSearch) "Back to search" else "Back to artists", back, playAll,
        picture = { side -> if (group != null) SavedArtistPicture(group, side, artistShape(group.key)) }, buttons, copies)
    else AlbumFrame(group?.albumFace(), "", listOfNotNull(count), playable, if (fromSearch) "Back to search" else "Back to albums", back, playAll, buttons = buttons, songs = copies)
}
