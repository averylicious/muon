package dev.avery.muon

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.platform.LocalLayoutDirection
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.blur.BlurRadiusSpec
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLocale
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaController
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.math.roundToInt

/** Now Playing is not a tab but an overlay over them, so opening it keeps the tab underneath. */
private enum class Tab { Library, Search, Settings }

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun MuonApp(player: MediaController?, controllerError: String?, model: LibraryModel = viewModel(),
    darkTheme: Boolean = androidx.compose.foundation.isSystemInDarkTheme()) {
    val appearance = rememberAppearanceSettings()
    MuonTheme(darkTheme = darkTheme, dynamicColor = appearance.palette == PaletteChoice.MaterialYou,
        blackSurfaces = useBlackSurfaces(appearance.amoled, darkTheme)) {
        val colors = MaterialTheme.colorScheme
        var tab by rememberSaveable { mutableStateOf(Tab.Library) }
        // A boolean rather than a navigation library: the player sits above whichever tab is showing.
        var playerOpen by rememberSaveable { mutableStateOf(false) }
        var playerView by rememberSaveable { mutableStateOf(PlayerView.Cover) }
        LaunchedEffect(playerOpen) { if (!playerOpen) playerView = PlayerView.Cover }
        // Opened from Settings while Tauon is reachable; offline, the saved copies are the library.
        var savedOpen by rememberSaveable { mutableStateOf(false) }
        val library = rememberLibrarySettings()
        val context = LocalContext.current
        // Saved storage opens at launch; saves left unfinished by an earlier process stay stopped (RetainedDownloadIndex).
        LaunchedEffect(Unit) {
            try { OfflineStore.await(context); OfflineStore.resume(context) }
            catch(cancelled:kotlinx.coroutines.CancellationException) { throw cancelled }
            catch(_:Exception) { /* StorageGroup/ConnectScreen expose the process-sticky failure. */ }
        }
        val scope = rememberCoroutineScope()
        val snackbar = remember { SnackbarHostState() }
        val queueNotices = remember(scope, snackbar) { QueueNotices(scope, snackbar) }
        val loudnessNotices = remember { LoudnessNoticeHistory() }
        var loudnessDetails by remember { mutableStateOf(false) }
        val loudnessPlayback = PlaybackLoudness.current
        LaunchedEffect(loudnessPlayback) {
            if (!loudnessNotices.shouldShow(loudnessPlayback)) return@LaunchedEffect
            // Queued behind any snackbar on show, so it never replaces an Undo.
            val result = snackbar.showSnackbar("No ReplayGain tags for this song.", actionLabel = "Details",
                duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) loudnessDetails = true
        }
        // Which playlist is open is about this sitting, not a preference. It is saved with the
        // server it was chosen on, so it survives rotation but never crosses servers, and a
        // refresh that removes or empties it forgets it rather than leaving it to reappear.
        var openOrigin by rememberSaveable { mutableStateOf<String?>(null) }
        var openId by rememberSaveable { mutableStateOf<String?>(null) }
        var artistOrigin by rememberSaveable { mutableStateOf<String?>(null) }
        var artistKey by rememberSaveable { mutableStateOf<String?>(null) }
        // Only a title for the page while it waits for the grouping; never used to find the artist.
        var artistName by rememberSaveable { mutableStateOf<String?>(null) }
        var albumOrigin by rememberSaveable { mutableStateOf<String?>(null) }
        var albumKey by rememberSaveable { mutableStateOf<String?>(null) }
        // Its title only names the page while it waits.
        var albumTitle by rememberSaveable { mutableStateOf<String?>(null) }
        // Where each library list was, and how far the greeting had folded, held here so they outlive an
        // open page and a trip to another tab. The views share one fold, so every list is kept: keeping only
        // some would leave one back at its top under a folded greeting. Disconnecting starts them afresh, so
        // another server's library never opens part-way down.
        var songList by rememberSaveable(stateSaver = LazyListState.Saver) { mutableStateOf(LazyListState()) }
        var artistList by rememberSaveable(stateSaver = LazyListState.Saver) { mutableStateOf(LazyListState()) }
        var playlistList by rememberSaveable(stateSaver = LazyListState.Saver) { mutableStateOf(LazyListState()) }
        // The open artist's page keeps its place while one of its albums is open; another artist starts at the top.
        val artistPageList = rememberSaveable(artistKey, saver = LazyListState.Saver) { LazyListState() }
        var albumGrid by rememberSaveable(stateSaver = LazyGridState.Saver) { mutableStateOf(LazyGridState()) }
        var libraryBar by rememberSaveable(stateSaver = TopAppBarState.Saver) { mutableStateOf(TopAppBarState(
            initialHeightOffsetLimit = -Float.MAX_VALUE, initialHeightOffset = 0f, initialContentOffset = 0f)) }
        // Ignore the initial effect after recreation: the saveable lists already hold their places.
        // Only a real online/offline boundary starts all top-level views and their header afresh.
        var browsingOffline by remember(model) { mutableStateOf(model.offline) }
        LaunchedEffect(model, model.offline) {
            if (browsingOffline == model.offline) return@LaunchedEffect
            browsingOffline = model.offline
            songList = LazyListState(); artistList = LazyListState(); playlistList = LazyListState()
            albumGrid = LazyGridState()
            libraryBar = TopAppBarState(-Float.MAX_VALUE, 0f, 0f)
        }
        var query by rememberSaveable { mutableStateOf("") }
        val recentSearches = rememberRecentSearches()
        // Whether the open library page was opened from Search, which Back then returns to.
        var openedFromSearch by rememberSaveable { mutableStateOf(false) }
        // The search bar's expansion, kept here so a page opened from the results comes back to them.
        var searchOpen by rememberSaveable { mutableStateOf(false) }
        // The controller as it is now, for callbacks that outlive the composition that made them.
        val currentPlayer by rememberUpdatedState(player)
        val playback = rememberPlayback(player)
        // Without the fields Play and Pause change, so a toggle recomposes only the places that read
        // playback.ui themselves rather than the whole app.
        val song by remember(playback) { derivedStateOf(structuralEqualityPolicy()) { playback.ui.withoutPlayState() } }
        val position = remember(playback) { { playback.position } }
        // Read through a lambda so a player event reaches a gesture already in progress, without
        // waiting for a recomposition to carry the new value down.
        val revision = remember(playback) { { playback.revision } }
        // One object per library snapshot: the tracks everything lists, and the identity artist
        // grouping is keyed and checked on.
        val snapshot = remember(model.playlists, model.tracksByPlaylist) { LibrarySnapshot(model.allTracks) }
        val all = snapshot.tracks
        // Which song each artwork address names, published before any of this library's artwork
        // loads, so a picture kept on disk is only ever shown for the song it was stored for.
        val identities = remember(snapshot, model.endpoint) {
            model.endpoint?.let { artworkIdentities(it, all) } ?: emptyMap()
        }
        SideEffect { ArtworkIdentities.publish(identities) }
        // Offline, the saved copies show with or without a known server.
        val connected = model.endpoint != null || model.offline
        val origin = model.endpoint?.origin
        // Grouped off the main thread, once per library snapshot. Keyed on the same snapshot identity that
        // decides whether the groups still apply, so every snapshot the guard would refuse starts its own
        // grouping, and a newer one cancels an unfinished one.
        var artistGroups by remember { mutableStateOf<ArtistGroups?>(null) }
        var albumGroups by remember { mutableStateOf<AlbumGroups?>(null) }
        var groupBrowse by remember { mutableStateOf<EmptyQueryBrowse?>(null) }
        LaunchedEffect(snapshot, origin) {
            val grouping = origin ?: run { artistGroups = null; albumGroups = null; groupBrowse = null; return@LaunchedEffect }
            // A new snapshot already hides the old groups. Drop their retained graph now, rather
            // than keeping it throughout replacement work. Superseded CPU loops must observe cancel.
            artistGroups = null; albumGroups = null; groupBrowse = null
            val (grouped, albumsGrouped, browse) = withContext(Dispatchers.Default) {
                val job = currentCoroutineContext()
                val check = { job.ensureActive() }
                val artistsGrouped = groupArtists(snapshot.tracks, check)
                val albumsGrouped = groupAlbums(snapshot.tracks, check)
                Triple(artistsGrouped, albumsGrouped,
                    topArtists(artistsGrouped, checkpoint = check) to newestAlbums(albumsGrouped, checkpoint = check))
            }
            val owner = ArtistGroups(grouping, snapshot, grouped)
            artistGroups = owner
            albumGroups = AlbumGroups(grouping, snapshot, albumsGrouped)
            groupBrowse = EmptyQueryBrowse(owner, browse.first, browse.second)
        }
        // The raw current groups, which validate saved pages and selections.
        val artists = currentArtists(artistGroups, origin, snapshot)
        val albums = currentAlbums(albumGroups, origin, snapshot)
        val artistSource = artistGroups?.takeIf { artists != null }
        val albumSource = albumGroups?.takeIf { albums != null }
        // The chosen orders are sorted on a worker, each tagged with what it was sorted from. A changed
        // snapshot, server, order or locale hides the old order in this same composition; the effect then
        // drops it, and a newer request cancels an unfinished sort. Null is loading.
        val locale = LocalLocale.current.platformLocale
        val songKey = SongProjectionKey(snapshot, origin, library.songOrder, locale)
        var songProjection by remember { mutableStateOf<Projection<SongProjectionKey, List<TauonTrack>>?>(null) }
        LaunchedEffect(songKey) { songProjection = null; songProjection = projectSongs(songKey) }
        val songs = songProjection.current(songKey)
        val artistOrderKey = artistSource?.let { ArtistProjectionKey(it, library.artistOrder, locale) }
        var artistProjection by remember { mutableStateOf<Projection<ArtistProjectionKey, List<LibraryArtist>>?>(null) }
        LaunchedEffect(artistOrderKey) {
            artistProjection = null
            artistProjection = projectArtists(artistOrderKey ?: return@LaunchedEffect)
        }
        val sortedArtists = artistOrderKey?.let { artistProjection.current(it) }
        val albumOrderKey = albumSource?.let { AlbumProjectionKey(it, library.albumOrder, locale) }
        var albumProjection by remember { mutableStateOf<Projection<AlbumProjectionKey, List<LibraryAlbum>>?>(null) }
        LaunchedEffect(albumOrderKey) {
            albumProjection = null
            albumProjection = projectAlbums(albumOrderKey ?: return@LaunchedEffect)
        }
        val albumView = albumOrderKey?.let { key -> albumProjection?.takeIf { it.owner == key } }
        val sortedAlbums = albumView?.value
        val playingId = trackIdFromMediaId(song.item?.mediaId, origin)
        // Read from the library: the player's item doesn't say whether Tauon has lyrics.
        val playingTrack = remember(playingId, snapshot) { playingId?.let { id -> snapshot.tracks.firstOrNull { it.id == id } } }
        // A saved copy has no library row; its lyrics are the ones kept with it.
        val playingMediaId = song.item?.mediaId
        val savedLyricsKept by produceState(false, playingMediaId) {
            value = false
            val id = playingMediaId?.takeIf { isSavedHandle(it) } ?: return@produceState
            value = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                runCatching { OfflineStore.hasSavedLyrics(id) }.getOrDefault(false)
            }
        }
        val playingLyrics = playingTrack?.hasLyrics == true || savedLyricsKept
        // Jump back in: each album is remembered as a song from it starts, for the server it came from.
        LaunchedEffect(playingId, origin, snapshot) {
            val server = origin ?: return@LaunchedEffect
            val track = playingId?.let { id -> snapshot.tracks.firstOrNull { it.id == id } } ?: return@LaunchedEffect
            if (track.album.isNotBlank()) library.played(server, albumKey(track))
        }
        val recent = remember(albums, origin, library.recentOrigin, library.recentAlbums) {
            if (albums != null && origin != null && origin == library.recentOrigin) recentAlbums(library.recentAlbums, albums)
            else emptyList()
        }
        // Off the main thread and debounced, because filtering a large library would stall typing; hoisted
        // here so results survive a trip to another tab. Reset at once when the library changes: never offer
        // old server track IDs while the replacement library's search is still debouncing.
        val search by key(snapshot, origin) {
            produceState(SearchResults(), query, artistSource, albumView) {
                value = runSearch(value, query, all, artistSource, albumView, { value = it })
            }
        }
        // Only from the sources now current: a newer grouping or album order hides older matches.
        val foundArtists = if (artistSource != null && search.artistSource === artistSource) search.artists else emptyList()
        val foundAlbums = if (albumView != null && search.albumSource === albumView) search.albums else emptyList()
        // Kept here so Back from a page opened from the results finds them where they were; a new
        // search starts from its top. Groups or an order arriving later keep the same completed query.
        val searchList = rememberSaveable(search.completed, saver = LazyListState.Saver) { LazyListState() }
        val browse = groupBrowse?.takeIf { artistSource != null && it.groups === artistSource }
        val browseArtists = browse?.artists.orEmpty()
        val browseAlbums = browse?.albums.orEmpty()
        // An endpoint is set by a load, even a partial one, or by the offline fallback, whose playlists are
        // empty. Either way it is both the server's identity and the signal that a saved selection can be judged.
        val selection = storedSelection(openOrigin, openId, origin, model.playlists)
        val openList = if (selection == StoredSelection.Open) openPlaylist(openId, model.playlists) else null
        if (selection == StoredSelection.Discard) {
            // Cleared as soon as there is a library to judge against, so Back has nothing phantom
            // to unwind and the identifier cannot come back to life on a later refresh.
            LaunchedEffect(openOrigin, openId, origin) { openOrigin = null; openId = null }
        }
        val artistSelection = storedArtist(artistOrigin, artistKey, origin, artists)
        val openArtist = if (artistSelection == StoredSelection.Open)
            artists?.firstOrNull { it.key == artistKey } else null
        val artistPage = artistPageShown(artistSelection, connected)
        fun closeArtist() { artistOrigin = null; artistKey = null; artistName = null }
        if (artistSelection == StoredSelection.Discard) {
            LaunchedEffect(artistOrigin, artistKey, origin) { closeArtist() }
        }
        val albumSelection = storedAlbum(albumOrigin, albumKey, origin, albums)
        val openAlbum = if (albumSelection == StoredSelection.Open) albums?.firstOrNull { it.key == albumKey } else null
        val albumPage = artistPageShown(albumSelection, connected)
        fun closeAlbum() { albumOrigin = null; albumKey = null; albumTitle = null }
        if (albumSelection == StoredSelection.Discard) {
            LaunchedEffect(albumOrigin, albumKey, origin) { closeAlbum() }
        }
        // Closes an overlay whose queue was emptied. Reads the controller directly, because the snapshot
        // above can still be the empty one for a frame after a controller reconnects.
        LaunchedEffect(player, song.item) {
            if (overlayShouldClose(player != null, player?.currentMediaItem != null)) {
                playerOpen = false
            }
        }
        val overlayOpen = connected && playerOpen && song.item != null
        val playerShown = overlayOpen
        // The player's one vertical position, held outside its composition so it outlives the
        // closing animation. Opening and closing drive it from the logical state; progress never
        // decides where Back goes.
        val sheet = rememberPlayerSheet(openAtStart = overlayOpen)
        // Growing out of the mini player changes how far the player's edge travels.
        val morph = remember(sheet) { PlayerMorph(sheet).also { m -> sheet.morphTravel = { m.travel() } } }
        val topInset = WindowInsets.safeDrawing.getTop(LocalDensity.current).toFloat()
        SideEffect { morph.topInset = topInset }
        // Re-presents the logical state whenever it changes and whenever a preview from the mini player
        // ends. A preview that opened the player ends in the same event, so the sheet carries on from where
        // the finger left it; every other ending leaves the player closed, so the sheet is put away. Keyed
        // on completed previews as well, because a preview can begin and end before any frame sees it
        // running, and a flag that flipped and flipped back would leave the keys unchanged.
        val turn = sheet.turn
        LaunchedEffect(overlayOpen, turn.previewing, turn.completions) {
            if (!turn.previewing) sheet.present(overlayOpen)
        }
        // Only a detail that is actually on screen takes a Back press. Both handlers read this one
        // decision, so they cannot disagree about where Back goes.
        val target = backTarget(connected, overlayOpen,
            onLibraryTab = tab == Tab.Library, playlistOpen = openList != null || artistPage || albumPage,
            playerViewShown = playerView != PlayerView.Cover)
        // Leaves the library page on show: an album opened from an artist's page goes back to that
        // page; anything else goes to the top, or back to Search if it was opened from there.
        fun closePage() {
            if (albumPage && artistPage) { closeAlbum(); return }
            openOrigin = null; openId = null; closeArtist(); closeAlbum()
            if (openedFromSearch) { openedFromSearch = false; tab = Tab.Search }
        }
        // Open a page over a fresh Library. Only Search supplies a Search return destination;
        // the player can also open it from Settings, which must not invent a Search history.
        fun openFromOtherTab(open: () -> Unit) {
            openOrigin = null; openId = null; closeArtist(); closeAlbum()
            open(); openedFromSearch = tab == Tab.Search; tab = Tab.Library
        }
        fun goBack() {
            when (target) {
                BackTarget.PlayerView -> playerView = PlayerView.Cover
                BackTarget.Player -> playerOpen = false
                BackTarget.Tab -> tab = Tab.Library
                BackTarget.Playlist -> closePage()
                BackTarget.None -> Unit
            }
        }
        BackHandler(target != BackTarget.None) { goBack() }
        // Saved copies over Settings: Back closes them first, unless the player is over them.
        BackHandler(savedOpen && tab == Tab.Settings && !overlayOpen) { savedOpen = false }
        // While the finger is carrying a closed player up, Back cancels that and nothing else: the
        // library underneath is hidden by the rising player and must not be navigated. Registered
        // after the app's own handler, so the dispatcher gives it the press while it is enabled.
        BackHandler(sheet.previewing) { sheet.endPreview() }
        fun startQueue(list: List<TauonTrack>, track: TauonTrack, sourceKey: String, selectedIndex: Int? = null) {
            val endpoint = model.endpoint ?: return
            val original = player ?: return
            val plan = prepareLiveQueue(list, endpoint, track.id, selectedIndex = selectedIndex) ?: return
            model.activeQueueOrigin = LiveQueueOrigin.from(sourceKey, list, plan)
            original.setMediaItems(plan.items, plan.startIndex, 0L)
            original.prepare(); original.play()
        }
        // An album's Play and Shuffle.
        fun playAll(list: List<TauonTrack>, shuffle: Boolean, sourceKey: String) {
            val endpoint = model.endpoint ?: return
            val original = player ?: return
            val plan = prepareLiveQueue(list, endpoint) ?: return
            model.activeQueueOrigin = LiveQueueOrigin.from(sourceKey, list, plan)
            original.shuffleModeEnabled = shuffle
            original.setMediaItems(plan.items, if (shuffle) plan.items.indices.random() else 0, 0L)
            original.prepare(); original.play()
        }
        // Saved copies play from their own list, each by its exact handle, cache-only; the queue is the
        // complete copies in the order shown, starting from the one chosen.
        fun applySavedQueue(plan: SavedQueuePlan) {
            if (player == null) return
            model.activeQueueOrigin = null
            player.setMediaItems(plan.items, plan.startIndex, 0L)
            player.prepare(); player.play()
        }
        fun playSaved(shown: List<SavedEntry>, entry: SavedEntry) {
            // A copy whose details stayed open after the search changed plays on its own.
            (prepareSavedQueue(shown, entry.ref) ?: prepareSavedQueue(listOf(entry), entry.ref))?.let(::applySavedQueue)
        }
        fun playAllSaved(shown: List<SavedEntry>, shuffle: Boolean) {
            val original = player ?: return
            val plan = prepareSavedPlayAll(shown) { if (shuffle) kotlin.random.Random.nextInt(it) else 0 } ?: return
            original.shuffleModeEnabled = shuffle
            applySavedQueue(plan)
        }
        fun removeSaved(entry: SavedEntry) = OfflineStore.removeSaved(context, entry.ref)
        // Retry save matches each copy to the live library first (SavedRetry.kt), so it needs that library loaded.
        val retryEndpoint = model.endpoint.takeIf { !model.offline }
        val retryReady = !model.busy && all.isNotEmpty()
        fun retryBlockerFor(from: String?) = savedRetryBlocker(from, retryEndpoint, retryReady)
        fun retrySaved(entries: List<SavedEntry>) {
            val endpoint = retryEndpoint ?: return
            if (!retryReady || entries.isEmpty()) return
            val live = all
            scope.launch {
                val matches = withContext(Dispatchers.Default) { matchRetryTracks(entries, endpoint, live) }
                val pairs = entries.zip(matches).mapNotNull { (entry, match) -> (match as? RetryMatch.Matched)?.let { entry.ref to it.track } }
                OfflineStore.retry(context, endpoint, pairs, skippedChanged = matches.count { it == RetryMatch.Changed })
            }
        }
        val savedShown = (model.offline && tab == Tab.Library) || (savedOpen && tab == Tab.Settings)
        SaveBatchCleanup()
        // Opening the list picks up a card put back in; background download/played changes coalesce and reload quietly.
        LaunchedEffect(savedShown) { if (savedShown) model.refreshSaved() }
        LaunchedEffect(Unit) {
            snapshotFlow { Triple(DownloadMarks.revision, DownloadMarks.bytes, PlayedCacheState.used) }
                .drop(1).collect { model.savedLibrary.refresh(quiet = true) }
        }
        val savedLibrary by model.savedLibrary.state.collectAsState()
        val savedCardUnavailable = remember(savedShown, savedLibrary) { OfflineStore.current()?.card?.available() == false }
        val completeSaved = remember(savedLibrary) {
            (savedLibrary as? SavedLibraryState.Ready)?.let { completeSavedByOrigin(it.items) } ?: emptyMap()
        }
        val currentHasSavedCopy = song.item?.mediaId?.let { !isSavedHandle(it) && completeSaved.containsKey(it) } == true
        val errorTracker = remember { PlaybackBannerTracker(SystemClock::uptimeMillis) }
        var errorBanner by remember { mutableStateOf<PlaybackBannerState>(PlaybackBannerState.Hidden) }
        var homeErrorNotified by remember { mutableStateOf(false) }
        var bannerTick by remember { mutableIntStateOf(0) }
        var swappedOriginals by remember { mutableStateOf<Map<String, MediaItem>>(emptyMap()) }
        var swappedEndpoint by remember { mutableStateOf<ServerEndpoint?>(null) }
        var tauonBackForSwap by remember { mutableStateOf(false) }

        fun switchQueueToSavedCopies() {
            val p = player ?: return
            val items = List(p.mediaItemCount) { p.getMediaItemAt(it) }
            val currentIdx = p.currentMediaItemIndex
            val plan = planQueueSwitchToSaved(items, completeSaved)
            if (plan.replacements.isEmpty()) return
            swappedEndpoint = endpointForLiveItem(p.currentMediaItem, model.endpoint)
            swappedOriginals = swappedOriginals + plan.originalsByOccurrence
            tauonBackForSwap = false
            val pos = p.currentPosition.coerceAtLeast(0L)
            for ((idx, savedItem) in plan.replacements) {
                if (idx != currentIdx) p.replaceMediaItem(idx, savedItem)
            }
            plan.replacements[currentIdx]?.let { currentSaved ->
                errorBanner = errorTracker.clear()
                homeErrorNotified = false
                p.replaceMediaItem(currentIdx, currentSaved)
                if (pos > 0L) p.seekTo(currentIdx, pos)
                p.prepare()
                p.play()
            }
        }

        fun restoreSwappedQueueItems() {
            val p = player ?: return
            if (swappedOriginals.isEmpty()) return
            val items = List(p.mediaItemCount) { p.getMediaItemAt(it) }
            val plan = planQueueRestoreToStreams(items, p.currentMediaItemIndex, swappedOriginals)
            for ((idx, original) in plan.replacements) p.replaceMediaItem(idx, original)
            swappedOriginals = plan.remainingOriginals
            if (swappedOriginals.isEmpty()) { swappedEndpoint = null; tauonBackForSwap = false }
        }

        LaunchedEffect(tauonBackForSwap, song.item?.mediaId, song.occurrenceKey, playback.revision) {
            if (tauonBackForSwap && swappedOriginals.isNotEmpty()) restoreSwappedQueueItems()
        }
        LaunchedEffect(song.error, song.occurrenceKey, playerShown) {
            val err = song.error
            when {
                err != null -> {
                    if (savedLibrary !is SavedLibraryState.Ready) model.refreshSaved()
                    errorBanner = errorTracker.onPlayerError(err, playerShown)
                }
                !errorTracker.awaitingRecoveryTransition && errorBanner is PlaybackBannerState.Error -> {
                    errorBanner = errorTracker.clear()
                    homeErrorNotified = false
                }
            }
        }
        LaunchedEffect(playerShown) {
            if (playerShown) errorBanner = errorTracker.onNowPlayingVisible()
        }
        // Observed in a flow so Play/Pause never recomposes MuonApp's root scope.
        LaunchedEffect(playback) {
            snapshotFlow { playback.ui.playing }.collect { playing ->
                if (playing) {
                    if (errorBanner !is PlaybackBannerState.Hidden) errorBanner = errorTracker.clear()
                    homeErrorNotified = false
                }
            }
        }
        LaunchedEffect(errorBanner, bannerTick) {
            when (val b = errorBanner) {
                is PlaybackBannerState.Error -> {
                    if (!errorTracker.awaitingRecoveryTransition) return@LaunchedEffect
                    val wait = (b.shownAtMs + ERROR_CARD_MIN_VISIBLE_MS - SystemClock.uptimeMillis()).coerceAtLeast(0L)
                    if (wait > 0L) delay(wait)
                    errorBanner = errorTracker.advance()
                }
                is PlaybackBannerState.Recovered -> {
                    val wait = (b.shownAtMs + RECOVERY_BANNER_DISMISS_MS - SystemClock.uptimeMillis()).coerceAtLeast(0L)
                    if (wait > 0L) delay(wait)
                    errorBanner = errorTracker.advance()
                }
                PlaybackBannerState.Hidden -> Unit
            }
        }
        LaunchedEffect(song.error, song.occurrenceKey, playerShown) {
            val err = song.error ?: return@LaunchedEffect
            if (playerShown) return@LaunchedEffect
            homeErrorNotified = true
            val result = snackbar.showSnackbar(err.title, actionLabel = "Retry", duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) {
                errorBanner = errorTracker.clear()
                homeErrorNotified = false
                player?.prepare()
                player?.play()
            }
        }
        val latestPlayerShown by rememberUpdatedState(playerShown)
        val latestSongError by rememberUpdatedState(song.error)
        val latestSwappedOriginals by rememberUpdatedState(swappedOriginals)
        val probeEndpoint = remember(song.error, song.item?.mediaId, model.endpoint, swappedEndpoint, swappedOriginals, tauonBackForSwap) {
            when {
                song.error?.kind == PlaybackErrorKind.Network -> endpointForLiveItem(song.item, model.endpoint)
                swappedOriginals.isNotEmpty() && !tauonBackForSwap -> swappedEndpoint ?: model.endpoint
                else -> null
            }
        }
        LaunchedEffect(probeEndpoint, player) {
            val target = probeEndpoint ?: return@LaunchedEffect
            val wake = Channel<Unit>(Channel.CONFLATED)
            val netJob = launch { lanNetworkChanges(context).collect { wake.trySend(Unit) } }
            try {
                var attempt = 0
                while (true) {
                    val delayMs = probeBackoffMs(attempt++)
                    withTimeoutOrNull(delayMs) { wake.receive() }
                    if (!localNetworkGranted(context)) continue
                    if (!probeTauonReachable(target)) continue
                    // Auto-retry never starts sound: prepare paused and let the user press Play.
                    if (latestSongError?.kind == PlaybackErrorKind.Network) {
                        val hold = errorTracker.onAutoRecovered()
                        errorBanner = errorTracker.state
                        if (hold != null) bannerTick++
                        player?.playWhenReady = false
                        player?.prepare()
                        if (!latestPlayerShown && homeErrorNotified) {
                            homeErrorNotified = false
                            scope.launch { snackbar.showSnackbar("Back on Tauon", duration = SnackbarDuration.Short) }
                        }
                    }
                    if (latestSwappedOriginals.isNotEmpty()) {
                        tauonBackForSwap = true
                        restoreSwappedQueueItems()
                    }
                    break
                }
            } finally {
                netJob.cancel()
                wake.close()
            }
        }
        // Not saved: a sheet is a passing choice, and a rotation that closes it loses nothing.
        var actionTrack by remember { mutableStateOf<TauonTrack?>(null) }
        // The list the panel's song was opened from, so its Play starts that list as a tap on the row does.
        var actionList by remember { mutableStateOf<List<TauonTrack>>(emptyList()) }
        var actionSourceKey by remember { mutableStateOf("") }
        // Opened from Now Playing's ⋮: going to an album or artist closes the player first.
        var actionFromPlayer by remember { mutableStateOf(false) }
        // Android 17's local network permission (LocalNetwork.kt): asked for in context, from Connect or
        // the library's card. Once Android stops showing the prompt, the same button opens Settings;
        // coming back with access granted connects.
        val activity = LocalActivity.current
        val askLocalNetwork = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
            LocalNetworkState.granted = granted
            LocalNetworkState.denied = !granted
            // With no address yet (Connect screen's Allow), the grant starts discovery instead.
            if (granted && model.address.isNotBlank()) model.connect()
        }
        fun allowLocalNetwork() {
            val rationale = activity?.let { ActivityCompat.shouldShowRequestPermissionRationale(it, ACCESS_LOCAL_NETWORK) } ?: false
            when (localNetworkAsk(LocalNetworkState.denied, rationale)) {
                LocalNetworkAsk.Ask -> askLocalNetwork.launch(ACCESS_LOCAL_NETWORK)
                LocalNetworkAsk.OpenSettings -> context.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.fromParts("package", context.packageName, null)))
            }
        }
        LifecycleResumeEffect(Unit) {
            val now = localNetworkGranted(context)
            val was = LocalNetworkState.granted
            LocalNetworkState.granted = now
            if (now && !was && model.address.isNotBlank()) model.connect()
            onPauseOrDispose { }
        }
        // Said once per limit: nothing is lost, since the oldest songs make room, but a bigger limit keeps more.
        val cacheIsFull = cacheFull(PlayedCacheState.used, PlayedCacheState.limit)
        LaunchedEffect(cacheIsFull) {
            if (!cacheIsFull) return@LaunchedEffect
            val limit = PlayedCacheState.limit
            val prefs = context.getSharedPreferences("storage", android.content.Context.MODE_PRIVATE)
            if (prefs.getLong("fullNoticed", 0L) == limit) return@LaunchedEffect
            prefs.edit().putLong("fullNoticed", limit).apply()
            val result = snackbar.showSnackbar("Played-song cache full (${formatBytes(limit)}). Oldest songs will be removed.",
                actionLabel = "Settings", duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) tab = Tab.Settings
        }
        // The shuffle order keeps Play next straight after the playing song, and Add to queue at the end,
        // with shuffle on too. Undo takes back that same insertion, even among duplicates after a queue move.
        fun queueSong(track: TauonTrack, next: Boolean) {
            val endpoint = model.endpoint ?: return
            val p = currentPlayer ?: return
            val item = track.mediaItem(endpoint)
            if (p.mediaItemCount == 0) {
                model.activeQueueOrigin = null
                p.setMediaItems(listOf(item)); p.prepare(); p.play(); return
            }
            val insertion = queueInsertion(item)
            val request = QueueInsertionRequest.capture(p, insertion, next)
            scope.launch {
                val confirmed = request?.confirm(p) == true
                if (currentPlayer !== p) return@launch
                if (!confirmed) {
                    queueNotices.show("Couldn't confirm the addition. Check the queue.")
                    return@launch
                }
                val result = queueNotices.show(queuedMessage(track.title, next), actionLabel = "Undo",
                    duration = SnackbarDuration.Short)
                if (result != SnackbarResult.ActionPerformed) return@launch
                if (currentPlayer === p && !insertion.undo(p) && currentPlayer === p) {
                    queueNotices.show("Couldn't confirm Undo. Check the queue.")
                }
            }
        }
        // One lambda for the whole composition, so providing it to the rows never recomposes them. The
        // compiler memoizes `::queueSong` itself, so a copy made before the player connected can be the
        // one called; queueSong reads the player through [currentPlayer] so even that copy finds it.
        val latestQueueSong by rememberUpdatedState(::queueSong)
        val queueFromSwipe = remember { { track: TauonTrack, next: Boolean -> latestQueueSong(track, next) } }
        // Go to album and Go to artist open the page over the one on show: an album over an open artist
        // page returns to it, as from the artist's own row; from Search, Back returns to the results.
        fun goToAlbum(album: LibraryAlbum) {
            val open = { albumOrigin = origin; albumKey = album.key; albumTitle = album.title }
            if (tab != Tab.Library) openFromOtherTab(open)
            else { openOrigin = null; openId = null; open() }
        }
        fun goToArtist(artist: LibraryArtist) {
            val open = { artistOrigin = origin; artistKey = artist.key; artistName = artist.name }
            if (tab != Tab.Library) openFromOtherTab(open)
            else { openOrigin = null; openId = null; closeAlbum(); open() }
        }
        // Measured here rather than on the player's host, which is not composed until a preview has
        // moved it: the root is always measured and is the size the sheet will be, so the first move
        // of a preview can already be turned into a position, and that position mounts the host.
        BoxWithConstraints(Modifier.fillMaxSize().onSizeChanged { sheet.height = it.height.toFloat() }
            .onGloballyPositioned { morph.root = it }) {
            val rail = sidewaysLayout(maxWidth.value, maxHeight.value)
            // The library and the side panel soften under the rising player and behind the song menu. Draw
            // phase only (BlurBehind.kt).
            val menuBlur by animateFloatAsState(if (actionTrack != null) 1f else 0f, motionMedium(), label = "menu blur")
            val behind = Modifier.blurBehind(sheet) { menuBlur }
            // Bar surface (FrostedGlass.kt): with the bars along the bottom, Frosted and Tinted let the
            // lists scroll on under the mini player and navigation bar, blurred or sharp; Solid covers them.
            val surface = effectiveBarSurface(appearance.barSurface, Expressive.blur, Build.VERSION.SDK_INT)
            val seeThrough = connected && barsSeeThrough(surface, rail)
            val glass = rememberFrost()
            val frosted = seeThrough && frostedGlassOn(surface, rail)
            // Android 17 QPR2's backdrop blurs behind the bars instead of Frost, which then records nothing.
            // The player's growing panel has no glass meanwhile: it needs Frost's copy of the page.
            val systemBlur = frosted && appearance.backdropBars && backdropOnThisPhone
            val frost = if (frosted && !systemBlur) glass else null
            val barTint = if (seeThrough) barTint(surface) else 1f
            // Capsules over the list, which runs on under and around them whatever their surface.
            val floating = connected && !rail && appearance.navBar == NavBarStyle.Floating
            val underBars = seeThrough || floating
            // One backdrop node for both capsules: the backdrop's cost is mostly per node.
            val mergedGlass = floating && systemBlur
            val glassGroup = remember { BackdropGroup() }
            val barsDrop = remember { BarsDrop() }
            SideEffect { if (!floating) barsDrop.px = 0 }
            SideEffect { morph.floating = floating }
            // Floating, a list scrolled down tucks the capsules (FloatingStack); scrolled up, or on
            // another tab, they come back.
            var tucked by remember { mutableStateOf(false) }
            val navDensity = LocalDensity.current
            val tuckScroll = remember(navDensity) {
                with(navDensity) { TuckScroll(TUCK_DISTANCE.toPx(), UNTUCK_DISTANCE.toPx()) }
            }
            LaunchedEffect(tab, floating) { tucked = false; tuckScroll.reset() }
            val tuck by animateFloatAsState(if (floating && tucked) 1f else 0f, motionSpatialFull(), label = "tuck")
            val tuckOnScroll = remember(tuckScroll) {
                object : NestedScrollConnection {
                    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                        tucked = tuckScroll.after(tucked, consumed.y, available.y)
                        return Offset.Zero
                    }
                }
            }
            // While the overlay or a rising preview covers the screen, the tabs behind it stay composed but
            // leave the accessibility tree, so TalkBack cannot wander into hidden content. Only semantics
            // change: the mini player's gesture detector, which may be carrying the preview, is not touched.
            // Painted with the theme's own background: the scaffold stops short of the side panel in this row,
            // so the window background would show through around it in a different colour.
            val playerShownState = rememberUpdatedState(playerShown)
            // Lists behind the full-screen overlay stay frozen until the sheet starts moving down.
            val backgroundMoving = remember(playback, sheet) {
                val last = BooleanArray(1)
                derivedStateOf {
                    if (!miniPlayerFrozen(playerShownState.value, sheet.position.value)) last[0] = playback.ui.moving
                    last[0]
                }
            }
            val backgroundPlaying = remember(playback, sheet) {
                val last = BooleanArray(1)
                derivedStateOf {
                    if (!miniPlayerFrozen(playerShownState.value, sheet.position.value)) last[0] = playback.ui.playing
                    last[0]
                }
            }
            val listMoving = remember(backgroundMoving) { { backgroundMoving.value } }
            val listPlaying = remember(backgroundPlaying) { { backgroundPlaying.value } }
            Row(Modifier.fillMaxSize().then(behind).background(colors.background).then(if (overlayOpen || sheet.previewing) Modifier.clearAndSetSemantics {} else Modifier)) {
                AnimatedVisibility(visible = connected && rail,
                    enter = slideInHorizontally(motionSpatial()) { -it } + fadeIn(motionShort()),
                    exit = slideOutHorizontally(motionSpatial()) { -it } + fadeOut(motionShort())) {
                    WideNavigationRail(
                        colors = WideNavigationRailDefaults.colors(containerColor = colors.background),
                        // Centred, where a thumb holding the phone sideways reaches them.
                        arrangement = Arrangement.Center) {
                        Tab.entries.forEach { destination ->
                            WideNavigationRailItem(selected = tab == destination,
                                onClick = { tab = destination; openedFromSearch = false },
                                icon = { TabIcon(destination) }, label = { Text(destination.name) },
                                railExpanded = false)
                        }
                    }
                }
                // The rail takes the start inset itself, so the content leaves it out.
                Scaffold(Modifier.weight(1f), containerColor = colors.background, snackbarHost = { if (!playerShown) Column(
                    // Down with the floating bars as they tuck, as the page toolbar does.
                    Modifier.offset { IntOffset(0, barsDrop.px) }, horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                    val saveBatch = SaveBatches.batch
                    val contextual = saveBatch?.let { SaveBatches.saveButtonVisible(it.sourceKey) } == true
                    SavingPill(connected && !model.offline && showGlobalPill(saveBatch?.active == true, contextual, savedShown),
                        saveBatch, Modifier.padding(bottom = if (SaveBatches.anyPageToolbar) PAGE_TOOLBAR_ROOM else 8.dp)) {
                        tab = Tab.Settings; savedOpen = true; openedFromSearch = false
                    }
                    SnackbarHost(snackbar) { data -> SurfaceSnackbar(queueNotices.observeAction(data), surface) }
                } },
                    // The player panel, when it is there, takes the end inset in the same way.
                    contentWindowInsets = if (rail && connected) ScaffoldDefaults.contentWindowInsets
                        .only(if (song.item != null) WindowInsetsSides.Top + WindowInsetsSides.Bottom
                            else WindowInsetsSides.Top + WindowInsetsSides.End + WindowInsetsSides.Bottom)
                        else ScaffoldDefaults.contentWindowInsets, bottomBar = {
                    // Without the navigation bar under it, the mini player keeps clear of the system
                    // bars itself; the bottom one, and the end one where three-button navigation sits.
                    val sides = if (rail) Modifier.windowInsetsPadding(
                        WindowInsets.systemBars.only(WindowInsetsSides.End + WindowInsetsSides.Bottom)) else Modifier
                    val miniBar: @Composable () -> Unit = {
                        // Sideways, the player is a panel beside the list instead. Kept while the player is open, which
                        // grows out of it and shrinks back into it (PlayerMorph).
                        AnimatedVisibility(visible = song.item != null && !(rail && connected),
                            enter = slideInVertically(motionSpatial()) { it } + fadeIn(motionShort()),
                            exit = if (miniPlayerExitAnimated(playback.snapHideMiniPlayer))
                                slideOutVertically(motionSpatial()) { it } + fadeOut(motionShort())
                            else ExitTransition.None) {
                            // In the song cover's colours, as Now Playing is, so the player grows out of a
                            // mini player already wearing them; the navigation bar keeps the library's.
                            ArtworkTheme(song.item) {
                                MiniPlayer(song, position, player != null,
                                    active = connected && player != null && song.item != null && !overlayOpen,
                                    sheet = sheet,
                                    open = {
                                        if (connected && player != null && song.item != null && !overlayOpen)
                                            playerOpen = true
                                    },
                                    toggle = { if (playback.ui.playing) player?.pause() else player?.play() },
                                    next = { player?.seekToNextMediaItem() },
                                    previous = { player?.seekToPreviousMediaItem() }, morph = morph,
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = barTint), floating = floating,
                                    playing = { playback.ui.playing }, stalled = { playback.ui.stalled },
                                    frozen = { miniPlayerFrozen(playerShown, sheet.position.value) },
                                    modifier = if (floating) Modifier.clip(CAPSULE).frostedBehind(frost, frost?.bars, colors.background)
                                        .backdropMember(glassGroup.takeIf { mergedGlass }, CAPSULE) else Modifier)
                            }
                        }
                    }
                    val navBar: @Composable () -> Unit = {
                        AnimatedVisibility(visible = connected && !rail,
                            enter = slideInVertically(motionSpatial()) { it } + fadeIn(motionShort()),
                            exit = slideOutVertically(motionSpatial()) { it } + fadeOut(motionShort())) {
                            // More room above the pill than the flexible bar's own: with no edge to the glass, its tight
                            // top looks cut short. Added as an inset, so the bar's tint covers it.
                            // Floating, a container colour: the page's own would vanish into the list as Solid.
                            if (floating) FloatingTabs(Tab.entries.map { it.name }, tab.ordinal, colors.surfaceContainer.copy(alpha = barTint),
                                select = { tab = Tab.entries[it]; openedFromSearch = false }, height = appearance.floatTabHeight.dp,
                                tuck = tuck, only = if (appearance.tuckIn) tuck else 0f, expand = { tucked = false; tuckScroll.reset() },
                                modifier = Modifier.clip(CAPSULE).frostedBehind(frost, frost?.tabs, colors.background)
                                    .backdropMember(glassGroup.takeIf { mergedGlass }, CAPSULE)) { TabIcon(Tab.entries[it]) }
                            else ShortNavigationBar(containerColor = colors.background.copy(alpha = barTint),
                                windowInsets = ShortNavigationBarDefaults.windowInsets.add(WindowInsets(top = NAV_BAR_TOP_ROOM))) {
                                Tab.entries.forEach { destination ->
                                    ShortNavigationBarItem(selected = tab == destination,
                                        onClick = { tab = destination; openedFromSearch = false },
                                        icon = { TabIcon(destination) }, label = { Text(destination.name) })
                                }
                            }
                        }
                    }
                    if (floating) FloatingStack({ tuck }, appearance.tuckIn, sides.windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(start = FLOAT_MARGIN, end = FLOAT_MARGIN, bottom = FLOAT_MARGIN)
                        .backdropGroup(glassGroup.takeIf { mergedGlass }, GLASS_BLUR),
                        appearance.floatWidth, appearance.floatTabHeight.dp, barsDrop, miniBar, navBar)
                    else Column(sides.frostedBehind(frost, frost?.bars, colors.background)
                        .backdropBlur(BlurRadiusSpec.uniform(GLASS_BLUR), RectangleShape, enabled = systemBlur)) { miniBar(); navBar() }
                }) { padding ->
                    // Under see-through bars the content runs to the bottom, behind them, and each list adds
                    // the bars' height to its own end padding instead (LocalUnderBars), so its last row can
                    // still scroll clear of them.
                    val direction = LocalLayoutDirection.current
                    CompositionLocalProvider(LocalUnderBars provides if (underBars) padding.calculateBottomPadding() else 0.dp,
                        LocalBarSurface provides surface, LocalBarsDrop provides barsDrop,
                        LocalQueueSong provides queueFromSwipe.takeIf { player != null && connected },
                        LocalMenuIcon provides painterResource(iconRes("more"))) {
                    Column(Modifier.frostSource(frost).nestedScroll(tuckOnScroll)
                        .then(if (underBars) Modifier.padding(start = padding.calculateStartPadding(direction),
                            top = padding.calculateTopPadding(), end = padding.calculateEndPadding(direction))
                            else Modifier.padding(padding))
                        .fillMaxSize()) {
                        AnimatedVisibility(controllerError != null,
                            enter = expandVertically(motionSpatialFull()) + fadeIn(motionShort()),
                            exit = shrinkVertically(motionSpatialFull()) + fadeOut(motionShort())) {
                            ErrorCard(controllerError.orEmpty())
                        }
                        AnimatedVisibility(connected && model.error != null && tab != Tab.Settings,
                            enter = expandVertically(motionSpatialFull()) + fadeIn(motionShort()),
                            exit = shrinkVertically(motionSpatialFull()) + fadeOut(motionShort())) {
                            // Without Android 17's local network access, Retry cannot help: the card asks for it instead.
                            if (!LocalNetworkState.granted) ErrorCard(model.error.orEmpty(), "Allow", quiet = true) { allowLocalNetwork() }
                            else ErrorCard(model.error.orEmpty(), "Retry", quiet = model.offline) { model.connect() }
                        }
                        BusyStrip(model.busy && connected)
                        // Tabs are siblings, so tapping one fades with a small lift; Back from Settings or Search
                        // plays the same predictive step back to Library as a page does.
                        val screen = if (connected) tab else null
                        val screenState = remember { SeekableTransitionState(screen) }
                        val tabPeek = remember { BackPeek() }
                        LaunchedEffect(screen) {
                            tabPeek.navigate(screen) {
                                if (tabPeek.active) screenState.animatePreparedTo(screen) else screenState.animateTo(screen)
                            }
                        }
                        val screenTransition = rememberTransition(screenState, label = "screen")
                        val tabPeekScope = rememberCoroutineScope()
                        PredictiveBackHandler(target == BackTarget.Tab && !(savedOpen && tab == Tab.Settings) &&
                            !(searchOpen && tab == Tab.Search) && !sheet.previewing) { events ->
                            val from: Tab? = tab
                            val gesture = tabPeek.begin(origin = from, destination = Tab.Library)
                            val toOrigin: suspend () -> Unit = { screenState.animatePreparedTo(from) }
                            try {
                                events.collect { event ->
                                    tabPeek.step(tabPeekScope, gesture, event.progress,
                                        toDestination = { screenState.animatePreparedTo(Tab.Library) }, toOrigin = toOrigin)
                                }
                                if (tabPeek.owns(gesture)) { tabPeek.commit(tabPeekScope); tab = Tab.Library }
                            } catch (cancelled: CancellationException) {
                                tabPeek.cancelGesture(tabPeekScope, gesture, toOrigin)
                                throw cancelled
                            }
                        }
                        screenTransition.AnimatedContent(transitionSpec = {
                            if (tabPeek.active) peekStepTransform(forward = targetState != Tab.Library)
                            else (fadeIn(motionMedium()) + slideInVertically(motionSpatial()) { it / 24 })
                                .togetherWith(fadeOut(motionShort()))
                        }) { shown ->
                            val tabLeaving = transition.targetState != EnterExitState.Visible
                            val tabEntering = !tabLeaving && transition.currentState != transition.targetState
                            Box(Modifier.fillMaxSize().leaving(tabLeaving)
                                .then(if (tabPeek.active) Modifier.peekPage(tabPeek, shown, tabEntering, direction) else Modifier)) {
                            when (shown) {
                                null -> ConnectScreen(model, ::allowLocalNetwork)
                                Tab.Settings -> {
                                    // On this device sits a step below Settings, with a Library page's predictive Back.
                                    val shift = with(LocalDensity.current) { LIBRARY_PAGE_SHIFT.roundToPx() }
                                    val savedState = remember { SeekableTransitionState(savedOpen) }
                                    val savedPeek = remember { BackPeek() }
                                    LaunchedEffect(savedOpen) {
                                        savedPeek.navigate(savedOpen) {
                                            if (savedPeek.active) savedState.animatePreparedTo(savedOpen) else savedState.animateTo(savedOpen)
                                        }
                                    }
                                    val savedTransition = rememberTransition(savedState, label = "saved copies")
                                    val savedPeekScope = rememberCoroutineScope()
                                    // Registered after the app's own handlers, so it takes the gesture
                                    // over Settings' plain Back while On this device is open.
                                    PredictiveBackHandler(savedOpen && tab == Tab.Settings && !overlayOpen && !sheet.previewing) { events ->
                                        val gesture = savedPeek.begin(origin = true, destination = false)
                                        val toSettings: suspend () -> Unit = { savedState.animatePreparedTo(true) }
                                        try {
                                            events.collect { event ->
                                                savedPeek.step(savedPeekScope, gesture, event.progress,
                                                    toDestination = { savedState.animatePreparedTo(false) }, toOrigin = toSettings)
                                            }
                                            if (savedPeek.owns(gesture)) { savedPeek.commit(savedPeekScope); savedOpen = false }
                                        } catch (cancelled: CancellationException) {
                                            savedPeek.cancelGesture(savedPeekScope, gesture, toSettings)
                                            throw cancelled
                                        }
                                    }
                                    savedTransition.AnimatedContent(transitionSpec = {
                                        if (savedPeek.active) peekStepTransform(forward = targetState) else stepTransform(forward = targetState, shift)
                                    }) { open ->
                                        val leaving = transition.targetState != EnterExitState.Visible
                                        val entering = !leaving && transition.currentState != transition.targetState
                                        Box(Modifier.fillMaxSize().leaving(leaving)
                                            .then(if (savedPeek.active) Modifier.peekPage(savedPeek, open, entering, direction) else Modifier)) {
                                            if (open) SavedCopies(savedLibrary, song.item?.mediaId, listPlaying, player != null, model.offline, savedCardUnavailable,
                                                ::playSaved, ::playAllSaved, ::removeSaved, model::refreshSaved, back = { savedOpen = false },
                                                retryBlocker = ::retryBlockerFor, retry = ::retrySaved)
                                            else SettingsScreen(model, appearance, openSaved = { savedOpen = true }) {
                                                player?.stop(); player?.clearMediaItems(); model.disconnect()
                                                swappedOriginals = emptyMap(); swappedEndpoint = null; tauonBackForSwap = false
                                                errorBanner = errorTracker.clear(); homeErrorNotified = false
                                                // Nothing from the server just left is shown again or kept on disk.
                                                val disk = ArtworkStore.disk(context)
                                                scope.launch(Dispatchers.IO) { forgetArtwork(disk) }
                                                openOrigin = null; openId = null; closeArtist(); closeAlbum()
                                                songList = LazyListState(); artistList = LazyListState(); albumGrid = LazyGridState()
                                                playlistList = LazyListState()
                                                libraryBar = TopAppBarState(-Float.MAX_VALUE, 0f, 0f)
                                                playerOpen = false; tab = Tab.Library; openedFromSearch = false
                                                searchOpen = false; savedOpen = false
                                            }
                                        }
                                    }
                                }
                                Tab.Library -> if (model.offline) {
                                    SavedCopies(savedLibrary, song.item?.mediaId, listPlaying, player != null, model.offline, savedCardUnavailable,
                                        ::playSaved, ::playAllSaved, ::removeSaved, model::refreshSaved,
                                        retryBlocker = ::retryBlockerFor, retry = ::retrySaved)
                                } else {
                                    val page = libraryPage(openList?.id, artistPage, artistKey, albumPage, albumKey)
                                    val shift = with(LocalDensity.current) { LIBRARY_PAGE_SHIFT.roundToPx() }
                                    // Back is decided above, from the logical state, never from here. Seekable, so a Back
                                    // gesture can play the step to the page it leads to before it commits.
                                    val pageState = remember { SeekableTransitionState(page) }
                                    val peek = remember { BackPeek() }
                                    // Keyed on the tab as well: a page that left for Search stays gone
                                    // while this tab fades out, and is put right if the tab comes back.
                                    LaunchedEffect(page, tab) {
                                        peek.navigate(page, putAway = tab == Tab.Library) {
                                            if (peek.active) pageState.animatePreparedTo(page) else pageState.animateTo(page)
                                        }
                                    }
                                    val pageTransition = rememberTransition(pageState, label = "library page")
                                    val backTo = libraryBackPage(page, openedFromSearch)
                                    // Back to Search has no Library page to show underneath: the page on
                                    // show leaves over the app's ground.
                                    val backToSearch = libraryBackLeavesForSearch(page, openedFromSearch)
                                    val peekScope = rememberCoroutineScope()
                                    // Registered after the app's own Back handler, so it takes the gesture
                                    // while a Library page is open; never while the player is open or
                                    // being carried up, which have Back of their own.
                                    PredictiveBackHandler(target == BackTarget.Playlist && (backTo != null || backToSearch) && !sheet.previewing) { events ->
                                        val from = page
                                        val to = backTo
                                        val gesture = peek.begin(origin = from, destination = to, alone = to == null)
                                        val toOrigin: suspend () -> Unit = {
                                            if (to != null) pageState.animatePreparedTo(from) else peek.slideAlone(away = false)
                                        }
                                        try {
                                            events.collect { event ->
                                                peek.step(peekScope, gesture, event.progress, toOrigin = toOrigin,
                                                    toDestination = { if (to != null) pageState.animatePreparedTo(to) else peek.slideAlone(away = true) })
                                            }
                                            if (peek.owns(gesture)) { peek.commit(peekScope); closePage() }
                                        } catch (cancelled: CancellationException) {
                                            peek.cancelGesture(peekScope, gesture, toOrigin)
                                            throw cancelled
                                        }
                                    }
                                    SharedTransitionLayout {
                                    val shared = this
                                    pageTransition.AnimatedContent(contentKey = { it.key },
                                        transitionSpec = { libraryPageTransform(shift, backGesture = peek.active) }) { shown ->
                                        val leaving = transition.targetState != EnterExitState.Visible
                                        val entering = !leaving && transition.currentState != transition.targetState
                                        val direction = LocalLayoutDirection.current
                                        // The pages share their pictures while one replaces another, but not during a Back
                                        // gesture (BackPeek.active).
                                        CompositionLocalProvider(LocalSharedMotion provides if (peek.active) null else SharedMotion(shared, this)) {
                                        Box(Modifier.fillMaxSize().leaving(leaving)
                                            .then(if (peek.active) Modifier.peekPage(peek, shown, entering, direction) else Modifier)) {
                                            when (shown) {
                                                is LibraryPage.Album -> {
                                                    val album = keptWhileLeaving(leaving,
                                                        openAlbum?.takeIf { it.key == shown.albumKey })
                                                    val title = keptWhileLeaving(leaving, albumTitle.orEmpty())
                                                    val sourceKey = "album:${shown.albumKey}"
                                                    val albumTracks = album?.tracks.orEmpty()
                                                    val activeIndex = remember(albumTracks, model.endpoint, song.item?.mediaId,
                                                        song.occurrenceKey, sourceKey, model.activeQueueOrigin) {
                                                        activeTrackIndex(albumTracks, model.endpoint, song.item?.mediaId,
                                                            song.occurrenceKey, sourceKey, model.activeQueueOrigin)
                                                    }
                                                    LibraryPane(model.busy, { model.connect() }) {
                                                        AlbumPage(album, title, model.endpoint, activeIndex, listMoving, player != null,
                                                            saveKey = sourceKey, backLabel = when {
                                                                shown.fromArtist != null -> "Back to artist"
                                                                openedFromSearch -> "Back to search"
                                                                else -> "Back to albums"
                                                            },
                                                            actions = { actionTrack = it; actionList = albumTracks; actionSourceKey = sourceKey }, back = { closePage() },
                                                            playAll = { shuffle -> album?.let { playAll(it.tracks, shuffle, sourceKey) } }) { track, index ->
                                                            startQueue(albumTracks, track, sourceKey, index)
                                                        }
                                                    }
                                                }
                                                is LibraryPage.Artist -> {
                                                    val artist = keptWhileLeaving(leaving,
                                                        openArtist?.takeIf { it.key == shown.artistKey })
                                                    val name = keptWhileLeaving(leaving, artistName.orEmpty())
                                                    val appearsOn = remember(artist, albums) {
                                                        if (artist == null || albums == null) emptyList() else artistAlbums(artist, albums)
                                                    }
                                                    val sourceKey = "artist:${shown.artistKey}"
                                                    val artistTracks = artist?.tracks.orEmpty()
                                                    val activeIndex = remember(artistTracks, model.endpoint, song.item?.mediaId,
                                                        song.occurrenceKey, sourceKey, model.activeQueueOrigin) {
                                                        activeTrackIndex(artistTracks, model.endpoint, song.item?.mediaId,
                                                            song.occurrenceKey, sourceKey, model.activeQueueOrigin)
                                                    }
                                                    LibraryPane(model.busy, { model.connect() }) {
                                                        ArtistPage(artist, name, appearsOn, model.endpoint, activeIndex, listMoving,
                                                            player != null, keptWhileLeaving(leaving, artistPageList),
                                                            backLabel = if (openedFromSearch) "Back to search" else "Back to artists", saveKey = sourceKey,
                                                            actions = { actionTrack = it; actionList = artistTracks; actionSourceKey = sourceKey }, back = { closePage() },
                                                            playAll = { shuffle -> artist?.let { playAll(it.tracks, shuffle, sourceKey) } },
                                                            // Opened over this page, so Back returns here.
                                                            openAlbum = { albumOrigin = origin; albumKey = it.key; albumTitle = it.title }) { track, index ->
                                                            startQueue(artistTracks, track, sourceKey, index)
                                                        }
                                                    }
                                                }
                                                LibraryPage.Top ->
                                                    LibraryTop(all.size, library.view, library::choose,
                                                        model.busy, { model.connect() }, libraryBar, titled = !rail, offline = model.offline) {
                                                        when (library.view) {
                                                            // A new order starts from its top, rather than
                                                            // wherever the previous first row now sits.
                                                            LibraryView.Songs -> Column {
                                                                val songsSource = "songs:${library.songOrder.name}"
                                                                val activeIndex = remember(songs, model.endpoint, song.item?.mediaId,
                                                                    song.occurrenceKey, songsSource, model.activeQueueOrigin) {
                                                                    if (songs == null) -1 else activeTrackIndex(songs, model.endpoint, song.item?.mediaId,
                                                                        song.occurrenceKey, songsSource, model.activeQueueOrigin)
                                                                }
                                                                if (!songs.isNullOrEmpty()) SortBar("${songs.size} ${if (songs.size == 1) "song" else "songs"}",
                                                                    SongOrder.entries, library.songOrder, { it.label }) {
                                                                    library.chooseSongOrder(it); songList = LazyListState()
                                                                }
                                                                // Plays on in the order shown; an order still being sorted is
                                                                // loading, not empty, and starts nothing.
                                                                TrackList(songs.orEmpty(), model.endpoint, activeIndex, player != null, listMoving, actions = { actionTrack = it; actionList = songs.orEmpty(); actionSourceKey = songsSource },
                                                                    emptyText = "No music yet. Add local music in Tauon, then refresh.",
                                                                    loading = model.busy || songs == null, state = songList,
                                                                    // A–Z only: in Recently added there are no letters to jump to.
                                                                    sections = if (library.songOrder == SongOrder.Title) {
                                                                        { t: TauonTrack -> sectionLetter(t.title) }
                                                                    } else null) { track, index -> songs?.let { startQueue(it, track, songsSource, index) } }
                                                            }
                                                            LibraryView.Albums -> Column {
                                                                val albumSort: @Composable (Dp) -> Unit = { inset ->
                                                                    if (!sortedAlbums.isNullOrEmpty()) SortBar(
                                                                        "${sortedAlbums.size} ${if (sortedAlbums.size == 1) "album" else "albums"}",
                                                                        AlbumOrder.entries, library.albumOrder, { it.label }, inset) {
                                                                        library.chooseAlbumOrder(it); albumGrid = LazyGridState()
                                                                    }
                                                                }
                                                                AlbumGrid(sortedAlbums, model.busy, model.endpoint, albumGrid,
                                                                    recent = recent, sortBar = { albumSort(12.dp) }) {
                                                                    albumOrigin = origin; albumKey = it.key; albumTitle = it.title
                                                                }
                                                            }
                                                            LibraryView.Artists -> Column {
                                                                if (!sortedArtists.isNullOrEmpty()) SortBar(
                                                                    "${sortedArtists.size} ${if (sortedArtists.size == 1) "artist" else "artists"}",
                                                                    ArtistOrder.entries, library.artistOrder, { it.label }) {
                                                                    library.chooseArtistOrder(it); artistList = LazyListState()
                                                                }
                                                                ArtistRows(sortedArtists, model.busy, artistList, model.endpoint) {
                                                                    artistOrigin = origin; artistKey = it.key; artistName = it.name
                                                                }
                                                            }
                                                            LibraryView.Playlists -> PlaylistRows(model.playlists, model.busy, playlistList,
                                                                model.tracksByPlaylist, model.endpoint) {
                                                                openOrigin = origin; openId = it
                                                            }
                                                        }
                                                    }
                                                is LibraryPage.Playlist -> {
                                                    val open = keptWhileLeaving(leaving,
                                                        openList?.takeIf { it.id == shown.id })
                                                    if (open != null) Column {
                                                        val sourceKey = "playlist:${open.id}"
                                                        // One playlist keeps its own compact bar: its name is the
                                                        // heading, and a greeting would be in the way.
                                                        PlaylistBar(open.name, open.count) { closePage() }
                                                        LibraryPane(model.busy, { model.connect() }) {
                                                            val tracks = model.tracksByPlaylist[open.id].orEmpty()
                                                            val activeIndex = remember(tracks, model.endpoint, song.item?.mediaId,
                                                                song.occurrenceKey, sourceKey, model.activeQueueOrigin) {
                                                                activeTrackIndex(tracks, model.endpoint, song.item?.mediaId,
                                                                    song.occurrenceKey, sourceKey, model.activeQueueOrigin)
                                                            }
                                                            TrackList(tracks, model.endpoint, activeIndex, player != null, listMoving, actions = { actionTrack = it; actionList = tracks; actionSourceKey = sourceKey },
                                                                emptyText = "This playlist is empty. Add local music in Tauon, then refresh.",
                                                                header = {
                                                                    item(key = "actions", contentType = "actions") {
                                                                        PlayAllButtons(player != null && tracks.any { it.playable }, { playAll(tracks, it, sourceKey) }, tracks, model.endpoint,
                                                                            saveKey = sourceKey)
                                                                    }
                                                                    item(key = "download", contentType = "download") { DownloadAll(tracks, model.endpoint) }
                                                                },
                                                                loading = model.busy) { track, index -> startQueue(tracks, track, sourceKey, index) }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        }
                                    }
                                    }
                                }
                                Tab.Search -> {
                                    // A search whose result is opened is one worth offering again.
                                    val openArtistPage = { a: LibraryArtist -> recentSearches.remember(query); openFromOtherTab { artistOrigin = origin; artistKey = a.key; artistName = a.name } }
                                    val openAlbumPage = { a: LibraryAlbum -> recentSearches.remember(query); openFromOtherTab { albumOrigin = origin; albumKey = a.key; albumTitle = a.title } }
                                    val keyboard = LocalSoftwareKeyboardController.current
                                    val songsSource = "songs:${library.songOrder.name}"
                                    val searchActiveIndex = remember(search.tracks, model.endpoint, song.item?.mediaId,
                                        song.occurrenceKey, model.activeQueueOrigin) {
                                        activeTrackIndex(search.tracks, model.endpoint, song.item?.mediaId,
                                            song.occurrenceKey, "search", model.activeQueueOrigin)
                                    }
                                    SearchScreen(query, { query = it }, searchOpen, { searchOpen = it }, search.searching,
                                        browseArtists, browseAlbums, model.endpoint, openArtistPage, openAlbumPage,
                                        recent = recentSearches.items, submit = { recentSearches.remember(it) }, clearRecent = { recentSearches.clear() }) {
                                        TrackList(search.tracks, model.endpoint, searchActiveIndex, player != null && songs != null, listMoving, actions = { actionTrack = it; actionList = songs.orEmpty(); actionSourceKey = songsSource },
                                            emptyText = searchEmptyText(query, search.searching, search.completed), state = searchList,
                                            header = { searchCollection(foundArtists, foundAlbums, model.endpoint, openArtistPage, openAlbumPage) }) { track, _ ->
                                            // A search finds where to start, not what to play: the song plays on
                                            // through the whole library in the Songs order, so Next and Shuffle
                                            // reach every song. While that order is still sorting, nothing starts.
                                            // The keyboard goes, so the mini player shows what started.
                                            val order = songs
                                            if (order != null) { keyboard?.hide(); recentSearches.remember(query); startQueue(order, track, songsSource) }
                                        }
                                    }
                                }
                            }
                            }
                        }
                    }
                    }
                }
                AnimatedVisibility(visible = rail && connected && song.item != null,
                    enter = slideInHorizontally(motionSpatial()) { it } + fadeIn(motionShort()),
                    exit = slideOutHorizontally(motionSpatial()) { it } + fadeOut(motionShort())) {
                    fun openPlayer(): Boolean {
                        if (connected && player != null && playback.ui.item != null) playerOpen = true
                        return playerOpen
                    }
                    ArtworkTheme(song.item) {
                    PlayerPanel(playback.ui, position, revision, player,
                        open = { if (!overlayOpen) openPlayer() },
                        lyrics = { if (openPlayer()) playerView = PlayerView.Lyrics },
                        queue = { if (openPlayer()) playerView = PlayerView.Queue },
                        modifier = Modifier.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout)
                            .only(WindowInsetsSides.Top + WindowInsetsSides.End + WindowInsetsSides.Bottom))
                            .padding(top = 8.dp, end = 12.dp, bottom = 8.dp))
                    }
                }
            }
            actionTrack?.let { track ->
                // Read now: the panel is dismissed before its chosen action runs.
                val fromPlayer = actionFromPlayer
                // What the page on show already is, it does not offer to go to.
                val here = libraryPage(openList?.id, artistPage, artistKey, albumPage, albumKey).takeIf { tab == Tab.Library && !fromPlayer }
                SongActionsSheet(track, model.endpoint, canQueue = player != null && track.playable,
                    album = songAlbum(track, albums)?.takeIf { !(here is LibraryPage.Album && here.albumKey == it.key) },
                    artists = songArtists(track, artists).filter { !(here is LibraryPage.Artist && here.artistKey == it.key) },
                    dismiss = { actionTrack = null; actionFromPlayer = false }, queue = { next -> queueSong(track, next) },
                    // The playing song has nothing to start, so its panel offers only the queue actions.
                    play = if (fromPlayer) null else ({ startQueue(actionList.ifEmpty { listOf(track) }, track, actionSourceKey) }),
                    goToAlbum = { if (fromPlayer) playerOpen = false; goToAlbum(it) },
                    goToArtist = { if (fromPlayer) playerOpen = false; goToArtist(it) },
                    canSave = model.endpoint != null && track.playable && !model.offline,
                    save = { model.endpoint?.let { endpoint -> OfflineStore.add(context, endpoint, listOf(track)) } })
            }
            // Dims the library, so a player being dragged, closed or previewed by Back reads as a sheet
            // over it. Shown while a preview is rising too, so new touches cannot reach the library; a finger
            // already down keeps its own stream, so the drag itself carries on. It deepens with the player's
            // growth (PlayerMorph), so a drag that has barely begun dims nothing.
            AnimatedVisibility(visible = overlayOpen || sheet.previewing, enter = fadeIn(motionMedium()),
                exit = fadeOut(motionMedium())) {
                PlayerScrim { morph.scrimFactor() }
            }
            ArtworkTheme(song.item) {
            // Captured here, where the cover's scheme is in force, for the mini player's face below.
            val tinted = MaterialTheme.colorScheme
            PlayerHost(sheet, open = playerShown, backdrop = song.item?.mediaMetadata?.artworkUri?.toString(), morph = morph,
                // The mini player as the panel starts, in the cover's colours. Under glass that is its
                // translucent tint over the same blurred library (frostedPanel), thickening to Now Playing's
                // colour as the panel grows.
                miniColor = tinted.surfaceVariant.copy(alpha = barTint), frost = frost, libraryGround = colors.background, face = {
                    MaterialTheme(colorScheme = tinted) {
                        CompositionLocalProvider(LocalContentColor provides tinted.onSurfaceVariant) {
                            // Its cover shows until the flying one takes over, which needs Now Playing laid
                            // out first; hiding it sooner would leave a drag's first frame without a cover.
                            MiniPlayerFace(song, position, ready = player != null, toggle = {}, next = {}, floating = floating,
                                playing = { playback.ui.playing }, stalled = { playback.ui.stalled },
                                frozen = { miniPlayerFrozen(playerShown, sheet.position.value) },
                                cover = Modifier.graphicsLayer { alpha = if (morph.frame() != null) 0f else 1f })
                        }
                    }
                }, back = {
                // On a view, Back only returns to the cover, so the player is not pulled as if closing.
                PlayerBackPull(sheet, playerShown && playerView == PlayerView.Cover) {
                    val closing = target == BackTarget.Player
                    if (playerGestureCommits(target)) goBack()
                    closing
                }
            }) {
                // Only a player that is actually on screen carries the drag: an outgoing one hands
                // nothing down, so its detector goes with it rather than moving what comes next.
                NowPlayingOverlay(song, position, revision, player, sheet.takeIf { playerShown },
                    lyricsAvailable = playingLyrics,
                    more = playingTrack?.let { track -> { actionTrack = track; actionList = emptyList(); actionFromPlayer = true } },
                    // Guarded, so a drag that ends after the player has gone cannot put away
                    // whatever took its place.
                    collapse = { if (playerShown) playerOpen = false },
                    morph = morph,
                    view = playerView, setView = { playerView = it }, viewBack = target == BackTarget.PlayerView,
                    playing = { playback.ui.playing },
                    moving = { playback.ui.moving },
                    errorBanner = errorBanner,
                    canPlaySavedCopy = currentHasSavedCopy,
                    playSavedCopy = ::switchQueueToSavedCopies,
                    onRetryStream = { errorBanner = errorTracker.clear(); homeErrorNotified = false; player?.prepare(); player?.play() },
                    onRecoveryPlay = { errorBanner = errorTracker.clear(); homeErrorNotified = false; player?.play() },
                    lyricsBody = { LyricsScreen(song.item, embedded = true, position = position, playing = playback.ui.moving, seek = { player?.seekTo(it) }) { playerView = PlayerView.Cover } },
                    queueBody = { QueueScreen(player, revision, playback.ui.moving, embedded = true) { playerView = PlayerView.Cover } })
            }
            }
            if (playerSheetPresent(playerShown, sheet.onScreen)) MorphingCover(morph, song.item?.mediaMetadata?.artworkUri?.toString())
            // Overlay notices stay above the player instead of resizing artwork or hiding behind it.
            if (playerShown) SnackbarHost(snackbar,
                Modifier.align(androidx.compose.ui.Alignment.BottomCenter).safeDrawingPadding().padding(12.dp)) { data ->
                SurfaceSnackbar(queueNotices.observeAction(data), surface)
            }
            if (loudnessDetails) AlertDialog(onDismissRequest = { loudnessDetails = false },
                title = { Text("Loudness tags missing") },
                text = { Text("Add ReplayGain tags on your computer. Muon estimates volume when possible; otherwise it stays unchanged.") },
                confirmButton = { TextButton(onClick = { loudnessDetails = false }) { Text("Got it") } })
        }
    }
}

