package dev.avery.muon

import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.MutableTransitionState
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import android.os.Build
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
import androidx.media3.session.MediaController
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlin.math.roundToInt

/**
 * The three tabs. Now Playing is not one of them: it is an overlay that grows out of the mini
 * player, so it can be opened from anywhere without losing the tab underneath it.
 */
private enum class Tab { Library, Search, Settings }

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun MuonApp(player: MediaController?, controllerError: String?, model: LibraryModel = viewModel(),
    darkTheme: Boolean = androidx.compose.foundation.isSystemInDarkTheme()) {
    val appearance = rememberAppearanceSettings()
    // The controller as it is now, for callbacks that outlive the composition that made them.
    val currentPlayer by rememberUpdatedState(player)
    MuonTheme(darkTheme = darkTheme, dynamicColor = appearance.palette == PaletteChoice.MaterialYou,
        blackSurfaces = useBlackSurfaces(appearance.amoled, darkTheme)) {
        val colors = MaterialTheme.colorScheme
        var tab by rememberSaveable { mutableStateOf(Tab.Library) }
        // Two booleans rather than a navigation library: the overlay sits above whichever tab is
        // showing, and Lyrics sits above the overlay. Album and artist pages will need more than
        // this, and that is the point at which a real back stack earns its keep.
        var playerOpen by rememberSaveable { mutableStateOf(false) }
        var lyricsOpen by rememberSaveable { mutableStateOf(false) }
        // Queue sits over the player exactly as Lyrics does; only one of the two is ever open.
        var queueOpen by rememberSaveable { mutableStateOf(false) }
        // In portrait, Lyrics and Up next are views inside the player (Gen 4); each opening starts on the cover.
        var playerView by rememberSaveable { mutableStateOf(PlayerView.Cover) }
        LaunchedEffect(playerOpen) { if (!playerOpen) playerView = PlayerView.Cover }
        // Saved copies (#213), opened from Settings while Tauon is reachable; offline, they are the library.
        var savedOpen by rememberSaveable { mutableStateOf(false) }
        var savedQueueTooLarge by remember { mutableStateOf<SavedEntry?>(null) }
        var savedQueueStamp by remember { mutableStateOf<QueueActionStamp?>(null) }
        var liveQueueChoice by remember { mutableStateOf<LiveQueueChoice?>(null) }
        val latestPlayer by rememberUpdatedState(player)
        val savedScreenCurrent by rememberUpdatedState((model.offline && tab == Tab.Library) || (savedOpen && tab == Tab.Settings))
        val library = rememberLibrarySettings()
        val context = LocalContext.current
        // Downloads are read in at launch, so rows can mark them, and any left unfinished carry on.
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
        LaunchedEffect(loudnessPlayback, queueOpen, lyricsOpen) {
            // Queue owns its Undo host; wait until overlays close before consuming this reminder.
            if (queueOpen || lyricsOpen) return@LaunchedEffect
            if (!loudnessNotices.shouldShow(loudnessPlayback)) return@LaunchedEffect
            // Do not replace an Undo. Existing snackbars finish before this short, actionable notice.
            val result = snackbar.showSnackbar("No ReplayGain tags for this song.", actionLabel = "Details",
                duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) loudnessDetails = true
        }
        // Which playlist is open is about this sitting, not a preference. It is saved with the
        // server it was chosen on, so it survives rotation but never crosses servers, and a
        // refresh that removes or empties it forgets it rather than leaving it to reappear.
        var openOrigin by rememberSaveable { mutableStateOf<String?>(null) }
        var openId by rememberSaveable { mutableStateOf<String?>(null) }
        // The open artist, on the same terms: saved with its server, never persisted beyond this
        // sitting, and forgotten when the server changes or a refresh removes the artist.
        var artistOrigin by rememberSaveable { mutableStateOf<String?>(null) }
        var artistKey by rememberSaveable { mutableStateOf<String?>(null) }
        // Only a title for the page while it waits for the grouping; never used to find the artist.
        var artistName by rememberSaveable { mutableStateOf<String?>(null) }
        // The open album, on the same terms again; its title only names the page while it waits.
        var albumOrigin by rememberSaveable { mutableStateOf<String?>(null) }
        var albumKey by rememberSaveable { mutableStateOf<String?>(null) }
        var albumTitle by rememberSaveable { mutableStateOf<String?>(null) }
        // Where each library list was, and how far the greeting had folded, held here rather than
        // in the lists so they outlive an open artist or playlist and a trip to another tab: Back
        // returns to the same row, at the same offset, at the same height on screen. The fold is
        // shared by all three views, so all three lists are kept; keeping only some would leave a
        // list back at its top under a folded greeting. Saved across rotation; disconnecting starts
        // them afresh, so another server's library never opens part-way down.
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
        var fromSearch by rememberSaveable { mutableStateOf(false) }
        // Whether the search bar is expanded over the Search tab; kept here so a page opened from the
        // results comes back to them.
        var searchOpen by rememberSaveable { mutableStateOf(false) }
        val currentPlayer by rememberUpdatedState(player)
        val playback = rememberPlayback(player)
        val ui = playback.ui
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
        // Offline, the saved copies show with or without a known server (#213).
        val connected = model.endpoint != null || model.offline
        val origin = model.endpoint?.origin
        // Grouped once per library snapshot, off the main thread, and labelled with the server and
        // the snapshot it was grouped from. Keyed on the same snapshot identity that decides whether
        // the groups still apply, so every snapshot the guard would refuse starts its own grouping.
        // A newer snapshot cancels an unfinished grouping of the old one.
        var artistGroups by remember { mutableStateOf<ArtistGroups?>(null) }
        var albumGroups by remember { mutableStateOf<AlbumGroups?>(null) }
        var groupBrowse by remember { mutableStateOf<GroupBrowse?>(null) }
        LaunchedEffect(snapshot, origin) {
            val grouping = origin ?: run { artistGroups = null; albumGroups = null; groupBrowse = null; return@LaunchedEffect }
            // A new snapshot already hides the old groups. Drop their retained graph now, rather
            // than keeping it throughout replacement work. Superseded CPU loops must observe cancel.
            artistGroups = null; albumGroups = null; groupBrowse = null
            // Search's browse (top artists, newest albums) is made here too, once per grouping.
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
            groupBrowse = GroupBrowse(owner, browse.first, browse.second)
        }
        // The raw current groups validate saved pages and selections, as before.
        val artists = currentArtists(artistGroups, origin, snapshot)
        val albums = currentAlbums(albumGroups, origin, snapshot)
        val artistSource = artistGroups?.takeIf { artists != null }
        val albumSource = albumGroups?.takeIf { albums != null }
        // The chosen orders are sorted on a worker (#639), each tagged with what it was sorted from.
        // A changed snapshot, server, order or locale hides the old order in this same composition;
        // the effect then drops it, and a newer request cancels an unfinished sort. Null is loading.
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
        // Jump back in: each album is remembered as a song from it starts, for the server it came from.
        val playingId = trackIdOf(ui.item?.mediaId, origin)
        // Whether Tauon has lyrics for the song on show, for Now Playing's hint; the player's item
        // doesn't carry it, the library does.
        val playingTrack = remember(playingId, snapshot) { playingId?.let { id -> snapshot.tracks.firstOrNull { it.id == id } } }
        val playingLyrics = playingTrack?.hasLyrics == true
        LaunchedEffect(playingId, origin, snapshot) {
            val server = origin ?: return@LaunchedEffect
            val track = playingId?.let { id -> snapshot.tracks.firstOrNull { it.id == id } } ?: return@LaunchedEffect
            if (track.album.isNotBlank()) library.played(server, albumKey(track))
        }
        val recent = remember(albums, origin, library.recentOrigin, library.recentAlbums) {
            if (albums != null && origin != null && origin == library.recentOrigin) recentAlbums(library.recentAlbums, albums)
            else emptyList()
        }
        // Filtering a large library on the composition thread stalled typing. Debounced, kept off
        // the main thread, and hoisted here so results survive a trip to another tab. Songs, artists
        // (raw group order breaks ties) and albums (in the chosen order) are matched together.
        // Reset immediately when the library changes; never offer old server track IDs while
        // the replacement library's search is still debouncing.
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
        // What Search shows before anything is typed, made by the grouping worker.
        val browse = groupBrowse?.takeIf { artistSource != null && it.groups === artistSource }
        val browseArtists = browse?.artists.orEmpty()
        val browseAlbums = browse?.albums.orEmpty()
        // An endpoint exists only after a complete load succeeded, so it is both the identity of
        // the server and the signal that there is something to judge a saved selection against.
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
        // The queue was emptied while the overlay was open: close it rather than leaving an empty
        // surface on top. Reading the controller directly, because the snapshot above can still be
        // the empty one for a frame after a controller reconnects.
        LaunchedEffect(player, ui.item) {
            if (overlayShouldClose(player != null, player?.currentMediaItem != null)) {
                lyricsOpen = false; queueOpen = false; playerOpen = false
            }
        }
        val overlayOpen = connected && playerOpen && ui.item != null
        val lyricsShown = overlayOpen && lyricsOpen
        val queueShown = overlayOpen && queueOpen && !lyricsShown
        val playerShown = overlayOpen && !lyricsShown && !queueShown
        // Queue and Lyrics cover the player rather than putting it away, so a held Back gesture on
        // either can show Now Playing underneath (issue #658). Once one has fully covered it, the
        // player leaves composition until that overlay closes or previews going back.
        val lyricsCover = remember { MutableTransitionState(false) }.apply { targetState = lyricsShown }
        val queueCover = remember { MutableTransitionState(false) }.apply { targetState = queueShown }
        var overlayPeeking by remember { mutableStateOf(false) }
        val playerCovered = !overlayPeeking &&
            ((lyricsCover.isIdle && lyricsCover.currentState) || (queueCover.isIdle && queueCover.currentState))
        // The player's one vertical position, held outside its composition so it outlives the
        // closing animation. Opening and closing drive it from the logical state; progress never
        // decides where Back goes.
        val sheet = rememberPlayerSheet(openAtStart = overlayOpen)
        // The player grows out of the mini player rather than rising from below the screen
        // (PlayerMorph), which changes how far its edge travels.
        val morph = remember(sheet) { PlayerMorph(sheet).also { m -> sheet.morphTravel = { m.travel() } } }
        val topInset = WindowInsets.safeDrawing.getTop(LocalDensity.current).toFloat()
        SideEffect { morph.topInset = topInset }
        // Re-presents the logical state whenever it changes and whenever a preview from the mini
        // player ends. A preview that opened the player ends in the same event, so the sheet carries
        // on up from where the finger left it; every other ending — short, cancelled, Back, lost
        // eligibility, a refused open — leaves the player closed, so the sheet is put away rather
        // than left part-way. The gesture never has the last word. Keyed on the count of completed
        // previews as well, because a preview can begin and end before any frame sees it running,
        // and a flag that flipped and flipped back would leave the keys unchanged.
        val turn = sheet.turn
        LaunchedEffect(overlayOpen, turn.previewing, turn.completions) {
            if (!turn.previewing) sheet.present(overlayOpen)
        }
        // Only a detail that is actually on screen takes a Back press. Both handlers read this one
        // decision, so they cannot disagree about where Back goes.
        val target = backTarget(connected, lyricsShown, overlayOpen,
            onLibraryTab = tab == Tab.Library, playlistOpen = openList != null || artistPage || albumPage,
            queueShown = queueShown, playerViewShown = playerView != PlayerView.Cover)
        // Leaves the library page on show: an album opened from an artist's page goes back to that
        // page; anything else goes to the top, or back to Search if it was opened from there.
        fun closePage() {
            if (albumPage && artistPage) { closeAlbum(); return }
            openOrigin = null; openId = null; closeArtist(); closeAlbum()
            if (fromSearch) { fromSearch = false; tab = Tab.Search }
        }
        // Open a page over a fresh Library. Only Search supplies a Search return destination;
        // the player can also open it from Settings, which must not invent a Search history.
        fun openFromOtherTab(open: () -> Unit) {
            openOrigin = null; openId = null; closeArtist(); closeAlbum()
            open(); fromSearch = tab == Tab.Search; tab = Tab.Library
        }
        fun goBack() {
            when (target) {
                BackTarget.Lyrics -> lyricsOpen = false
                BackTarget.Queue -> queueOpen = false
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
        fun liveQueueRefused(track: TauonTrack, endpoint: ServerEndpoint, shuffle: Boolean?) {
            val original = player ?: return
            liveQueueChoice = LiveQueueChoice(track, endpoint, original,
                QueueActionStamp(0, original.currentTimeline, original.currentMediaItemIndex, original.shuffleModeEnabled),
                original.repeatMode, shuffle)
        }
        fun startQueue(list: List<TauonTrack>, track: TauonTrack, sourceKey: String, selectedIndex: Int? = null) {
            val endpoint = model.endpoint ?: return
            val original = player ?: return
            val plan = try { prepareLiveQueue(list, endpoint, track.id, selectedIndex = selectedIndex) }
            catch (_: PlaybackQueueLimit) { liveQueueRefused(track, endpoint, null); return } ?: return
            model.activeQueueOrigin = LiveQueueOrigin.from(sourceKey, list, plan)
            original.setMediaItems(plan.items, plan.startIndex, 0L)
            original.prepare(); original.play()
        }
        // An album's Play and Shuffle: only change the mode after the full selection fits.
        fun playAll(list: List<TauonTrack>, shuffle: Boolean, sourceKey: String) {
            val endpoint = model.endpoint ?: return
            val original = player ?: return
            val plan = try { prepareLiveQueue(list, endpoint) }
            catch (_: PlaybackQueueLimit) {
                list.firstOrNull { it.playable }?.let { liveQueueRefused(it, endpoint, shuffle) }
                return
            } ?: return
            model.activeQueueOrigin = LiveQueueOrigin.from(sourceKey, list, plan)
            original.shuffleModeEnabled = shuffle
            original.setMediaItems(plan.items, if (shuffle) plan.items.indices.random() else 0, 0L)
            original.prepare(); original.play()
        }
        liveQueueChoice?.let { choice ->
            AlertDialog(onDismissRequest = { liveQueueChoice = null },
                title = { Text("Selection too large to queue") },
                text = { Text("This selection has too many songs or too much metadata to play at once. " +
                    "You can play only “${choice.track.title}” instead, or choose a smaller collection. All songs stay available.") },
                confirmButton = { TextButton(onClick = {
                    liveQueueChoice = null
                    val original = player
                    if (original != null && original === choice.player && model.endpoint?.origin == choice.endpoint.origin &&
                        original.currentTimeline === choice.stamp.timeline &&
                        original.currentMediaItemIndex == choice.stamp.current &&
                        original.shuffleModeEnabled == choice.stamp.shuffle && original.repeatMode == choice.repeat) {
                        val plan = try { prepareLiveQueue(listOf(choice.track), choice.endpoint, choice.track.id) }
                        catch (_: PlaybackQueueLimit) { null }
                        if (plan != null) {
                            model.activeQueueOrigin = null
                            choice.shuffle?.let { original.shuffleModeEnabled = it }
                            original.setMediaItems(plan.items, 0, 0L); original.prepare(); original.play()
                        } else scope.launch { queueNotices.show("This song has too much metadata to queue.") }
                    }
                }) { Text("Play this song") } },
                dismissButton = { TextButton(onClick = { liveQueueChoice = null }) { Text("Cancel") } })
        }
        // Saved copies (#213) play from their own list, each by its exact handle, cache-only; the queue is
        // the complete copies in the order shown, starting from the one chosen.
        fun applySavedQueue(plan: SavedQueuePlan) {
            if (player == null) return
            model.activeQueueOrigin = null
            player.setMediaItems(plan.items, plan.startIndex, 0L)
            player.prepare(); player.play()
        }
        // Preparing an ordered saved queue reads bounded catalog pages off main. Never replace a
        // queue changed while this request/dialog was pending, or after this screen disappears.
        fun savedQueueCurrent(stamp: QueueActionStamp?, original: MediaController?): Boolean =
            original != null && savedScreenCurrent && latestPlayer === original && stamp != null &&
                original.currentTimeline === stamp.timeline && original.currentMediaItemIndex == stamp.current &&
                original.shuffleModeEnabled == stamp.shuffle
        fun playSaved(entry: SavedEntry) {
            val original = player ?: return
            val stamp = QueueActionStamp(0, original.currentTimeline, original.currentMediaItemIndex, original.shuffleModeEnabled)
            savedQueueTooLarge = null; savedQueueStamp = null
            model.prepareSavedPlayback(entry.ref) { result ->
                if (savedQueueCurrent(stamp, original)) when (result) {
                    is SavedPlaybackResult.Ready -> applySavedQueue(result.plan)
                    is SavedPlaybackResult.TooLarge -> { savedQueueStamp = stamp; savedQueueTooLarge = result.entry }
                }
            }
        }
        savedQueueTooLarge?.let { entry ->
            AlertDialog(onDismissRequest = { savedQueueTooLarge = null; savedQueueStamp = null },
                title = { Text("Saved library too large to queue") },
                text = { Text("The full saved library has too many copies or too much metadata to play at once. " +
                    "You can play only “${entry.title()}” instead. All saved copies stay available.") },
                confirmButton = { TextButton(enabled = player != null, onClick = {
                    val original = player; val stamp = savedQueueStamp
                    savedQueueTooLarge = null; savedQueueStamp = null
                    if (savedQueueCurrent(stamp, original)) model.prepareSavedPlayback(entry.ref, single = true) { result ->
                        if (result is SavedPlaybackResult.Ready && savedQueueCurrent(stamp, original)) applySavedQueue(result.plan)
                    }
                }) { Text("Play this copy") } },
                dismissButton = { TextButton(onClick = { savedQueueTooLarge = null; savedQueueStamp = null }) { Text("Cancel") } })
        }
        fun removeSaved(entry: SavedEntry) = OfflineStore.removeSaved(context, entry.ref)
        // The list follows what is kept: a copy finishing, being removed, or a played copy coming or going.
        val savedShown = (model.offline && tab == Tab.Library) || (savedOpen && tab == Tab.Settings)
        LaunchedEffect(savedShown, DownloadMarks.revision, DownloadMarks.bytes, PlayedCacheState.used) {
            savedQueueTooLarge = null; savedQueueStamp = null
            if (savedShown) model.refreshSaved() else model.cancelSavedPlayback()
        }
        LaunchedEffect(model.savedSnapshot) { savedQueueTooLarge = null; savedQueueStamp = null }
        val savedCardUnavailable = remember(savedShown, model.saved) { OfflineStore.current()?.card?.available() == false }
        // The song a long press chose (#46), while its actions sheet is open. Not saved: a sheet is a
        // passing choice, and a rotation that closes it loses nothing.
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
            // With no address yet (Connect screen's Allow), the grant starts discovery instead (#278).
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
        // Once the played-song cache fills, say so once per limit (#112): nothing is lost, the oldest
        // songs make room, but a bigger limit keeps more, and Settings is where it is.
        val cacheIsFull = cacheFull(PlayedCacheState.used, PlayedCacheState.limit)
        LaunchedEffect(cacheIsFull) {
            if (!cacheIsFull) return@LaunchedEffect
            val limit = PlayedCacheState.limit
            val prefs = context.getSharedPreferences("storage", android.content.Context.MODE_PRIVATE)
            if (prefs.getLong("fullNoticed", 0L) == limit) return@LaunchedEffect
            prefs.edit().putLong("fullNoticed", limit).apply()
            val result = snackbar.showSnackbar("The played-song cache is full (${formatBytes(limit)}). The oldest songs now make room.",
                actionLabel = "Settings", duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) tab = Tab.Settings
        }
        // Play next goes straight after the playing song and Add to queue at the end; the shuffle
        // order keeps both there with shuffle on. With nothing queued, the song simply plays. Undo
        // takes back that same insertion, even among duplicates after a queue move.
        fun queueSong(track: TauonTrack, next: Boolean) {
            val endpoint = model.endpoint ?: return
            val p = currentPlayer ?: return
            val item = track.mediaItem(endpoint)
            if (p.mediaItemCount == 0) {
                if (!playbackInputFits(listOf(item))) {
                    liveQueueRefused(track, endpoint, null); return
                }
                model.activeQueueOrigin = null
                p.setMediaItems(listOf(item)); p.prepare(); p.play(); return
            }
            val insertion = queueInsertion(item)
            if (!playbackEditFits(p, 0, 0, listOf(insertion.item))) {
                scope.launch { queueNotices.show("The queue is full. Remove some queued songs or choose fewer songs.") }
                return
            }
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
        // one called; queueSong reads the player through [currentPlayer] so even that copy finds it
        // (on the Pixel, .351, a swipe's queueSong saw no player and did nothing).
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
            // A phone on its side: the tabs move to a rail at the start, so the height they took
            // along the bottom goes to the list instead, and the mini player keeps the bottom alone.
            val rail = sidewaysLayout(maxWidth.value, maxHeight.value)
            // Sideways, the player has no views: it opens Lyrics and Queue over itself, as before.
            LaunchedEffect(rail) { if (rail) playerView = PlayerView.Cover }
            // The Canary experiment's blur: the library, and the side panel in the same row, soften
            // under the player as it rises, and behind the song menu. Draw phase only (BlurBehind.kt).
            val menuBlur by animateFloatAsState(if (actionTrack != null) 1f else 0f, motionMedium(), label = "menu blur")
            val behind = Modifier.blurBehind(sheet) { menuBlur }
            // Bar surface (FrostedGlass.kt): with the bars along the bottom, Frosted and Tinted let the
            // lists scroll on under the mini player and navigation bar, blurred or sharp; Solid covers them.
            val surface = effectiveBarSurface(appearance.barSurface, Expressive.blur, Build.VERSION.SDK_INT)
            val seeThrough = connected && barsSeeThrough(surface, rail)
            val glass = rememberFrost()
            val frosted = seeThrough && frostedGlassOn(surface, rail)
            // Slice 11's experiment: Android 17 QPR2's backdrop blurs behind the bars instead of Frost, which
            // then records nothing, so the two can be traced against each other. The player's growing panel
            // has no glass meanwhile: it needs Frost's copy of the page.
            val systemBlur = frosted && appearance.backdropBars && backdropOnThisPhone
            val frost = if (frosted && !systemBlur) glass else null
            val barTint = if (seeThrough) barTint(surface) else 1f
            // Floating (Gen 4): the mini player and the tabs are capsules over the list, which runs on
            // under them, and around them, whatever their surface.
            val floating = connected && !rail && appearance.navBar == NavBarStyle.Floating
            val underBars = seeThrough || floating
            val barsDrop = remember { BarsDrop() }
            SideEffect { if (!floating) barsDrop.px = 0 }
            SideEffect { morph.floating = floating }
            // Floating, a list scrolled down tucks the capsules (FloatingStack); scrolled up, or on
            // another tab, they come back.
            var tucked by remember { mutableStateOf(false) }
            LaunchedEffect(tab, floating) { tucked = false }
            val tuck by animateFloatAsState(if (floating && tucked) 1f else 0f, motionSpatialFull(), label = "tuck")
            val tuckOnScroll = remember {
                object : NestedScrollConnection {
                    override fun onPostScroll(consumed: Offset, available: Offset, source: NestedScrollSource): Offset {
                        tucked = tuckAfterScroll(tucked, consumed.y)
                        return Offset.Zero
                    }
                }
            }
            // While the overlay covers the screen, the tabs behind it stay composed but are taken
            // out of the accessibility tree, so TalkBack cannot wander into hidden content.
            // A rising preview obscures them just the same, so they leave the tree for it too, and
            // come back as soon as it is cancelled. Only semantics change: the mini player's own
            // gesture detector, which is carrying the preview, is not touched.
            // Painted with the theme's own background: the side panel sits in this row beside the
            // scaffold, which stops short of it, so the window background showed through around the
            // panel in a slightly different colour (and grey under pure black).
            Row(Modifier.fillMaxSize().then(behind).background(colors.background).then(if (overlayOpen || sheet.previewing) Modifier.clearAndSetSemantics {} else Modifier)) {
                AnimatedVisibility(visible = connected && rail,
                    enter = slideInHorizontally(motionSpatial()) { -it } + fadeIn(motionShort()),
                    exit = slideOutHorizontally(motionSpatial()) { -it } + fadeOut(motionShort())) {
                    // Material 3 Expressive's navigation rail, collapsed, with the same pill behind the
                    // chosen tab as the flexible navigation bar.
                    WideNavigationRail(
                        colors = WideNavigationRailDefaults.colors(containerColor = colors.background),
                        // Centred, where a thumb holding the phone sideways reaches them.
                        arrangement = Arrangement.Center) {
                        Tab.entries.forEach { destination ->
                            WideNavigationRailItem(selected = tab == destination,
                                onClick = { tab = destination; fromSearch = false },
                                icon = { TabIcon(destination) }, label = { Text(destination.name) },
                                railExpanded = false)
                        }
                    }
                }
                // The rail takes the start inset itself, so the content leaves it out.
                Scaffold(Modifier.weight(1f), containerColor = colors.background, snackbarHost = { if (!playerShown && !lyricsShown && !queueShown) SnackbarHost(snackbar,
                    // Down with the floating bars as they tuck, as the page toolbar does.
                    Modifier.offset { IntOffset(0, barsDrop.px) }) { data -> SurfaceSnackbar(queueNotices.observeAction(data), surface) } },
                    // The player panel, when it is there, takes the end inset in the same way.
                    contentWindowInsets = if (rail && connected) ScaffoldDefaults.contentWindowInsets
                        .only(if (ui.item != null) WindowInsetsSides.Top + WindowInsetsSides.Bottom
                            else WindowInsetsSides.Top + WindowInsetsSides.End + WindowInsetsSides.Bottom)
                        else ScaffoldDefaults.contentWindowInsets, bottomBar = {
                    // Without the navigation bar under it, the mini player keeps clear of the system
                    // bars itself; the bottom one, and the end one where three-button navigation sits.
                    val sides = if (rail) Modifier.windowInsetsPadding(
                        WindowInsets.systemBars.only(WindowInsetsSides.End + WindowInsetsSides.Bottom)) else Modifier
                    val miniBar: @Composable () -> Unit = {
                        // Sideways, the player is a panel beside the list instead (mockup B).
                        // It stays while the player is open, since the player grows out of it and shrinks
                        // back into it (PlayerMorph); the player covers it meanwhile.
                        AnimatedVisibility(visible = ui.item != null && !(rail && connected),
                            enter = slideInVertically(motionSpatial()) { it } + fadeIn(motionShort()),
                            exit = slideOutVertically(motionSpatial()) { it } + fadeOut(motionShort())) {
                            // In the song cover's colours, as Now Playing is, so the player grows out of a
                            // mini player already wearing them; the navigation bar keeps the library's.
                            ArtworkTheme(ui.item) {
                                MiniPlayer(ui, position, player != null,
                                    active = connected && player != null && ui.item != null && !overlayOpen,
                                    sheet = sheet,
                                    open = {
                                        if (connected && player != null && playback.ui.item != null && !overlayOpen)
                                            playerOpen = true
                                    },
                                    toggle = { if (ui.playing) player?.pause() else player?.play() },
                                    next = { player?.seekToNextMediaItem() },
                                    previous = { player?.seekToPreviousMediaItem() }, morph = morph,
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = barTint), floating = floating,
                                    modifier = if (floating) Modifier.clip(CAPSULE).frostedBehind(frost, frost?.bars, colors.background)
                                        .backdropBlur(BlurRadiusSpec.uniform(GLASS_BLUR), CAPSULE, enabled = systemBlur) else Modifier)
                            }
                        }
                    }
                    val navBar: @Composable () -> Unit = {
                        AnimatedVisibility(visible = connected && !rail,
                            enter = slideInVertically(motionSpatial()) { it } + fadeIn(motionShort()),
                            exit = slideOutVertically(motionSpatial()) { it } + fadeOut(motionShort())) {
                            // Material 3 Expressive's flexible navigation bar, shorter, with a pill behind
                            // the chosen tab's icon.
                            // 6 dp more room above the pill than the flexible bar's own: with no edge to the
                            // glass, its tight top made the bar look cut short (the user's layout-bounds
                            // check on the Pixel). Added as an inset, so the bar's tint covers it.
                            // Floating, a container colour: the page's own would vanish into the list as Solid.
                            if (floating) FloatingTabs(Tab.entries.map { it.name }, tab.ordinal, colors.surfaceContainer.copy(alpha = barTint),
                                select = { tab = Tab.entries[it]; fromSearch = false }, height = appearance.floatTabHeight.dp,
                                tuck = tuck, only = if (appearance.tuckIn) tuck else 0f, expand = { tucked = false },
                                modifier = Modifier.clip(CAPSULE).frostedBehind(frost, frost?.tabs, colors.background)
                                    .backdropBlur(BlurRadiusSpec.uniform(GLASS_BLUR), CAPSULE, enabled = systemBlur)) { TabIcon(Tab.entries[it]) }
                            else ShortNavigationBar(containerColor = colors.background.copy(alpha = barTint),
                                windowInsets = ShortNavigationBarDefaults.windowInsets.add(WindowInsets(top = NAV_BAR_TOP_ROOM))) {
                                Tab.entries.forEach { destination ->
                                    ShortNavigationBarItem(selected = tab == destination,
                                        onClick = { tab = destination; fromSearch = false },
                                        icon = { TabIcon(destination) }, label = { Text(destination.name) })
                                }
                            }
                        }
                    }
                    if (floating) FloatingStack({ tuck }, appearance.tuckIn, sides.windowInsetsPadding(WindowInsets.navigationBars)
                        .padding(start = FLOAT_MARGIN, end = FLOAT_MARGIN, bottom = FLOAT_MARGIN),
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
                        LocalQueueSong provides queueFromSwipe.takeIf { player != null && connected }) {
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
                        // Tabs are siblings, so this fades with a small lift rather than sliding sideways.
                        AnimatedContent(if (connected) tab else null, transitionSpec = {
                            (fadeIn(motionMedium()) + slideInVertically(motionSpatial()) { it / 24 })
                                .togetherWith(fadeOut(motionShort()))
                        }, label = "screen") { shown ->
                            when (shown) {
                                null -> ConnectScreen(model, ::allowLocalNetwork)
                                Tab.Settings -> {
                                    // On this device sits a step below Settings, with the same
                                    // predictive Back as a Library page (issue #658).
                                    val shift = with(LocalDensity.current) { LIBRARY_PAGE_SHIFT.roundToPx() }
                                    val savedState = remember { SeekableTransitionState(savedOpen) }
                                    val savedPeek = remember { BackPeek() }
                                    LaunchedEffect(savedOpen) { savedPeek.interrupt(); savedState.animateTo(savedOpen); if (savedPeek.active) savedPeek.reset() }
                                    val savedTransition = rememberTransition(savedState, label = "saved copies")
                                    val savedPeekScope = rememberCoroutineScope()
                                    // Registered after the app's own handlers, so it takes the gesture
                                    // over Settings' plain Back while On this device is open.
                                    PredictiveBackHandler(savedOpen && tab == Tab.Settings && !overlayOpen && !sheet.previewing) { events ->
                                        val gesture = savedPeek.begin()
                                        try {
                                            // A Back with no progress (a button) shows no card, and the
                                            // step's own slide plays instead (BackPeek.follow).
                                            events.collect { event -> savedPeek.follow(event) { savedState.seekTo(0f, false) } }
                                            if (savedPeek.active) savedPeek.commit.animateTo(1f, motionShort())
                                            if (savedPeek.owns(gesture)) savedOpen = false
                                        } catch (cancelled: CancellationException) {
                                            if (savedPeek.active) savedPeek.restore(savedPeekScope, gesture) {
                                                // Not the spatial spring's overshoot: the card's size is
                                                // clamped at full, so it would stop dead instead of settling.
                                                savedPeek.progress.animateTo(0f, motionSpatialFull())
                                                savedState.snapTo(true)
                                                savedPeek.reset()
                                            }
                                            throw cancelled
                                        }
                                    }
                                    savedTransition.AnimatedContent(transitionSpec = {
                                        if (savedPeek.active) peekTransform() else stepTransform(forward = targetState, shift)
                                    }) { open ->
                                        val leaving = transition.targetState != EnterExitState.Visible
                                        Box(Modifier.fillMaxSize().leaving(leaving).then(when {
                                            !savedPeek.active -> Modifier
                                            leaving -> Modifier.peekCard(savedPeek, colors.background)
                                            else -> Modifier.peekParent(savedPeek)
                                        })) {
                                            if (open) SavedCopies(model.saved, ui.item?.mediaId, player != null, savedCardUnavailable,
                                                ::playSaved, ::removeSaved, model.savedSnapshot?.count ?: 0L, model.savedOffset,
                                                model.savedBusy, model.savedError, model::showSavedPage, model::refreshSaved, model.savedPreparing, model::cancelSavedPlayback, back = { savedOpen = false })
                                            else SettingsScreen(model, appearance, openSaved = { savedOpen = true }) {
                                                player?.stop(); player?.clearMediaItems(); model.disconnect()
                                                // Nothing from the server just left is shown again or kept on disk.
                                                val disk = ArtworkStore.disk(context)
                                                scope.launch(Dispatchers.IO) { forgetArtwork(disk) }
                                                openOrigin = null; openId = null; closeArtist(); closeAlbum()
                                                songList = LazyListState(); artistList = LazyListState(); albumGrid = LazyGridState()
                                                playlistList = LazyListState()
                                                libraryBar = TopAppBarState(-Float.MAX_VALUE, 0f, 0f)
                                                lyricsOpen = false; queueOpen = false; playerOpen = false; tab = Tab.Library; fromSearch = false
                                                searchOpen = false; savedOpen = false
                                            }
                                        }
                                    }
                                }
                                // Offline, the library is the saved copies, each its own Unverified entry (#213).
                                Tab.Library -> if (model.offline) {
                                    SavedCopies(model.saved, ui.item?.mediaId, player != null, savedCardUnavailable,
                                        ::playSaved, ::removeSaved, model.savedSnapshot?.count ?: 0L, model.savedOffset,
                                        model.savedBusy, model.savedError, model::showSavedPage, model::refreshSaved, model.savedPreparing, model::cancelSavedPlayback)
                                } else {
                                    val page = libraryPage(openList?.id, artistPage, artistKey, albumPage, albumKey)
                                    val shift = with(LocalDensity.current) { LIBRARY_PAGE_SHIFT.roundToPx() }
                                    // Opening a playlist or an artist steps down a level, so the page
                                    // moves along the reading direction; Back reverses it. Back itself is
                                    // still decided above, from the logical state, never from here.
                                    // Seekable, so a held Back gesture can show the page it leads to
                                    // underneath while the page on show shrinks away (issue #658).
                                    val pageState = remember { SeekableTransitionState(page) }
                                    val peek = remember { BackPeek() }
                                    // Keyed on the tab as well: a card that left for Search stays gone
                                    // while this tab fades out, and is put right if the tab comes back.
                                    LaunchedEffect(page, tab) {
                                        peek.interrupt(); pageState.animateTo(page)
                                        if (peek.active && tab == Tab.Library) peek.reset()
                                    }
                                    val pageTransition = rememberTransition(pageState, label = "library page")
                                    val backTo = libraryBackPage(page, fromSearch)
                                    // Back to Search has no Library page to show underneath: the page on
                                    // show shrinks as a card over the app's ground.
                                    val backToSearch = libraryBackLeavesForSearch(page, fromSearch)
                                    val peekScope = rememberCoroutineScope()
                                    // Registered after the app's own Back handler, so it takes the gesture
                                    // while a Library page is open; never while the player is open or
                                    // being carried up, which have Back of their own.
                                    PredictiveBackHandler(target == BackTarget.Playlist && (backTo != null || backToSearch) && !sheet.previewing) { events ->
                                        val from = page
                                        val to = backTo
                                        val gesture = peek.begin(alone = to == null)
                                        try {
                                            // Let go: the card fades away, and the page it covered is already
                                            // there. A Back with no progress (a button) shows no card, and the
                                            // page's own transition plays instead (BackPeek.follow).
                                            events.collect { event -> peek.follow(event) { if (to != null) pageState.seekTo(0f, to) } }
                                            if (peek.active) peek.commit.animateTo(1f, motionShort())
                                            if (peek.owns(gesture)) closePage()
                                        } catch (cancelled: CancellationException) {
                                            if (peek.active) peek.restore(peekScope, gesture) {
                                                peek.progress.animateTo(0f, motionSpatialFull())
                                                if (to != null) pageState.snapTo(from)
                                                peek.reset()
                                            }
                                            throw cancelled
                                        }
                                    }
                                    SharedTransitionLayout {
                                    val shared = this
                                    pageTransition.AnimatedContent(contentKey = { it.key },
                                        transitionSpec = { if (peek.active) peekTransform() else libraryPageTransform(shift) }) { shown ->
                                        val leaving = transition.targetState != EnterExitState.Visible
                                        // The pages share their pictures while one replaces another (motion pass 2),
                                        // but not while Back is previewing: a shared cover is drawn above the pages
                                        // and would come apart from the card as it shrinks.
                                        CompositionLocalProvider(LocalSharedMotion provides if (peek.active) null else SharedMotion(shared, this)) {
                                        Box(Modifier.fillMaxSize().leaving(leaving)
                                            .then(when {
                                                !peek.active -> Modifier
                                                peek.alone -> Modifier.peekBackdrop(peek).peekCard(peek, colors.background)
                                                leaving -> Modifier.peekCard(peek, colors.background)
                                                else -> Modifier.peekParent(peek)
                                            })) {
                                            when (shown) {
                                                is LibraryPage.Album -> {
                                                    val album = keptWhileLeaving(leaving,
                                                        openAlbum?.takeIf { it.key == shown.albumKey })
                                                    val title = keptWhileLeaving(leaving, albumTitle.orEmpty())
                                                    val sourceKey = "album:${shown.albumKey}"
                                                    val albumTracks = album?.tracks.orEmpty()
                                                    val activeIndex = remember(albumTracks, model.endpoint, ui.item?.mediaId,
                                                        ui.occurrenceKey, sourceKey, model.activeQueueOrigin) {
                                                        activeTrackIndex(albumTracks, model.endpoint, ui.item?.mediaId,
                                                            ui.occurrenceKey, sourceKey, model.activeQueueOrigin)
                                                    }
                                                    LibraryPane(model.busy, { model.connect() }) {
                                                        AlbumPage(album, title, model.endpoint, activeIndex, ui.playing, player != null,
                                                            backLabel = when {
                                                                shown.fromArtist != null -> "Back to artist"
                                                                fromSearch -> "Back to search"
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
                                                    val activeIndex = remember(artistTracks, model.endpoint, ui.item?.mediaId,
                                                        ui.occurrenceKey, sourceKey, model.activeQueueOrigin) {
                                                        activeTrackIndex(artistTracks, model.endpoint, ui.item?.mediaId,
                                                            ui.occurrenceKey, sourceKey, model.activeQueueOrigin)
                                                    }
                                                    LibraryPane(model.busy, { model.connect() }) {
                                                        ArtistPage(artist, name, appearsOn, model.endpoint, activeIndex, ui.playing,
                                                            player != null, keptWhileLeaving(leaving, artistPageList),
                                                            backLabel = if (fromSearch) "Back to search" else "Back to artists",
                                                            actions = { actionTrack = it; actionList = artistTracks; actionSourceKey = sourceKey }, back = { closePage() },
                                                            playAll = { shuffle -> artist?.let { playAll(it.tracks, shuffle, sourceKey) } },
                                                            // Opened over this page, so Back returns here.
                                                            openAlbum = { albumOrigin = origin; albumKey = it.key; albumTitle = it.title }) { track, index ->
                                                            startQueue(artistTracks, track, sourceKey, index)
                                                        }
                                                    }
                                                }
                                                LibraryPage.Top ->
                                                    // Greeting, chips, then the list; only the list pulls, and
                                                    // the greeting unfolds before a pull begins.
                                                    LibraryTop(all.size, library.view, library::choose,
                                                        model.busy, { model.connect() }, libraryBar, titled = !rail, offline = model.offline) {
                                                        when (library.view) {
                                                            // A new order starts from its top, rather than
                                                            // wherever the previous first row now sits.
                                                            LibraryView.Songs -> Column {
                                                                val songsSource = "songs:${library.songOrder.name}"
                                                                val activeIndex = remember(songs, model.endpoint, ui.item?.mediaId,
                                                                    ui.occurrenceKey, songsSource, model.activeQueueOrigin) {
                                                                    if (songs == null) -1 else activeTrackIndex(songs, model.endpoint, ui.item?.mediaId,
                                                                        ui.occurrenceKey, songsSource, model.activeQueueOrigin)
                                                                }
                                                                // Counted like Albums and Artists (#16 QA).
                                                                if (!songs.isNullOrEmpty()) SortBar("${songs.size} ${if (songs.size == 1) "song" else "songs"}",
                                                                    SongOrder.entries, library.songOrder, { it.label }) {
                                                                    library.chooseSongOrder(it); songList = LazyListState()
                                                                }
                                                                // Plays on in the order shown; an order still being sorted is
                                                                // loading, not empty, and starts nothing.
                                                                TrackList(songs.orEmpty(), model.endpoint, activeIndex, player != null, ui.playing, actions = { actionTrack = it; actionList = songs.orEmpty(); actionSourceKey = songsSource },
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
                                                                // The order sits under Jump back in, inside the grid.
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
                                                            val activeIndex = remember(tracks, model.endpoint, ui.item?.mediaId,
                                                                ui.occurrenceKey, sourceKey, model.activeQueueOrigin) {
                                                                activeTrackIndex(tracks, model.endpoint, ui.item?.mediaId,
                                                                    ui.occurrenceKey, sourceKey, model.activeQueueOrigin)
                                                            }
                                                            TrackList(tracks, model.endpoint, activeIndex, player != null, ui.playing, actions = { actionTrack = it; actionList = tracks; actionSourceKey = sourceKey },
                                                                emptyText = "This playlist is empty. Add local music in Tauon, then refresh.",
                                                                // Play, Shuffle and Download all, as on an album or an artist
                                                                // (#112 for the download).
                                                                header = {
                                                                    item(key = "actions", contentType = "actions") {
                                                                        PlayAllButtons(player != null && tracks.any { it.playable }, { playAll(tracks, it, sourceKey) }, tracks, model.endpoint)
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
                                    val searchActiveIndex = remember(search.tracks, model.endpoint, ui.item?.mediaId,
                                        ui.occurrenceKey, model.activeQueueOrigin) {
                                        activeTrackIndex(search.tracks, model.endpoint, ui.item?.mediaId,
                                            ui.occurrenceKey, "search", model.activeQueueOrigin)
                                    }
                                    SearchScreen(query, { query = it }, searchOpen, { searchOpen = it }, search.searching,
                                        browseArtists, browseAlbums, model.endpoint, openArtistPage, openAlbumPage,
                                        recent = recentSearches.items, submit = { recentSearches.remember(it) }, clearRecent = { recentSearches.clear() }) {
                                        TrackList(search.tracks, model.endpoint, searchActiveIndex, player != null && songs != null, ui.playing, actions = { actionTrack = it; actionList = songs.orEmpty(); actionSourceKey = songsSource },
                                            emptyText = searchEmptyText(query, search.searching, search.completed), state = searchList,
                                            header = { searchCollection(foundArtists, foundAlbums, model.endpoint, openArtistPage, openAlbumPage) }) { track, _ ->
                                            // A search finds where to start, not what to play: the song plays on
                                            // through the whole library in the Songs order, so Next and Shuffle
                                            // reach every song rather than only the few that matched.
                                            // The keyboard goes, so the mini player shows what started.
                                            // Only in the current Songs order; while it is still sorting, nothing starts.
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
                // A phone on its side: the player sits beside the list rather than under it
                // (mockup B), clear of the status bar, the navigation bar and a side cutout.
                AnimatedVisibility(visible = rail && connected && ui.item != null,
                    enter = slideInHorizontally(motionSpatial()) { it } + fadeIn(motionShort()),
                    exit = slideOutHorizontally(motionSpatial()) { it } + fadeOut(motionShort())) {
                    // Lyrics and Queue are layered over the player, so they open it too; Back from
                    // either then steps down through Now Playing, as it does when they are opened there.
                    fun openPlayer(): Boolean {
                        if (connected && player != null && playback.ui.item != null) playerOpen = true
                        return playerOpen
                    }
                    PlayerPanel(ui, position, revision, player,
                        open = { if (!overlayOpen) openPlayer() },
                        lyrics = { if (openPlayer()) lyricsOpen = true },
                        queue = { if (openPlayer()) queueOpen = true },
                        modifier = Modifier.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout)
                            .only(WindowInsetsSides.Top + WindowInsetsSides.End + WindowInsetsSides.Bottom))
                            .padding(top = 8.dp, end = 12.dp, bottom = 8.dp))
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
            // Dims the library under the player, so a player being dragged, closed or previewed
            // by Back reads as a sheet over it rather than more of the same surface, and is gone
            // entirely once the player has closed.
            // Also shown while a preview is rising, so new touches cannot reach the library under
            // it; a finger already down keeps its own stream, so the drag itself carries on.
            // It deepens with the player's growth (PlayerMorph), so a drag that has barely begun,
            // or has come back down, dims nothing, the mini player included.
            AnimatedVisibility(visible = (overlayOpen && !playerCovered) || sheet.previewing, enter = fadeIn(motionMedium()),
                exit = fadeOut(motionMedium())) {
                PlayerScrim { morph.scrimFactor() }
            }
            // The player rises from the bottom, where the mini player it grew out of sits, and
            // shrinks while a Back gesture is deciding whether to close it.
            // In the colours of the song's cover, which fade from one song to the next.
            ArtworkTheme(ui.item) {
            // Captured here, where the cover's scheme is in force, for the mini player's face below.
            val tinted = MaterialTheme.colorScheme
            PlayerHost(sheet, open = playerShown, covered = playerCovered, backdrop = ui.item?.mediaMetadata?.artworkUri?.toString(), morph = morph,
                // The mini player as the panel starts: its colour and content, in the cover's colours
                // exactly as the mini player draws them. Under glass that is its translucent tint, over
                // the same blurred library the mini player shows (frostedPanel), thickening to Now
                // Playing's colour as the panel grows.
                miniColor = tinted.surfaceVariant.copy(alpha = barTint), frost = frost, libraryGround = colors.background, face = {
                    MaterialTheme(colorScheme = tinted) {
                        CompositionLocalProvider(LocalContentColor provides tinted.onSurfaceVariant) {
                            // Its cover shows until the flying one takes over, which needs Now
                            // Playing laid out first: without it, the first frame of a drag
                            // showed an empty space where the cover had been.
                            MiniPlayerFace(ui, position, ready = player != null, toggle = {}, next = {}, floating = floating,
                                cover = Modifier.graphicsLayer { alpha = if (morph.frame() != null) 0f else 1f })
                        }
                    }
                }, preview = {
                // On a view, Back only returns to the cover, so the player does not shrink as if closing.
                rememberPlayerBackPreview(playerShown && playerView == PlayerView.Cover) { if (playerGestureCommits(target)) goBack() }
            }) {
                // Only a player that is actually on screen carries the drag: an outgoing one hands
                // nothing down, so its detector goes with it rather than moving what comes next.
                NowPlayingOverlay(ui, position, revision, player, sheet.takeIf { playerShown },
                    lyricsAvailable = playingLyrics,
                    more = playingTrack?.let { track -> { actionTrack = track; actionList = emptyList(); actionFromPlayer = true } },
                    // Guarded, so a drag that ends after Lyrics opened over the player, or after
                    // the player has gone, cannot put away whatever took its place.
                    collapse = { if (playerShown) playerOpen = false },
                    queue = { queueOpen = true }, morph = morph,
                    view = playerView, setView = { playerView = it }, viewBack = target == BackTarget.PlayerView,
                    lyricsBody = { LyricsScreen(ui.item, embedded = true, position = position, seek = { player?.seekTo(it) }) { playerView = PlayerView.Cover } },
                    queueBody = { QueueScreen(player, revision, ui.playing, embedded = true) { playerView = PlayerView.Cover } }) { lyricsOpen = true }
            }
            }
            // The cover flying between the mini player and Now Playing while the player grows or
            // shrinks, over both (PlayerMorph). Only while any of the player is on screen.
            if (!playerCovered && playerSheetPresent(playerShown, sheet.onScreen)) MorphingCover(morph, ui.item?.mediaMetadata?.artworkUri?.toString())
            FullScreenOverlay(lyricsCover, { overlayPeeking = it }, close = { lyricsOpen = false }) {
                LyricsScreen(ui.item, position = position, seek = { player?.seekTo(it) }) { lyricsOpen = false }
            }
            FullScreenOverlay(queueCover, { overlayPeeking = it }, close = { queueOpen = false }) {
                QueueScreen(player, revision, ui.playing) { queueOpen = false }
            }
            // Overlay notices stay above the player instead of resizing artwork or hiding behind it.
            if (playerShown && !lyricsShown && !queueShown) SnackbarHost(snackbar,
                Modifier.align(androidx.compose.ui.Alignment.BottomCenter).safeDrawingPadding().padding(12.dp)) { data ->
                SurfaceSnackbar(queueNotices.observeAction(data), surface)
            }
            if (loudnessDetails) AlertDialog(onDismissRequest = { loudnessDetails = false },
                title = { Text("Loudness tags missing") },
                text = { Text("Add ReplayGain tags to this song on your computer. Muon uses an estimate from other songs when available; otherwise its volume stays unchanged.") },
                confirmButton = { TextButton(onClick = { loudnessDetails = false }) { Text("Got it") } })
        }
    }
}

@Composable
private fun TabIcon(destination: Tab) {
    MuonIcon(when (destination) { Tab.Library -> "library"; Tab.Search -> "search"; Tab.Settings -> "settings" })
}

/** What a Back press acts on, named in the order the screens are stacked. */
internal enum class BackTarget { None, Lyrics, Queue, PlayerView, Player, Tab, Playlist }

/** [playerViewShown]: the open player shows Lyrics or Up next in place of its cover, which Back returns to. */
internal fun backTarget(connected: Boolean, lyricsShown: Boolean, overlayOpen: Boolean,
    onLibraryTab: Boolean, playlistOpen: Boolean, queueShown: Boolean = false, playerViewShown: Boolean = false): BackTarget = when {
    !connected -> BackTarget.None
    lyricsShown -> BackTarget.Lyrics
    queueShown -> BackTarget.Queue
    overlayOpen && playerViewShown -> BackTarget.PlayerView
    overlayOpen -> BackTarget.Player
    !onLibraryTab -> BackTarget.Tab
    playlistOpen -> BackTarget.Playlist
    else -> BackTarget.None
}

/**
 * Whether a Back gesture that began over the player should still act when it is let go.
 *
 * A held gesture outlives the state it started in: `PredictiveBackHandler` hands it to a coroutine
 * and, in activity-compose 1.11.0, does not cancel it when the handler stops being enabled. Lyrics
 * can open over the player meanwhile, or the player can be closed by its own button or by the
 * queue emptying. Lyrics is part of what the gesture was aiming at, so Back acts on it; a player
 * that has gone is not, and sending the user back a tab they never aimed at would be a surprise,
 * so the gesture is let go without navigating.
 */
internal fun playerGestureCommits(target: BackTarget): Boolean =
    target == BackTarget.Lyrics || target == BackTarget.Queue || target == BackTarget.PlayerView || target == BackTarget.Player

/** Material's modal-sheet scrim opacity (`ScrimTokens.ContainerOpacity` in material3 1.4.0). */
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
 * A surface that covers the tabs and insets itself, because the scaffold below cannot reach it.
 * Material's own `Surface` already blocks touches from reaching what it covers, so nothing here
 * adds a click target that a screen reader would announce. Lyrics and Queue use this; the player
 * has [PlayerHost], because its position is driven by gestures as well as by being opened.
 *
 * Like [PlayerHost], once it is no longer [visible] and only sliding away, its content leaves the
 * accessibility tree and a non-semantic cover takes new touches, so the outgoing screen cannot be
 * tapped or read while what replaces it is already in use. A touch already in progress keeps its
 * own stream, and hardware keyboard focus is not changed by this.
 */
@Composable
private fun FullScreenOverlay(state: MutableTransitionState<Boolean>, peeking: (Boolean) -> Unit, close: () -> Unit,
    content: @Composable () -> Unit) {
    val visible = state.targetState
    AnimatedVisibility(visibleState = state,
        enter = slideInVertically(motionSpatialFull()) { it } + fadeIn(motionShort()),
        exit = slideOutVertically(motionSpatialFull()) { it } + fadeOut(motionShort())) {
        // A held Back gesture shrinks the overlay to a card over Now Playing, like a Library page
        // (issue #658). After a commit the card has already faded, so the slide out shows nothing;
        // a Back with no gesture behind it shows no card and slides out like the close button.
        val peek = remember { BackPeek() }
        val peekScope = rememberCoroutineScope()
        val currentClose by rememberUpdatedState(close)
        val currentPeeking by rememberUpdatedState(peeking)
        DisposableEffect(Unit) { onDispose { currentPeeking(false) } }
        LaunchedEffect(visible) {
            peek.interrupt()
            if (visible) peek.reset()
            currentPeeking(false)
        }
        // Composed after the app's own handlers and the player's, so it takes Back while on show.
        PredictiveBackHandler(visible) { events ->
            val gesture = peek.begin()
            try {
                // A Back with no progress (a button) shows no card, and the overlay's own exit plays.
                events.collect { event -> peek.follow(event) { currentPeeking(true) } }
                if (peek.active) peek.commit.animateTo(1f, motionShort())
                if (peek.owns(gesture)) currentClose()
            } catch (cancelled: CancellationException) {
                if (peek.active) peek.restore(peekScope, gesture) {
                    peek.progress.animateTo(0f, motionSpatialFull())
                    peek.reset()
                    currentPeeking(false)
                }
                throw cancelled
            }
        }
        val ground = MaterialTheme.colorScheme.background
        Surface(Modifier.fillMaxSize().then(if (peek.active) Modifier.peekCard(peek, ground) else Modifier), color = ground) {
            Box(Modifier.safeDrawingPadding()) {
                Box(if (visible) Modifier else Modifier.clearAndSetSemantics {}) { content() }
                if (!visible) Box(Modifier.matchParentSize().pointerInput(Unit) {})
            }
        }
    }
}

/**
 * The player's own host, positioned only by [sheet].
 *
 * It is composed while the player is logically [open], from zero progress, so an opening sheet can
 * be measured and animated in; and kept while any of it is still on screen, so it can leave. Anything
 * remembered inside — including [preview]'s Back gesture state — therefore lasts exactly as long as
 * the player is on screen, as it did inside the old transition.
 *
 * On its way out the player is no longer the thing being used: its content leaves the accessibility
 * tree and a non-semantic cover takes its touches, so partly visible controls cannot be tapped or
 * focused while they slide away.
 */
@Composable
private fun PlayerHost(sheet: PlayerSheet, open: Boolean, covered: Boolean, backdrop: String?, morph: PlayerMorph,
    miniColor: Color, frost: Frost?, libraryGround: Color, face: @Composable () -> Unit,
    preview: @Composable () -> PlayerBackPreview?, content: @Composable () -> Unit) {
    // Under a Queue or Lyrics that has fully covered it, nothing of the player would show.
    if (covered || !playerSheetPresent(open, sheet.onScreen)) return
    // Two layers, each owning its own properties: the sheet moves the surface, the Back preview
    // scales and drifts it, and neither writes what the other reads. On pure black the sheet also
    // outlines its top edge, since nothing else can show where the player ends.
    val colors = MaterialTheme.colorScheme
    val edge = colors.outlineVariant.takeIf { colors.background == Color.Black }
    val ground = colors.background
    // The flying cover is drawn outside this surface and has to follow the preview's layer, so the
    // morph is told about it; and the preview lets go as the sheet closes (playerBackHeld).
    val back = preview()
    DisposableEffect(morph, back) { morph.back = back; onDispose { if (morph.back === back) morph.back = null } }
    // The panel paints its own ground: Now Playing's, or, while it grows out of the mini player, the
    // mini player's [miniColor] turning into it (PlayerMorph), over the mini player's glass when the
    // bars are frosted ([frost]). Read in the draw phase.
    Surface(Modifier.fillMaxSize()
        .playerSheet(sheet, WindowInsets.safeDrawing, edge, morph).playerBackPreview(back) { morph.backHeld() }
        .frostedPanel(frost, libraryGround) { morph.growing() }
        .drawBehind { drawRect(morph.panelColor(miniColor, ground)) },
        color = Color.Transparent, contentColor = colors.onBackground) {
        // The cover's glass (CoverBackdrop.kt) fills the whole sheet, status bar included, and arrives
        // with Now Playing's colour while the panel grows.
        if (showCoverBackdrop(Expressive.blur, colors.background))
            CoverBackdrop(backdrop, Modifier.graphicsLayer { alpha = morph.backdropAlpha() })
        // The mini player's own content, where it was, while the panel grows out of it; beneath Now
        // Playing, fading out as that fades in. It is a picture of the mini player: it takes no touch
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
        // The content gives back the top inset as the sheet drops below the status bar.
        // Measured at the sheet's own top left, before the inset it gives back, so the flying cover
        // can find Now Playing's cover inside it; and faded in while it grows (PlayerMorph).
        Box(Modifier.onGloballyPositioned { morph.body = it }.graphicsLayer { alpha = morph.contentAlpha() }
            .reclaimTopInset(sheet, WindowInsets.safeDrawing).safeDrawingPadding()) {
            Box(if (open) Modifier else Modifier.clearAndSetSemantics {}) { content() }
            if (!open) Box(Modifier.matchParentSize().pointerInput(Unit) {})
        }
    }
}

/** A deferred explicit smaller choice cannot replace a newer queue/server/mode decision. */
private data class LiveQueueChoice(val track: TauonTrack, val endpoint: ServerEndpoint,
    val player: MediaController, val stamp: QueueActionStamp, val repeat: Int, val shuffle: Boolean?)