@Composable
private fun TabIcon(destination: Tab) {
    MuonIcon(when (destination) { Tab.Library -> "library"; Tab.Search -> "search"; Tab.Settings -> "settings" })
}

internal enum class BackTarget { None, PlayerView, Player, Tab, Playlist }

/** [playerViewShown] is whether the open player shows Lyrics or Up next in place of its cover. */
internal fun backTarget(connected: Boolean, overlayOpen: Boolean,
    onLibraryTab: Boolean, playlistOpen: Boolean, playerViewShown: Boolean = false): BackTarget = when {
    !connected -> BackTarget.None
    overlayOpen && playerViewShown -> BackTarget.PlayerView
    overlayOpen -> BackTarget.Player
    !onLibraryTab -> BackTarget.Tab
    playlistOpen -> BackTarget.Playlist
    else -> BackTarget.None
}

/**
 * Whether a Back gesture that began over the player should still act when it is let go.
 *
 * A held gesture outlives the state it started in: `PredictiveBackHandler` hands it to a coroutine,
 * which disabling the handler does not cancel. A view can open in the player meanwhile, or the
 * player can be closed by its own button or by the queue emptying. A view is part of what the
 * gesture was aiming at, so Back acts on it; a player that has gone is not, and the gesture is let
 * go rather than sending the user back a tab they never aimed at.
 */
internal fun playerGestureCommits(target: BackTarget): Boolean =
    target == BackTarget.PlayerView || target == BackTarget.Player

/** Material's modal-sheet scrim opacity, `ScrimTokens.ContainerOpacity`, which it keeps internal. */
private const val PLAYER_SCRIM_ALPHA = 0.32f

/**
 * Blocks touches to the library it dims, the same way Material's own `Surface` does, and adds
 * nothing a screen reader could focus or activate: closing stays with the collapse button and Back.
 */
@Composable
private fun PlayerScrim(amount: () -> Float) {
    val scrim = MaterialTheme.colorScheme.scrim
    Box(Modifier.fillMaxSize()
        .drawBehind { drawRect(scrim.copy(alpha = PLAYER_SCRIM_ALPHA * amount().coerceIn(0f, 1f))) }
        .pointerInput(Unit) {})
}

/**
 * The player's own host, positioned only by [sheet].
 *
 * It is composed while the player is logically [open], from zero progress, so an opening sheet can
 * be measured and animated in; and kept while any of it is still on screen, so it can leave. Anything
 * remembered inside, including [back]'s Back gesture state, lasts exactly that long.
 *
 * On its way out its content leaves the accessibility tree and a non-semantic cover takes its
 * touches, so partly visible controls cannot be tapped or focused while they slide away.
 */
@Composable
private fun PlayerHost(sheet: PlayerSheet, open: Boolean, backdrop: String?, morph: PlayerMorph,
    miniColor: Color, frost: Frost?, libraryGround: Color, face: @Composable () -> Unit,
    back: @Composable () -> Unit, content: @Composable () -> Unit) {
    if (!playerSheetPresent(open, sheet.onScreen)) return
    // On pure black the sheet outlines its top edge, since nothing else can show where the player ends.
    val colors = MaterialTheme.colorScheme
    val edge = colors.outlineVariant.takeIf { colors.background == Color.Black }
    val ground = colors.background
    back()
    // The panel paints its own ground: Now Playing's, or, while it grows out of the mini player, the
    // mini player's [miniColor] turning into it (PlayerMorph), over the mini player's glass when the
    // bars are frosted ([frost]). Read in the draw phase.
    Surface(Modifier.fillMaxSize()
        .playerSheet(sheet, WindowInsets.safeDrawing, edge, morph)
        .frostedPanel(frost, libraryGround) { morph.growing() }
        .drawBehind { drawRect(morph.panelColor(miniColor, ground)) },
        color = Color.Transparent, contentColor = colors.onBackground) {
        // Fills the whole sheet, status bar included.
        if (showCoverBackdrop(Expressive.blur, colors.background))
            CoverBackdrop(backdrop, Modifier.graphicsLayer { alpha = morph.backdropAlpha() })
        // A picture of the mini player, where it was, while the panel grows out of it: it takes no touch
        // and says nothing to a screen reader.
        Box(Modifier.fillMaxSize()) {
            // Floating, where the capsule is, however wide it was chosen and wherever a tuck put it.
            Box(Modifier.fillMaxWidth().layout { measurable, constraints ->
                val box = if (morph.floating) morph.miniBox() else null
                val placeable = measurable.measure(if (box != null) Constraints.fixedWidth(box.width.roundToInt()) else constraints)
                layout(constraints.maxWidth, placeable.height) { placeable.place(box?.left?.roundToInt() ?: 0, 0) }
            }.graphicsLayer { alpha = morph.faceAlpha() }.clearAndSetSemantics {}) {
                face()
                Box(Modifier.matchParentSize().pointerInput(Unit) {})
            }
        }
        // Measured at the sheet's own top left, before the top inset is given back, so the flying cover can
        // find Now Playing's cover inside it.
        Box(Modifier.onGloballyPositioned { morph.body = it }.graphicsLayer { alpha = morph.contentAlpha() }
            .reclaimTopInset(sheet, WindowInsets.safeDrawing).safeDrawingPadding()) {
            Box(if (open) Modifier else Modifier.clearAndSetSemantics {}) { content() }
            if (!open) Box(Modifier.matchParentSize().pointerInput(Unit) {})
        }
    }
}
