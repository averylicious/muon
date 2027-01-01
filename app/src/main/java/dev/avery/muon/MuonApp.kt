package dev.avery.muon

import androidx.activity.BackEventCompat
import androidx.activity.compose.PredictiveBackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.SeekableTransitionState
import androidx.compose.animation.core.rememberTransition
import android.os.Build
import android.os.SystemClock
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalViewConfiguration
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.LocalActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import androidx.compose.ui.zIndex
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.ExperimentalSharedTransitionApi
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.expandHorizontally
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkHorizontally
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.blur.BlurRadiusSpec
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.media3.session.MediaController
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** Now Playing is not a tab but an overlay over them, so opening it keeps the tab underneath. */
private enum class Tab { Library, Search, Settings }

@OptIn(ExperimentalSharedTransitionApi::class)
@Composable
fun MuonApp(player: MediaController?, controllerError: String?, model: LibraryModel = viewModel(),
    darkTheme: Boolean = androidx.compose.foundation.isSystemInDarkTheme(),
    appearance: AppearanceSettings = rememberAppearanceSettings()) {
    val effectiveDark = resolveDarkTheme(appearance.theme, darkTheme)
    MuonTheme(darkTheme = effectiveDark, dynamicColor = appearance.palette == PaletteChoice.MaterialYou,
        blackSurfaces = useBlackSurfaces(appearance.amoled, effectiveDark)) {
        val colors = MaterialTheme.colorScheme
        var tab by rememberSaveable { mutableStateOf(Tab.Library) }
        // A boolean rather than a navigation library: the player sits above whichever tab is showing.
        var playerOpen by rememberSaveable { mutableStateOf(false) }
        var playerView by rememberSaveable { mutableStateOf(PlayerView.Cover) }
        var backdropLab by remember { mutableStateOf(false) }
        LaunchedEffect(playerOpen) { if (!playerOpen) playerView = PlayerView.Cover }
        var settingsPage by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
        val settingsPlace = rememberSettingsPlace()
        val panel = rememberPlayerPanelState()
        // The Library over saved songs while Tauon is there too; with Tauon away it shows nothing else.
        var savedChosen by rememberSaveable { mutableStateOf(false) }
        val savedOnly = savedChosen || model.offline
        // The tab a link to the saved songs was followed from, which Back returns to; null once they are chosen by the switch.
        var savedFrom by rememberSaveable { mutableStateOf<Tab?>(null) }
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
            val result = snackbar.showSnackbar("No loudness tags for this song.", actionLabel = "Details",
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
        // The pages behind the open one, nearest last.
        var passed by rememberSaveable(stateSaver = PassedPage.ListSaver) { mutableStateOf(emptyList<PassedPage>()) }
        // The album or artist open in the offline library ([SavedGroup]).
        var offlineGroup by rememberSaveable { mutableStateOf<String?>(null) }
        // Where each library list was, and how far the greeting had folded, held here so they outlive an
        // open page and a trip to another tab. The views share one fold, so every list is kept: keeping only
        // some would leave one back at its top under a folded greeting. Disconnecting starts them afresh, so
        // another server's library never opens part-way down.
        var songList by rememberSaveable(stateSaver = LazyListState.Saver) { mutableStateOf(LazyListState()) }
        var artistList by rememberSaveable(stateSaver = LazyListState.Saver) { mutableStateOf(LazyListState()) }
        var playlistList by rememberSaveable(stateSaver = LazyListState.Saver) { mutableStateOf(LazyListState()) }
        // The open artist's page keeps its place while one of its albums is open; another artist starts at the top.
        val artistPageList = rememberSaveable(artistKey, saver = LazyListState.Saver) { LazyListState() }
        var albumList by rememberSaveable(stateSaver = LazyListState.Saver) { mutableStateOf(LazyListState()) }
        var libraryBar by rememberSaveable(stateSaver = TopAppBarState.Saver) { mutableStateOf(TopAppBarState(
            initialHeightOffsetLimit = -Float.MAX_VALUE, initialHeightOffset = 0f, initialContentOffset = 0f)) }
        // Ignore the initial effect after recreation: the saveable lists already hold their places.
        // Only a real change between Tauon and saved songs leaves the open saved page.
        var browsingSaved by remember(model) { mutableStateOf(savedOnly) }
        LaunchedEffect(model, savedOnly) {
            if (browsingSaved == savedOnly) return@LaunchedEffect
            browsingSaved = savedOnly
            offlineGroup = null
        }
        val savedPlaces = rememberOfflinePlaces()
        var query by rememberSaveable { mutableStateOf("") }
        val recentSearches = rememberRecentSearches()
        // Whether the open library page was opened from Search, which Back then returns to.
        var openedFromSearch by rememberSaveable { mutableStateOf(false) }
        // The search bar's expansion, kept here so a page opened from the results comes back to them.
        var searchOpen by rememberSaveable { mutableStateOf(false) }
        var searchBar by rememberSaveable(stateSaver = TopAppBarState.Saver) { mutableStateOf(TopAppBarState(-Float.MAX_VALUE, 0f, 0f)) }
        val playback = rememberPlayback(player)
        // Without the fields Play and Pause change, so a toggle recomposes only the places that read
        // playback.ui themselves rather than the whole app.
        val song by remember(playback) { derivedStateOf(structuralEqualityPolicy()) { playback.ui.withoutPlayState() } }
        val position = remember(playback) { { playback.position } }
        // Read through a lambda so a player event reaches a gesture already in progress, without
        // waiting for a recomposition to carry the new value down.
        val revision = remember(playback) { { playback.revision } }
        // Offline, the saved copies show with or without a known server.
        val reached = model.endpoint != null || model.offline
        // A first connection waits for Connect's shape to finish growing, which a fast network would skip. Coming back,
        // it waits for the curtain, behind which the Library is then built.
        val art = remember { GroundArt() }
        var arrived by remember { mutableStateOf(reached) }
        LaunchedEffect(reached) {
            if (reached && !model.offline && systemAnimationsOn(context)) {
                if (art.step == ConnectStep.Connecting) delay(CONNECT_ARRIVAL_MS)
                else if (art.step == ConnectStep.Reconnecting && art.at == ArtAt.Connect && art.lands) art.close()
            } else art.curtain = Curtain.Open
            arrived = reached
        }
        val connected = reached && arrived
        val origin = model.endpoint?.origin
        val browse = rememberLibraryBrowseState(model, library, song.item?.mediaId, query, player, revision)
        val all = browse.all
        val artists = browse.artists
        val albums = browse.albums
        val songs = browse.songs
        val sortedArtists = browse.sortedArtists
        val sortedAlbums = browse.sortedAlbums
        val playingTrack = browse.playingTrack
        val playingLyrics = browse.playingLyrics
        val search = browse.search
        val foundArtists = browse.foundArtists
        val foundAlbums = browse.foundAlbums
        val browseArtists = browse.browseArtists
        val browseAlbums = browse.browseAlbums
        // Kept here so Back from a page opened from the results finds them where they were; a new
        // search starts from its top. Groups or an order arriving later keep the same completed query.
        val searchList = rememberSaveable(search.completed, saver = LazyListState.Saver) { LazyListState() }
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
        val artistPage = artistPageShown(artistSelection, connected)
        fun closeArtist() { artistOrigin = null; artistKey = null; artistName = null }
        if (artistSelection == StoredSelection.Discard) {
            LaunchedEffect(artistOrigin, artistKey, origin) { closeArtist() }
        }
        val albumSelection = storedAlbum(albumOrigin, albumKey, origin, albums)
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
        val morph = remember(sheet) { PlayerMorph(sheet).also { m -> sheet.morphTravel = { m.travel() }; sheet.sideTravel = { m.sideTravel() } } }
        val topInset = WindowInsets.safeDrawing.getTop(LocalDensity.current).toFloat()
        val pixelsInDp = LocalDensity.current.density
        val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
        SideEffect { morph.topInset = topInset; morph.dp = pixelsInDp; morph.rtl = rtl }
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
            onLibraryTab = tab == Tab.Library, playlistOpen = openList != null || artistPage || albumPage || (savedOnly && offlineGroup != null),
            playerViewShown = playerView != PlayerView.Cover)
        // Leaves the library page on show: an album opened from an artist's page goes back to that
        // page; anything else goes to the top, or back to Search if it was opened from there.
        fun closePage() {
            if (albumPage && artistPage) { closeAlbum(); return }
            passed.lastOrNull()?.let { before ->
                passed = passed.dropLast(1)
                artistOrigin = before.artistKey?.let { origin }; artistKey = before.artistKey; artistName = before.artistName
                albumOrigin = before.albumKey?.let { origin }; albumKey = before.albumKey; albumTitle = before.albumTitle
                return
            }
            openOrigin = null; openId = null; closeArtist(); closeAlbum(); offlineGroup = null
            if (openedFromSearch) { openedFromSearch = false; tab = Tab.Search }
        }
        // Open a page over a fresh Library. Only Search supplies a Search return destination;
        // the player can also open it from Settings, which must not invent a Search history.
        fun openFromOtherTab(open: () -> Unit) {
            openOrigin = null; openId = null; closeArtist(); closeAlbum(); passed = emptyList()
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
        // A page over Settings: Back closes it first, unless the player is over it.
        BackHandler(settingsPage != null && tab == Tab.Settings && !overlayOpen) { settingsPage = null }
        fun leaveSaved() { savedChosen = false; savedFrom = null }
        fun openSaved(from: Tab) {
            openOrigin = null; openId = null; closeArtist(); closeAlbum(); passed = emptyList(); offlineGroup = null
            openedFromSearch = false; playerOpen = false
            if (!model.offline) { savedChosen = true; savedFrom = from }
            tab = Tab.Library
        }
        BackHandler(savedFrom != null && savedChosen && tab == Tab.Library && offlineGroup == null && !overlayOpen) {
            savedFrom?.let { tab = it }
            leaveSaved()
        }
        LaunchedEffect(tab) { if (tab != Tab.Library && offlineGroup == null) savedFrom = null }
        // While the finger is carrying a closed player up, Back cancels that and nothing else: the
        // library underneath is hidden by the rising player and must not be navigated. Registered
        // after the app's own handler, so the dispatcher gives it the press while it is enabled.
        BackHandler(sheet.previewing) { sheet.endPreview() }
        val playbackActions = rememberPlaybackActions(model, player, all, queueNotices)
        val savedShown = savedOnly && tab != Tab.Settings
        SaveBatchCleanup()
        // Opening the list picks up a card put back in; background download/played changes coalesce and reload quietly.
        LaunchedEffect(savedShown) { if (savedShown) model.refreshSaved() }
        val showingSaved by rememberUpdatedState(!connected || (!overlayOpen && (savedOnly || tab == Tab.Search || tab == Tab.Settings)))
        LaunchedEffect(Unit) {
            // Every song of a running save changes these. Unless its copies are on screen, one read at the end will do.
            snapshotFlow {
                if (SaveBatches.batch?.active == true && !showingSaved) null
                else Triple(DownloadMarks.revision, DownloadMarks.bytes, PlayedCacheState.used)
            }.drop(1).filterNotNull().collect { model.savedLibrary.refresh(quiet = true) }
        }
        val savedLibrary by model.savedLibrary.state.collectAsState()
        val savedCardUnavailable = remember(savedShown, savedLibrary) { OfflineStore.current()?.card?.available() == false }
        val recovery = rememberPlaybackRecoveryState(model, playback, song, player, playerShown, savedLibrary, all, snackbar)
        val recoveryOnShow by rememberUpdatedState(playerShown && recovery.errorBanner !is PlaybackBannerState.Hidden)
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        // Keyed by origin: each failed load publishes a new endpoint, and restarting would reset the backoff.
        LaunchedEffect(model, lifecycle, model.awaitedServer?.origin) {
            val server = model.awaitedServer ?: return@LaunchedEffect
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                model.returnToTauon(server, lanNetworkChanges(context)) { localNetworkGranted(context) }
                // In the app's scope: coming back online ends this effect.
                if (!recoveryOnShow) scope.launch { snackbar.showBackOnTauon() }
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
        LaunchedEffect(lifecycle) {
            lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
                OfflineStore.notices.collect { said ->
                    scope.launch {
                        // Only starting or stopping a save replaces the line before it; the others wait their turn, as each says something else.
                        val result = if (said.replaces) queueNotices.show(said.text, "Undo".takeIf { said.undo != null })
                            else snackbar.showSnackbar(said.text, "Settings".takeIf { said.toSettings }, duration = SnackbarDuration.Long)
                        if (result != SnackbarResult.ActionPerformed) return@launch
                        said.undo?.invoke()
                        if (said.toSettings) { playerOpen = false; tab = Tab.Settings }
                    }
                }
            }
        }
        // Said once per limit: nothing is lost, since the oldest songs make room, but a bigger limit keeps more.
        val cacheIsFull = cacheFull(PlayedCacheState.used, PlayedCacheState.limit)
        LaunchedEffect(cacheIsFull) {
            if (!cacheIsFull) return@LaunchedEffect
            val limit = PlayedCacheState.limit
            val prefs = context.getSharedPreferences("storage", android.content.Context.MODE_PRIVATE)
            if (prefs.getLong("fullNoticed", 0L) == limit) return@LaunchedEffect
            prefs.edit().putLong("fullNoticed", limit).apply()
            val result = snackbar.showSnackbar("Cache full (${formatBytes(limit)}). Oldest songs will be removed.",
                actionLabel = "Settings", duration = SnackbarDuration.Long)
            if (result == SnackbarResult.ActionPerformed) tab = Tab.Settings
        }
        // Leaves the album on show behind the page that opens next, with the artist it stood over.
        fun pass() {
            passed = passed + PassedPage(artistKey.takeIf { artistPage }, artistName, albumKey, albumTitle)
            closeArtist(); closeAlbum()
        }
        // Go to album and Go to artist open the page over the one on show, and Back returns to it; from Search,
        // Back returns to the results.
        fun goToAlbum(album: LibraryAlbum) {
            val open = { albumOrigin = origin; albumKey = album.key; albumTitle = album.title }
            leaveSaved()
            if (tab != Tab.Library) openFromOtherTab(open)
            else { openOrigin = null; openId = null; if (albumPage && album.key != albumKey) pass(); open() }
        }
        fun goToArtist(artist: LibraryArtist) {
            val open = { artistOrigin = origin; artistKey = artist.key; artistName = artist.name }
            leaveSaved()
            if (tab != Tab.Library) openFromOtherTab(open)
            else { openOrigin = null; openId = null; if (albumPage) pass(); closeAlbum(); open() }
        }
        // Measured here rather than on the player's host, which is not composed until a preview has
        // moved it: the root is always measured and is the size the sheet will be, so the first move
        // of a preview can already be turned into a position, and that position mounts the host.
        BoxWithConstraints(Modifier.fillMaxSize().onSizeChanged { sheet.height = it.height.toFloat() }
            .onGloballyPositioned { morph.root = it }) {
            val rail = sidewaysLayout(maxWidth.value, maxHeight.value)
            // The previews need the room of both.
            val previewing = connected && tab == Tab.Settings && settingsPage != null
            val railShown = rail && connected && !previewing
            val panelShown = rail && !previewing && song.item != null
            // The library and the side panel soften under the rising player and behind the song menu. Draw
            // phase only (BlurBehind.kt).
            val menuRise = remember { MenuRise() }
            val behind = Modifier.blurBehind(sheet) { menuRise.share }
            // Bar surface (FrostedGlass.kt): with the bars along the bottom, Frosted and Tinted let the
            // lists scroll on under the mini player and navigation bar, blurred or sharp; Solid covers them.
            val surface = effectiveBarSurface(appearance.barSurface, Expressive.blur, Build.VERSION.SDK_INT,
                liquidAvailable(appearance.navBar, backdropOnThisPhone))
            // Capsules over the list, which runs on under and around them whatever their surface. Connect's mini player
            // is one already, so arriving brings the tabs in under it instead of swapping one bar for another.
            val floating = !rail && appearance.navBar == NavBarStyle.Floating
            // The floating tabs hold the search field themselves; elsewhere it is a bar of its own on the page.
            val searchInBar = floating
            BackHandler(searchInBar && searchOpen && tab == Tab.Search && !overlayOpen) { searchOpen = false }
            val seeThrough = (connected || floating) && barsSeeThrough(surface, rail)
            val glass = rememberFrost()
            val frosted = seeThrough && frostedGlassOn(surface, rail)
            // Android 17 QPR2's backdrop blurs behind the bars instead of Frost, which then records nothing.
            // The player's growing panel has no glass meanwhile: it needs Frost's copy of the page.
            val liquid = appearance.liquid.takeIf { frosted && surface == BarSurface.Liquid }
            val systemBlur = frosted && (liquid != null || appearance.backdropBars) && backdropOnThisPhone
            val frost = if (frosted && !systemBlur) glass else null
            val barTint = if (seeThrough) barTint(surface, appearance.liquid) else 1f
            var connectGone by remember { mutableStateOf(connected) }
            LaunchedEffect(connected) { if (connected) delay(CONNECT_LEAVES_MS); connectGone = connected }
            if (connectGone && !savedOnly) PrepareOfflineSongs(savedLibrary, library, savedPlaces)
            // A computer that is on without Tauon refuses at once, which would make Retry look like it did nothing.
            var asks by remember { mutableIntStateOf(0) }
            var askedJustNow by remember { mutableStateOf(false) }
            LaunchedEffect(asks) {
                if (asks == 0) return@LaunchedEffect
                askedJustNow = true
                delay(ASK_SHOWN_MS)
                askedJustNow = false
            }
            val asking = model.busy || askedJustNow
            val askTauon = { asks++; model.connect() }
            val savedSwitchWidth = remember { SwitchWidth() }
            // Each page keeps its own while it leaves, so its button still says what it did.
            val savedSwitch = { on: Boolean -> SavedSwitch(on, savedSwitchWidth) { savedChosen = !on; savedFrom = null } }
            val libraryFold = remember(savedOnly) { { (if (savedOnly) savedPlaces.bar else libraryBar).collapsedFraction } }
            val searchFold = remember { { searchBar.collapsedFraction } }
            val onSearchTop = tab == Tab.Search && searchInBar && !searchOpen
            val onLibraryTop = tab == Tab.Library && !rail && openList == null && !artistPage && !albumPage && (!savedOnly || offlineGroup == null)
            SideEffect {
                art.lands = (rail || (onLibraryTop || onSearchTop) && art.headerFits) && !overlayOpen
                art.placed = if (!connected) ArtAt.Connect else if ((onLibraryTop || onSearchTop) && art.headerFits) ArtAt.Library else ArtAt.Nowhere
                art.fold = if (onSearchTop) searchFold else libraryFold
                art.bounce = appearance.barLook.bounce
                art.away = model.offline && !asking
                art.covered = overlayOpen
                art.besidePlayer = panelShown
            }
            // Connect's panel runs on under the gesture area, and stays put as the bars come in over it.
            // Always in Settings, whose bars editor takes the bars away and must not be resized by it.
            // Sideways only the gesture area is below, which every list runs on under.
            val underBars = seeThrough || floating || rail || !connectGone || tab == Tab.Settings
            // One backdrop node for both capsules: the backdrop's cost is mostly per node.
            val mergedGlass = floating && systemBlur
            val glassGroup = remember { BackdropGroup() }
            val barsDrop = remember { BarsDrop() }
            SideEffect { if (!floating) barsDrop.px = 0 }
            SideEffect { morph.floating = floating; morph.floatRound = appearance.barLook.round }
            // Floating, a list scrolled down tucks the capsules (FloatingStack); scrolled up, or on
            // another tab, they come back.
            var tucked by remember { mutableStateOf(false) }
            val navDensity = LocalDensity.current
            val tuckScroll = remember(navDensity) {
                with(navDensity) { TuckScroll(TUCK_DISTANCE.toPx(), UNTUCK_DISTANCE.toPx()) }
            }
            val typingSearch = searchInBar && searchOpen && tab == Tab.Search
            LaunchedEffect(tab, floating, connected, typingSearch) { tucked = false; tuckScroll.reset() }
            val mayTuck by rememberUpdatedState(floating && connected && !typingSearch)
            val tuckAt = remember { Animatable(0f) }
            // Not read here: [tucked] flips as a list starts to scroll, and would compose the whole app again in that frame.
            LaunchedEffect(Unit) {
                snapshotFlow { mayTuck && tucked }.collectLatest { tuckAt.animateTo(if (it) 1f else 0f, motionSpatialFull()) }
            }
            val tuck by tuckAt.asState()
            val look = appearance.barLook
            val ime = WindowInsets.ime
            val keyboardUp by remember(ime, navDensity) { derivedStateOf { ime.getBottom(navDensity) > 0 } }
            // The mini player makes room while a search is typed.
            val miniWanted = song.item != null && !(typingSearch && keyboardUp)
            // Their editor takes the bars themselves, so they change hands within a frame, with no motion of their own.
            var barsTaken by remember { mutableStateOf(false) }
            val barsLent = settingsPage == SettingsPage.Bars && tab == Tab.Settings
            val editing = barsLent && barsTaken
            // The player's preview has none.
            val barsAway = editing || settingsPage == SettingsPage.Player && tab == Tab.Settings
            val miniShown = miniWanted && !barsAway
            val topList = if (!onLibraryTop || overlayOpen) null else if (savedOnly) when (offlineView(library.view)) {
                LibraryView.Albums -> savedPlaces.albums
                LibraryView.Artists -> savedPlaces.artists
                else -> savedPlaces.songs
            } else when (library.view) {
                LibraryView.Songs -> songList
                LibraryView.Albums -> albumList
                LibraryView.Artists -> artistList
                LibraryView.Playlists -> playlistList
            }
            val far = rememberFarDown(topList)
            val toTop: () -> Unit = {
                tucked = false; tuckScroll.reset()
                if (topList != null) scope.launch { backToTop(topList, if (savedOnly) savedPlaces.bar else libraryBar) }
            }
            val joined by animateFloatAsState(if (floating && connected && look.joined && miniWanted) 1f else 0f, motionSpatialFull(), label = "joined")
            val barHeights = remember { BarHeights() }
            val miniShape = remember(look.round) { { BarShape(look.round, BarPart.Upper, joinWhile(joined, tuck)) } }
            val tabsShape = remember(look.round) { { BarShape(look.round, BarPart.Lower, joinWhile(joined, tuck)) } }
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
            val savedActions = SavedActions(playbackActions.playSaved, playbackActions.playAllSaved, playbackActions.removeSaved,
                playbackActions.retryBlocker, playbackActions.retrySaved)
            Box(Modifier.fillMaxSize().pointerInput(art) {
                // Seen on the way down and left alone: any touch keeps the header's art turning.
                awaitPointerEventScope { while (true) { awaitPointerEvent(PointerEventPass.Initial); art.touched(SystemClock.uptimeMillis()) } }
            }.then(behind)) {
            // Paints the theme's background too, under the scaffold and the side panel alike.
            GroundArtLayer(art, Modifier.fillMaxSize())
            Row(Modifier.fillMaxSize().then(if (overlayOpen || sheet.previewing) Modifier.clearAndSetSemantics {} else Modifier)) {
                AnimatedVisibility(visible = railShown,
                    // Beside a preview it makes room as the panel does. From Connect that would squash the page.
                    enter = (if (tab == Tab.Settings) expandHorizontally(motionSpatialFull(), Alignment.Start, clip = false) else slideInHorizontally(motionSpatial()) { -it }) + fadeIn(motionShort()),
                    exit = (if (tab == Tab.Settings) shrinkHorizontally(motionSpatialFull(), Alignment.Start, clip = false) else slideOutHorizontally(motionSpatial()) { -it }) + fadeOut(motionShort())) {
                    WideNavigationRail(
                        colors = WideNavigationRailDefaults.colors(containerColor = colors.background),
                        // Centred, where a thumb holding the phone sideways reaches them.
                        arrangement = Arrangement.Center) {
                        Tab.entries.forEach { destination ->
                            WideNavigationRailItem(selected = tab == destination,
                                onClick = { tab = destination; openedFromSearch = false },
                                icon = { TabIcon(destination) }, label = { FittedLabel(destination.name, LocalTextStyle.current) },
                                railExpanded = false)
                        }
                    }
                }
                Scaffold(Modifier.weight(1f), containerColor = Color.Transparent, contentColor = colors.onBackground, snackbarHost = { if (!playerShown) Column(
                    // Down with the floating bars as they tuck, as the page toolbar does.
                    Modifier.offset { IntOffset(0, barsDrop.px) }, horizontalAlignment = androidx.compose.ui.Alignment.CenterHorizontally) {
                    val saveBatch = SaveBatches.batch
                    val contextual = saveBatch?.let { SaveBatches.saveButtonVisible(it.sourceKey) } == true
                    SavingPill(connected && !model.offline && showGlobalPill(saveBatch?.active == true, contextual, savedShown),
                        saveBatch, Modifier.padding(bottom = if (SaveBatches.anyPageToolbar) PAGE_TOOLBAR_ROOM else 8.dp)) {
                        openSaved(from = tab)
                    }
                    SnackbarHost(snackbar) { data -> SurfaceSnackbar(queueNotices.observeAction(data), surface) }
                } },
                    // The rail takes the start inset itself, and the player panel the end one.
                    contentWindowInsets = ScaffoldDefaults.contentWindowInsets.only(when {
                        railShown && panelShown -> WindowInsetsSides.Vertical
                        railShown -> WindowInsetsSides.Vertical + WindowInsetsSides.End
                        panelShown -> WindowInsetsSides.Vertical + WindowInsetsSides.Start
                        else -> WindowInsetsSides.Vertical + WindowInsetsSides.Horizontal
                    }), bottomBar = {
                    // Sideways nothing stands here but the gesture area, which the lists end clear of.
                    val sides = if (rail) Modifier.windowInsetsPadding(WindowInsets.systemBars.only(WindowInsetsSides.Bottom)) else Modifier
                    val tabsColor = colors.surfaceContainer.copy(alpha = barTint)
                    val barKeyboard = LocalSoftwareKeyboardController.current
                    val behindTabs = with(navDensity) { if (floating) look.gapDp.dp.roundToPx() else 0 }
                    val miniBar: @Composable () -> Unit = {
                        // Sideways, the player is a panel beside the list instead. Kept while the player is open, which
                        // grows out of it and shrinks back into it (PlayerMorph).
                        AnimatedVisibility(visible = miniShown && !rail,
                            enter = if (barsLent) EnterTransition.None else slideInVertically(motionSpatial()) { it + behindTabs } + fadeIn(motionShort()),
                            exit = if (barsLent) ExitTransition.None else if (miniPlayerExitAnimated(playback.snapHideMiniPlayer))
                                // Glass doesn't fade, so floating it is away as soon as what is on it has.
                                slideOutVertically(if (floating) motionShort() else motionSpatial()) { it + behindTabs } + fadeOut(motionShort())
                            else ExitTransition.None) {
                            // In the song cover's colours, as Now Playing is, so the player grows out of a
                            // mini player already wearing them; the navigation bar keeps the library's.
                            ArtworkTheme(song.item) {
                                val miniColor = miniPlayerTint(MaterialTheme.colorScheme, appearance.vibrantMiniPlayer).copy(alpha = barTint)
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
                                    color = miniColor,
                                    face = if (floating) Modifier.barFace(miniShape, barHeights, miniColor, tabsColor, capsuleEdge()) else null,
                                    playing = { playback.ui.playing }, stalled = { playback.ui.stalled },
                                    frozen = { miniPlayerFrozen(playerShown, sheet.position.value) },
                                    modifier = if (floating) Modifier.barClip(miniShape).frostedBehind(frost, frost?.bars, colors.background)
                                        .backdropMember(glassGroup.takeIf { mergedGlass }, miniShape) else Modifier)
                            }
                        }
                    }
                    val navBar: @Composable () -> Unit = {
                        // Floating, whole and unfaded, as glass can be neither cut nor faded: up from below the screen,
                        // lifting the mini player (FloatingStack) as their room grows.
                        AnimatedVisibility(visible = connected && !rail && !barsAway,
                            enter = if (barsLent) EnterTransition.None else if (floating) expandVertically(motionSpatialFull(), expandFrom = Alignment.Top, clip = false) + slideInVertically(motionSpatial()) { it }
                                else slideInVertically(motionSpatial()) { it } + fadeIn(motionShort()),
                            exit = if (barsLent) ExitTransition.None else if (floating) shrinkVertically(motionSpatialFull(), shrinkTowards = Alignment.Top, clip = false) + slideOutVertically(motionSpatial()) { it }
                                else slideOutVertically(motionSpatial()) { it } + fadeOut(motionShort())) {
                            // More room above the pill than the flexible bar's own: with no edge to the glass, its tight
                            // top looks cut short. Added as an inset, so the bar's tint covers it.
                            // Floating, a container colour: the page's own would vanish into the list as Solid.
                            if (floating) FloatingTabs(Tab.entries.map { it.name }, tab.ordinal,
                                look = look, group = glassGroup.takeIf { mergedGlass }, select = { tab = Tab.entries[it]; openedFromSearch = false }, height = appearance.floatTabHeight.dp,
                                tuck = { tuck }, tuckIn = appearance.tuckIn, expand = { tucked = false; tuckScroll.reset() },
                                search = SearchTab(Tab.Search.ordinal, tab == Tab.Search, typingSearch, if (savedOnly) SAVED_SEARCH_HINT else SEARCH_HINT, query, { query = it },
                                    submit = { recentSearches.remember(it); barKeyboard?.hide() }, setOpen = { searchOpen = it }),
                                modifier = Modifier.barClip(tabsShape).frostedBehind(frost, frost?.tabs, colors.background)
                                    .backdropMember(glassGroup.takeIf { mergedGlass }, tabsShape)
                                    .barFace(tabsShape, barHeights, tabsColor, tabsColor, capsuleEdge())) { TabIcon(Tab.entries[it]) }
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
                    TopButton(far, Modifier.aboveBars { barsDrop.px }, toTop)
                    CompositionLocalProvider(LocalLiquidGlass provides liquid) {
                    if (floating) FloatingStack({ tuck }, appearance.tuckIn, look.gapDp.dp, { joined }, barHeights, sides.windowInsetsPadding(if (typingSearch) WindowInsets.navigationBars.union(WindowInsets.ime) else WindowInsets.navigationBars)
                        .padding(start = FLOAT_MARGIN, end = FLOAT_MARGIN, bottom = look.edgeDp.dp)
                        .backdropGroup(glassGroup.takeIf { mergedGlass }, GLASS_BLUR, glass = liquid, dark = effectiveDark),
                        appearance.floatWidth, appearance.floatTabHeight.dp, barsDrop, miniBar, navBar)
                    else Column(sides.frostedBehind(frost, frost?.bars, colors.background)
                        .backdropBlur(BlurRadiusSpec.uniform(GLASS_BLUR), RectangleShape, enabled = systemBlur)) { miniBar(); navBar() }
                    }
                }) { padding ->
                    // Under see-through bars the content runs to the bottom, behind them, and each list adds
                    // the bars' height to its own end padding instead (LocalUnderBars), so its last row can
                    // still scroll clear of them.
                    val direction = LocalLayoutDirection.current
                    val covered = remember(art) { { art.covered } }
                    CompositionLocalProvider(LocalCovered provides covered, LocalUnderBars provides if (underBars) padding.calculateBottomPadding() else 0.dp,
                        LocalAbovePage provides padding.calculateTopPadding() + BUSY_STRIP_HEIGHT,
                        LocalBarSurface provides surface, LocalBarsDrop provides barsDrop,
                        LocalQueueSong provides playbackActions.queueFromSwipe.takeIf { player != null && connected },
                        LocalSongLook provides appearance.songLook, LocalViewConfiguration provides rememberSoonerHold(),
                        LocalMenuIcon provides painterResource(iconRes("more"))) {
                    Column(Modifier.frostSource(frost).nestedScroll(tuckOnScroll)
                        .then(if (underBars) Modifier.padding(start = padding.calculateStartPadding(direction),
                            top = padding.calculateTopPadding(), end = padding.calculateEndPadding(direction))
                            else Modifier.padding(padding))
                        .fillMaxSize()) {
                        val offlineNote = when {
                            asking -> OfflineNote(OfflineStep.Asking) { askedJustNow = false; model.cancelLoad() }
                            !LocalNetworkState.granted -> OfflineNote(OfflineStep.NoAccess) { allowLocalNetwork() }
                            else -> OfflineNote(OfflineStep.Away, offlineReason(model.error), askTauon)
                        }
                        // They say so themselves, in their lists, and show when Tauon is being asked.
                        val saysOffline = model.offline && tab != Tab.Settings
                        AnimatedVisibility(controllerError != null, Modifier.zIndex(1f),
                            enter = expandVertically(motionSpatialFull()) + fadeIn(motionShort()),
                            exit = shrinkVertically(motionSpatialFull()) + fadeOut(motionShort())) {
                            ErrorCard(controllerError.orEmpty())
                        }
                        // Over a page's picture that reaches up ([reachingUp]).
                        AnimatedVisibility(connected && model.error != null && tab != Tab.Settings && !saysOffline, Modifier.zIndex(1f),
                            enter = expandVertically(motionSpatialFull()) + fadeIn(motionShort()),
                            exit = shrinkVertically(motionSpatialFull()) + fadeOut(motionShort())) {
                            // Without Android 17's local network access, Retry cannot help: the card asks for it instead.
                            if (!LocalNetworkState.granted) OfflineNoteRow(OfflineNote(OfflineStep.NoAccess) { allowLocalNetwork() }, Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
                            else ErrorCard(model.error.orEmpty(), "Retry") { model.connect() }
                        }
                        BusyStrip(model.busy && connected && !saysOffline, Modifier.zIndex(1f))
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
                        PredictiveBackHandler(target == BackTarget.Tab && !(settingsPage != null && tab == Tab.Settings) &&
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
                        val above = LocalAbovePage.current
                        screenTransition.AnimatedContent(Modifier.reachingUp(above).behindCurtain(art), transitionSpec = {
                            // Every screen fills its place. A size on its way from one to the next, as the rail comes in, would push the new one aside.
                            (if (art.curtain != Curtain.Open && initialState == null) EnterTransition.None togetherWith ExitTransition.None
                            else if (tabPeek.active) peekStepTransform(forward = targetState != Tab.Library)
                            // From Connect, the page comes up around the shape on its way to the header.
                            else if (initialState == null) (fadeIn(motionMedium()) +
                                slideInVertically(motionBounce(appearance.barLook.bounce)) { it / 16 })
                                // Sideways the rail and the player take their room at once, which would squash it.
                                .togetherWith(if (rail) fadeOut(snap()) else fadeOut(motionShort()))
                            else (fadeIn(motionMedium()) + slideInVertically(motionSpatial()) { it / 24 })
                                .togetherWith(fadeOut(motionShort()))) using null
                        }) { shown ->
                            val tabLeaving = transition.targetState != EnterExitState.Visible
                            val tabEntering = !tabLeaving && transition.currentState != transition.targetState
                            Box(Modifier.fillMaxSize().leaving(tabLeaving)
                                .then(if (tabPeek.active) Modifier.peekPage(tabPeek, shown, tabEntering, direction) else Modifier).padding(top = above)) {
                            when (shown) {
                                null -> ConnectScreen(model, art, sideways = rail, ::allowLocalNetwork)
                                Tab.Settings -> {
                                    // Its pages sit a step below Settings, with a Library page's predictive Back.
                                    val shift = with(LocalDensity.current) { LIBRARY_PAGE_SHIFT.roundToPx() }
                                    val stepState = remember { SeekableTransitionState(settingsPage) }
                                    val stepPeek = remember { BackPeek() }
                                    LaunchedEffect(settingsPage) {
                                        stepPeek.navigate(settingsPage) {
                                            if (stepPeek.active) stepState.animatePreparedTo(settingsPage) else stepState.animateTo(settingsPage)
                                        }
                                    }
                                    val stepTransition = rememberTransition(stepState, label = "settings page")
                                    val stepPeekScope = rememberCoroutineScope()
                                    // Registered after the app's own handlers, so it takes the gesture
                                    // over Settings' plain Back while one of its pages is open.
                                    PredictiveBackHandler(settingsPage != null && tab == Tab.Settings && !overlayOpen && !sheet.previewing) { events ->
                                        val from = settingsPage
                                        val gesture = stepPeek.begin(origin = from, destination = null)
                                        val toSettings: suspend () -> Unit = { stepState.animatePreparedTo(from) }
                                        try {
                                            events.collect { event ->
                                                stepPeek.step(stepPeekScope, gesture, event.progress,
                                                    toDestination = { stepState.animatePreparedTo(null) }, toOrigin = toSettings)
                                            }
                                            if (stepPeek.owns(gesture)) { stepPeek.commit(stepPeekScope); settingsPage = null }
                                        } catch (cancelled: CancellationException) {
                                            stepPeek.cancelGesture(stepPeekScope, gesture, toSettings)
                                            throw cancelled
                                        }
                                    }
                                    stepTransition.AnimatedContent(transitionSpec = {
                                        // Unclipped: a preview draws to the window's edges.
                                        (if (stepPeek.active) peekStepTransform(forward = targetState != null) else stepTransform(forward = targetState != null, shift)) using SizeTransform(clip = false)
                                    }) { open ->
                                        val leaving = transition.targetState != EnterExitState.Visible
                                        val entering = !leaving && transition.currentState != transition.targetState
                                        Box(Modifier.fillMaxSize().leaving(leaving)
                                            .then(if (stepPeek.active) Modifier.peekPage(stepPeek, open, entering, direction) else Modifier)) {
                                            when (open) {
                                                SettingsPage.Bars -> {
                                                    val face: EditedMini = { tint, floats, dress ->
                                                        ArtworkTheme(song.item) {
                                                            val color = miniPlayerTint(MaterialTheme.colorScheme, appearance.vibrantMiniPlayer).copy(alpha = tint)
                                                            Surface(color = Color.Transparent, contentColor = contentColorFor(color), modifier = dress(color)) {
                                                                MiniPlayerFace(song, position, player != null, { if (playback.ui.playing) player?.pause() else player?.play() },
                                                                    { player?.seekToNextMediaItem() }, floating = floats, playing = { playback.ui.playing }, stalled = { playback.ui.stalled })
                                                            }
                                                        }
                                                    }
                                                    val loan = BarsLoan(tab.ordinal, arrived = !entering && !leaving, barsTaken) { barsTaken = it }
                                                    BarsEditor(appearance, Tab.entries.map { it.name }, { TabIcon(Tab.entries[it]) }, face.takeIf { song.item != null }, loan.takeIf { !rail }) { settingsPage = null }
                                                }
                                                SettingsPage.Player -> PlayerPreview(appearance, song.item) { settingsPage = null }
                                                null -> SettingsScreen(model, appearance, settingsPlace, open = { settingsPage = it }, offlineNote.takeIf { model.offline }) {
                                                    player?.stop(); player?.clearMediaItems(); model.disconnect()
                                                    recovery.resetOnDisconnect()
                                                    // Nothing from the server just left is shown again or kept on disk.
                                                    val disk = ArtworkStore.disk(context)
                                                    scope.launch(Dispatchers.IO) { forgetArtwork(disk) }
                                                    openOrigin = null; openId = null; closeArtist(); closeAlbum()
                                                    songList = LazyListState(); artistList = LazyListState(); albumList = LazyListState()
                                                    playlistList = LazyListState()
                                                    libraryBar = TopAppBarState(-Float.MAX_VALUE, 0f, 0f)
                                                    playerOpen = false; tab = Tab.Library; openedFromSearch = false; leaveSaved()
                                                    searchOpen = false; settingsPage = null; settingsPlace.open = null
                                                }
                                            }
                                        }
                                    }
                                }
                                // Every part of the pages has its own motion ([LibrarySwap]).
                                Tab.Library -> AnimatedContent(savedOnly, Modifier.fillMaxSize(), label = "saved only",
                                    transitionSpec = { EnterTransition.None togetherWith ExitTransition.None using null }) { saved -> CompositionLocalProvider(LocalLibrarySwap provides rememberLibrarySwap(this, offline = saved)) {
                                Box(Modifier.fillMaxSize().leaving(transition.targetState != EnterExitState.Visible)) { if (saved) {
                                    OfflineLibrary(savedLibrary, library, savedPlaces, art, titled = !rail,
                                        offlineNote.takeIf { model.offline }, savedSwitch(true).takeIf { !model.offline }, song.item?.mediaId, listPlaying, player != null, savedCardUnavailable,
                                        savedActions, model::refreshSaved, if (model.offline) askTauon else model::refreshSaved, offlineGroup, { if (it == null) closePage() else offlineGroup = it },
                                        backEnabled = target == BackTarget.Playlist && !sheet.previewing, rise = menuRise, fromSearch = openedFromSearch)
                                } else {
                                    val page = libraryPage(openList?.id, artistPage, artistKey, albumPage, albumKey, passed.size)
                                    val shift = with(LocalDensity.current) { LIBRARY_PAGE_SHIFT.roundToPx() }
                                    // Back is decided above, from the logical state, never from here. Seekable, so a Back
                                    // gesture can play the step to the page it leads to before it commits.
                                    val pageState = remember { SeekableTransitionState(page) }
                                    val peek = remember { BackPeek() }
                                    val peekScope = rememberCoroutineScope()
                                    val flight = remember { PageFlight(peekScope) }
                                    SideEffect { flight.dp = pixelsInDp; flight.rtl = rtl; art.uncovered = flight.uncoversTop && !rail }
                                    DisposableEffect(Unit) { onDispose { art.uncovered = false } }
                                    // Keyed on the tab as well: a page that left for Search stays gone
                                    // while this tab fades out, and is put right if the tab comes back.
                                    LaunchedEffect(page, tab) {
                                        flight.went(page)
                                        if (flight.landsOn(page)) {
                                            if (flight.land()) { pageState.snapTo(page); flight.end() }
                                            return@LaunchedEffect
                                        }
                                        // Something beneath was tapped before the last page had landed: it is there now.
                                        val landing = flight.landing
                                        flight.end()
                                        if (landing != null) pageState.snapTo(landing)
                                        peek.navigate(page, putAway = tab == Tab.Library) {
                                            if (peek.active) pageState.animatePreparedTo(page) else pageState.animateTo(page)
                                        }
                                    }
                                    val pageTransition = rememberTransition(pageState, label = "library page")
                                    val backTo = libraryBackPage(page, openedFromSearch, passed.lastOrNull())
                                    // Back to Search has no Library page to show underneath: the page on
                                    // show leaves over the app's ground.
                                    val backToSearch = libraryBackLeavesForSearch(page, openedFromSearch, passed.lastOrNull())
                                    // Registered after the app's own Back handler, so it takes the gesture
                                    // while a Library page is open; never while the player is open or
                                    // being carried up, which have Back of their own.
                                    PredictiveBackHandler(target == BackTarget.Playlist && (backTo != null || backToSearch) && !sheet.previewing) { events ->
                                        val from = page
                                        val to = backTo
                                        // The last page is still landing: it is there now.
                                        if (flight.active) { flight.end(); pageState.snapTo(from) }
                                        if (to != null && !peek.active && flight.canFly(from, to)) {
                                            var startY = Float.NaN
                                            try {
                                                events.collect { event ->
                                                    if (startY.isNaN()) {
                                                        startY = event.touchY
                                                        flight.start(from, to)
                                                        flight.layBeneath(pageState)
                                                    }
                                                    flight.hold(playerViewBackFraction(event.progress),
                                                        side = if (event.swipeEdge == BackEventCompat.EDGE_RIGHT) -1 else 1, drift = event.touchY - startY)
                                                }
                                                flight.commit()
                                                closePage()
                                            } catch (cancelled: CancellationException) {
                                                if (flight.active) peekScope.launch { if (flight.giveBack()) { pageState.snapTo(from); flight.end() } }
                                                throw cancelled
                                            }
                                            return@PredictiveBackHandler
                                        }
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
                                    pageTransition.AnimatedContent(Modifier.reachingUp(above), contentKey = { it.key },
                                        transitionSpec = { if (flight.active) flightTransform(flight.underDepth) else libraryPageTransform(shift, backGesture = peek.active) }) { shown ->
                                        val flying = remember(shown.key) { flight.page(shown) }
                                        DisposableEffect(flying) { onDispose { flight.forget(flying) } }
                                        val leaving = transition.targetState != EnterExitState.Visible
                                        val entering = !leaving && transition.currentState != transition.targetState
                                        val closing = pageClosing(leaving, entering, shown, page)
                                        val direction = LocalLayoutDirection.current
                                        // The pages share their pictures while one replaces another, but not during a Back
                                        // gesture (BackPeek.active, PageFlight).
                                        CompositionLocalProvider(LocalSharedMotion provides if (peek.active || flight.active) null else SharedMotion(shared, this), LocalFlightPage provides flying) {
                                        // In flight the leaving page takes touches only where it still shows, so the page beneath can be used
                                        // around it, though not before it is let go of.
                                        val untouchable = leaving || flight.isUnder(shown) && !flight.landsOn(shown)
                                        Box((if (shown == LibraryPage.Top) Modifier else Modifier.swapPage()).fillMaxSize().leaving(leaving && !flight.active)
                                            .then(if (peek.active) Modifier.peekPage(peek, shown, entering, direction) else Modifier).flightPage(flight, flying)
                                            .leaving(flight.active && untouchable).padding(top = above)) {
                                            when (shown) {
                                                is LibraryPage.Album -> {
                                                    // By its own key: Back previews an album that is not the open one.
                                                    val album = keptWhileLeaving(closing, remember(albums, shown.albumKey) { albums?.firstOrNull { it.key == shown.albumKey } })
                                                    val title = keptWhileLeaving(closing, albumTitle.orEmpty())
                                                    val by = remember(album, artists) { album?.let { albumArtists(it, artists) }.orEmpty() }
                                                    val more = remember(by, albums) { by.firstOrNull()?.let { artistAlbums(it, albums.orEmpty()) }.orEmpty().filter { it.key != album?.key } }
                                                    val sourceKey = "album:${shown.albumKey}"
                                                    val albumTracks = album?.tracks.orEmpty()
                                                    val activeIndex = remember(albumTracks, model.endpoint, song.item?.mediaId,
                                                        song.occurrenceKey, sourceKey, model.activeQueueOrigin) {
                                                        activeTrackIndex(albumTracks, model.endpoint, song.item?.mediaId,
                                                            song.occurrenceKey, sourceKey, model.activeQueueOrigin)
                                                    }
                                                    LibraryPane(model.busy, { model.connect() }) {
                                                        AlbumPage(album, title, model.endpoint, activeIndex, listMoving, player != null, by, more,
                                                            saveKey = sourceKey, backLabel = when {
                                                                shown.fromArtist != null -> "Back to artist"
                                                                shown.under > 0 -> "Back to album"
                                                                openedFromSearch -> "Back to search"
                                                                else -> "Back to albums"
                                                            },
                                                            actions = { actionTrack = it; actionList = albumTracks; actionSourceKey = sourceKey }, back = { closePage() },
                                                            playAll = { shuffle -> album?.let { playbackActions.playAll(it.tracks, shuffle, sourceKey) } },
                                                            openArtist = ::goToArtist, openAlbum = ::goToAlbum) { track, index ->
                                                            playbackActions.startQueue(albumTracks, track, sourceKey, index)
                                                        }
                                                    }
                                                }
                                                is LibraryPage.Artist -> {
                                                    val artist = keptWhileLeaving(closing, remember(artists, shown.artistKey) { artists?.firstOrNull { it.key == shown.artistKey } })
                                                    val name = keptWhileLeaving(closing, artistName.orEmpty())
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
                                                            player != null, keptWhileLeaving(closing, artistPageList),
                                                            backLabel = if (shown.under > 0) "Back to album" else if (openedFromSearch) "Back to search" else "Back to artists", saveKey = sourceKey,
                                                            actions = { actionTrack = it; actionList = artistTracks; actionSourceKey = sourceKey }, back = { closePage() },
                                                            playAll = { shuffle -> artist?.let { playbackActions.playAll(it.tracks, shuffle, sourceKey) } },
                                                            // Opened over this page, so Back returns here.
                                                            openAlbum = { albumOrigin = origin; albumKey = it.key; albumTitle = it.title }) { track, index ->
                                                            playbackActions.startQueue(artistTracks, track, sourceKey, index)
                                                        }
                                                    }
                                                }
                                                LibraryPage.Top ->
                                                    LibraryTop(all.size, library.view, library::choose,
                                                        model.busy, { model.connect() }, libraryBar, titled = !rail, art = art, saved = savedSwitch(false), order = when (library.view) {
                                                            LibraryView.Songs -> library.songOrder
                                                            LibraryView.Albums -> library.albumOrder to library.albumKind
                                                            LibraryView.Artists -> library.artistOrder
                                                            LibraryView.Playlists -> null
                                                        }) {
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
                                                                // By what is sorted, not the result, so a new order's button stays while it is worked out.
                                                                if (all.isNotEmpty()) SortBar(artistSongCount(all.size),
                                                                    SongOrder.entries, library.songOrder, { it.label }, beside = {
                                                                        ShuffleAllButton(player != null && all.any { it.playable }) { songs?.let { playbackActions.playAll(it, true, songsSource) } }
                                                                    }, short = { it.short }) {
                                                                    library.chooseSongOrder(it); songList = LazyListState()
                                                                }
                                                                // Plays on in the order shown; an order still being sorted is
                                                                // loading, not empty, and starts nothing.
                                                                TrackList(songs.orEmpty(), model.endpoint, activeIndex, player != null, listMoving, actions = { actionTrack = it; actionList = songs.orEmpty(); actionSourceKey = songsSource },
                                                                    empty = Empty("No songs yet", "music", ADD_MUSIC),
                                                                    loading = model.busy || songs == null, state = songList,
                                                                    sections = if (library.songOrder == SongOrder.Title) {
                                                                        { t: TauonTrack -> sectionLetter(t.title) }
                                                                    } else null) { track, index -> songs?.let { playbackActions.startQueue(it, track, songsSource, index) } }
                                                            }
                                                            LibraryView.Albums -> Column {
                                                                if (!albums.isNullOrEmpty()) SortBar(null, AlbumOrder.entries, library.albumOrder, { it.label }, short = { it.short }, filter = { room ->
                                                                    ConnectedChoices(AlbumKind.entries, library.albumKind, { it.label }, { it.described }, {
                                                                        library.chooseAlbumKind(it); albumList = LazyListState()
                                                                    }, room)
                                                                }) {
                                                                    library.chooseAlbumOrder(it); albumList = LazyListState()
                                                                }
                                                                AlbumsView(sortedAlbums, model.busy, model.endpoint, albumList, library.albumKind, library.albumOrder) {
                                                                    albumOrigin = origin; albumKey = it.key; albumTitle = it.title
                                                                }
                                                            }
                                                            LibraryView.Artists -> Column {
                                                                if (!artists.isNullOrEmpty()) SortBar(
                                                                    "${artists.size} ${if (artists.size == 1) "artist" else "artists"}",
                                                                    ArtistOrder.entries, library.artistOrder, { it.label }, short = { it.short }) {
                                                                    library.chooseArtistOrder(it); artistList = LazyListState()
                                                                }
                                                                ArtistsView(sortedArtists, model.busy, artistList, library.artistOrder, model.endpoint) {
                                                                    artistOrigin = origin; artistKey = it.key; artistName = it.name
                                                                }
                                                            }
                                                            LibraryView.Playlists -> PlaylistsView(model.playlists, model.busy, playlistList,
                                                                model.tracksByPlaylist, model.endpoint, canPlay = player != null,
                                                                play = { list, tracks -> playbackActions.playAll(tracks, false, "playlist:${list.id}") }) {
                                                                openOrigin = origin; openId = it
                                                            }
                                                        }
                                                    }
                                                is LibraryPage.Playlist -> {
                                                    val open = keptWhileLeaving(closing,
                                                        openList?.takeIf { it.id == shown.id })
                                                    if (open != null) {
                                                        val sourceKey = "playlist:${open.id}"
                                                        val tracks = model.tracksByPlaylist[open.id].orEmpty()
                                                        val activeIndex = remember(tracks, model.endpoint, song.item?.mediaId,
                                                            song.occurrenceKey, sourceKey, model.activeQueueOrigin) {
                                                            activeTrackIndex(tracks, model.endpoint, song.item?.mediaId,
                                                                song.occurrenceKey, sourceKey, model.activeQueueOrigin)
                                                        }
                                                        LibraryPane(model.busy, { model.connect() }) {
                                                            PlaylistPage(open, tracks, model.endpoint, activeIndex, listMoving, player != null, model.busy,
                                                                awake = { art.awake && !art.covered }, saveKey = sourceKey,
                                                                actions = { actionTrack = it; actionList = tracks; actionSourceKey = sourceKey }, back = { closePage() },
                                                                playAll = { shuffle -> playbackActions.playAll(tracks, shuffle, sourceKey) }) { track, index ->
                                                                playbackActions.startQueue(tracks, track, sourceKey, index)
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                        }
                                    }
                                    Box(Modifier.fillMaxSize().reachingUp(above).onPlaced { flight.root = it }) { FlyingCard(flight) }
                                    }
                                } } } }
                                Tab.Search -> if (savedOnly) OfflineSearch(savedLibrary, query, { query = it }, searchOpen, { searchOpen = it }, recentSearches,
                                    searchInBar, searchBar, art, song.item?.mediaId, listPlaying, player != null, savedCardUnavailable, savedActions, offlineNote.takeIf { model.offline }, menuRise) { openFromOtherTab { offlineGroup = it } }
                                else {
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
                                    val best = remember(search.tracks, foundArtists, foundAlbums, search.completed) {
                                        bestMatch(search.completed, foundArtists, foundAlbums, search.tracks)
                                    }
                                    val playMatch = { match: SearchMatch ->
                                        keyboard?.hide(); recentSearches.remember(query)
                                        when (match) {
                                            is SearchMatch.Artist -> playbackActions.playAll(match.artist.tracks, false, "artist:${match.artist.key}")
                                            is SearchMatch.Album -> playbackActions.playAll(match.album.tracks, false, "album:${match.album.key}")
                                            // Plays on through the whole library, as its row below does.
                                            is SearchMatch.Song -> songs?.let { playbackActions.startQueue(it, match.track, songsSource, null) }
                                        }
                                        Unit
                                    }
                                    val saved = (savedLibrary as? SavedLibraryState.Ready)?.items.orEmpty()
                                    val kinds by produceState(emptyList<TauonTrack>() to emptyList<TauonTrack>(), all) {
                                        value = withContext(Dispatchers.Default) { all.filter { it.hasLyrics && it.playable } to searchTracks(all, REMIXES) }
                                    }
                                    val (withLyrics, remixes) = kinds
                                    fun covers(tracks: List<TauonTrack>) = playlistCoverTracks(tracks, 3).mapNotNull { model.endpoint?.url("/api1/pic/medium/${it.id}") }
                                    val shortcuts = remember(songs, kinds, saved, model.endpoint, player != null) { if (player == null) emptyList() else listOfNotNull(
                                        songs?.takeIf { it.isNotEmpty() }?.let { SearchShortcut("Surprise me", "Shuffle everything", covers(it)) { playbackActions.playAll(it, true, songsSource) } },
                                        withLyrics.takeIf { it.isNotEmpty() }?.let { SearchShortcut("With lyrics", "Shuffle ${artistSongCount(it.size)}", covers(it)) { playbackActions.playAll(it, true, "lyrics") } },
                                        remixes.takeIf { it.isNotEmpty() }?.let { SearchShortcut("Remixes", artistSongCount(it.size), covers(it)) { query = REMIXES; searchOpen = true } },
                                        saved.takeIf { it.isNotEmpty() }?.let { SearchShortcut("Offline songs", artistSongCount(it.size), savedCovers(it, 3)) {
                                            openSaved(from = Tab.Search)
                                        } },
                                    ) }
                                    SearchScreen(query, { query = it }, searchOpen, { searchOpen = it }, search.searching,
                                        browseArtists, browseAlbums, model.endpoint, openArtistPage, openAlbumPage,
                                        recent = recentSearches.items, submit = { recentSearches.remember(it) }, clearRecent = { recentSearches.clear() }, shortcuts = shortcuts,
                                        inBar = searchInBar, counts = libraryCounts(all.size, albums?.size, artists?.size), header = searchBar, art = art) {
                                        TrackList(search.tracks, model.endpoint, searchActiveIndex, player != null && songs != null, listMoving, actions = { actionTrack = it; actionList = songs.orEmpty(); actionSourceKey = songsSource },
                                            empty = searchEmpty(query, search.searching, search.completed), state = searchList,
                                            header = { searchCollection(best, foundArtists, foundAlbums, model.endpoint, player != null && songs != null, playMatch, openArtistPage, openAlbumPage) }) { track, _ ->
                                            // A search finds where to start, not what to play: the song plays on
                                            // through the whole library in the Songs order, so Next and Shuffle
                                            // reach every song. While that order is still sorting, nothing starts.
                                            // The keyboard goes, so the mini player shows what started.
                                            val order = songs
                                            if (order != null) { keyboard?.hide(); recentSearches.remember(query); playbackActions.startQueue(order, track, songsSource, null) }
                                        }
                                    }
                                }
                            }
                            }
                        }
                    }
                    }
                }
                AnimatedVisibility(visible = panelShown,
                    enter = expandHorizontally(motionSpatialFull(), Alignment.Start, clip = false) + fadeIn(motionShort()),
                    exit = shrinkHorizontally(motionSpatialFull(), Alignment.Start, clip = false) + fadeOut(motionShort())) {
                    ArtworkTheme(song.item) {
                    PlayerPanel(playback.ui, position, revision, player, panel, sheet, morph,
                        open = if (connected) ({ if (!overlayOpen && player != null && playback.ui.item != null) playerOpen = true }) else null,
                        modifier = Modifier.windowInsetsPadding(WindowInsets.systemBars.union(WindowInsets.displayCutout)
                            .only(WindowInsetsSides.Top + WindowInsetsSides.End + WindowInsetsSides.Bottom))
                            .padding(top = 8.dp, end = 12.dp, bottom = 8.dp))
                    }
                }
            }
            GroundCurtain(art, { morph.side() }, Modifier.fillMaxSize())
            }
            actionTrack?.let { track ->
                // Read now: the panel is dismissed before its chosen action runs.
                val fromPlayer = actionFromPlayer
                // What the page on show already is, it does not offer to go to.
                val here = libraryPage(openList?.id, artistPage, artistKey, albumPage, albumKey).takeIf { tab == Tab.Library && !fromPlayer }
                SongActionsSheet(track, model.endpoint, menuRise, canQueue = player != null && track.playable,
                    album = songAlbum(track, albums)?.takeIf { !(here is LibraryPage.Album && here.albumKey == it.key) },
                    artists = songArtists(track, artists).filter { !(here is LibraryPage.Artist && here.artistKey == it.key) },
                    dismiss = { actionTrack = null; actionFromPlayer = false }, queue = { next -> playbackActions.queueSong(track, next) },
                    // The playing song has nothing to start, so its panel offers only the queue actions.
                    play = if (fromPlayer) null else ({ playbackActions.startQueue(actionList.ifEmpty { listOf(track) }, track, actionSourceKey, null) }),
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
            SideEffect { PlaybackBeat.tellDrums = appearance.backdropTellDrums }
            PlayerHost(sheet, open = playerShown, backdrop = { modifier ->
                    PlayerBackdrop(appearance, song.item?.mediaMetadata?.artworkUri?.toString(), playback.ui.playing, modifier,
                        readingView = playerView != PlayerView.Cover,
                        coverPlace = { if (playerView == PlayerView.Cover) morph.bigCover else morph.smallCover ?: morph.bigCover })
                }, morph = morph,
                // The mini player as the panel starts, in the cover's colours. Under glass that is its
                // translucent tint over the same blurred library (frostedPanel), thickening to Now Playing's
                // colour as the panel grows.
                miniColor = miniPlayerTint(tinted, appearance.vibrantMiniPlayer).copy(alpha = barTint), frost = frost, libraryGround = colors.background, face = {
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
                PlayerBackPull(sheet, playerShown && playerView == PlayerView.Cover, morph::canHold) {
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
                    songMenu = playingTrack?.takeIf { it.playable && player != null }?.let { track ->
                        PlayerMenu(track, model.endpoint, songAlbum(track, albums), songArtists(track, artists), canSave = model.endpoint != null && !model.offline,
                            queue = { next -> playbackActions.queueSong(track, next) },
                            save = { model.endpoint?.let { endpoint -> OfflineStore.add(context, endpoint, listOf(track)) } },
                            goToAlbum = { playerOpen = false; goToAlbum(it) }, goToArtist = { playerOpen = false; goToArtist(it) })
                    },
                    tune = { backdropLab = true },
                    glassControls = appearance.backdropGlassControls, lab = appearance.playerLab,
                    // Guarded, so a drag that ends after the player has gone cannot put away
                    // whatever took its place.
                    collapse = { if (playerShown) playerOpen = false },
                    morph = morph,
                    view = playerView, setView = { playerView = it }, viewBack = target == BackTarget.PlayerView,
                    playing = { playback.ui.playing },
                    moving = { playback.ui.moving },
                    errorBanner = recovery.errorBanner,
                    canPlaySavedCopy = recovery.currentHasSavedCopy,
                    playSavedCopy = recovery.switchQueueToSavedCopies,
                    onRetryStream = recovery.retryStream,
                    onRecoveryPlay = recovery.playRecovered,
                    lyricsBody = { LyricsScreen(song.item, embedded = true, position = position, playing = playback.ui.moving, seek = { player?.seekTo(it) },
                        look = if (appearance.playerLab.new) appearance.playerLab.opened else openLyrics(LyricsLook.Blur)) { playerView = PlayerView.Cover } },
                    queueBody = { QueueScreen(player, revision, playback.ui.moving, embedded = true,
                        swipePlaysNext = appearance.playerLab.new && appearance.playerLab.swipePlaysNext,
                        places = { track -> songPlaces(model.endpoint, songAlbum(track, albums), songArtists(track, artists),
                            goToAlbum = { playerOpen = false; goToAlbum(it) }, goToArtist = { playerOpen = false; goToArtist(it) }) }) { playerView = PlayerView.Cover } })
            }
            if (backdropLab && playerShown) NowPlayingLabSheet(appearance, playback.ui.playing,
                togglePlay = { if (playback.ui.playing) player?.pause() else player?.play() }, dismiss = { backdropLab = false })
            }
            if (playerSheetPresent(playerShown, sheet.onScreen)) {
                MorphingCover(morph, song.item?.mediaMetadata?.artworkUri?.toString(), song.item?.coverSeed() ?: 0)
                ArtworkTheme(song.item) {
                    CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onBackground) {
                        MorphingTitles(morph) { PlayerTitles(song, modifier = Modifier) }
                    }
                }
            }
            // Overlay notices stay above the player instead of resizing artwork or hiding behind it.
            if (playerShown) SnackbarHost(snackbar,
                Modifier.align(androidx.compose.ui.Alignment.BottomCenter).safeDrawingPadding().padding(12.dp)) { data ->
                SurfaceSnackbar(queueNotices.observeAction(data), surface)
            }
            if (loudnessDetails) MuonDialog("loudness", "Loudness tags missing",
                "Add ReplayGain tags on your computer. Muon estimates volume when possible; otherwise it stays unchanged.",
                close = { loudnessDetails = false }, confirm = "Got it", onConfirm = { loudnessDetails = false })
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

// Until Connect has faded out.
private const val CONNECT_LEAVES_MS = 400L
private const val ASK_SHOWN_MS = 1_200L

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
private fun PlayerHost(sheet: PlayerSheet, open: Boolean, backdrop: @Composable (Modifier) -> Unit, morph: PlayerMorph,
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
        .drawBehind {
            val side = morph.side()
            if (side == null) return@drawBehind drawRect(morph.panelColor(miniColor, ground, blurred = frost != null))
            // The panel itself is behind this, and goes as the player grows.
            val color = morph.panelColor(colors.surfaceVariant, ground, blurred = false)
            morph.cardGround()?.let { return@drawBehind drawRect(color, alpha = it) }
            clipRect(side.left, side.top, side.right, side.bottom, ClipOp.Difference) { drawRect(color) }
            drawRect(color, side.topLeft, side.size, alpha = 1f - morph.panelLeft())
        },
        color = Color.Transparent, contentColor = colors.onBackground) {
        // Fills the whole sheet, status bar included.
        backdrop(Modifier.graphicsLayer { alpha = morph.backdropAlpha(); with(morph) { shrinkHeld() } })
        // A picture of the mini player, where it was, while the panel grows out of it: it takes no touch
        // and says nothing to a screen reader.
        Box(Modifier.fillMaxSize()) {
            // Floating, where the capsule is, however wide it was chosen and wherever a tuck put it.
            Box(Modifier.fillMaxWidth().layout { measurable, constraints ->
                val box = if (morph.floating) morph.miniBox() else null
                val placeable = measurable.measure(if (box != null) Constraints.fixedWidth(box.width.roundToInt()) else constraints)
                layout(constraints.maxWidth, placeable.height) { placeable.place(box?.left?.roundToInt() ?: 0, 0) }
            }.graphicsLayer { alpha = morph.faceAlpha(); translationX = morph.faceShift() }.clearAndSetSemantics {}) {
                face()
                Box(Modifier.matchParentSize().pointerInput(Unit) {})
            }
        }
        // Measured at the sheet's own top left, before the top inset is given back, so the flying cover can
        // find Now Playing's cover inside it.
        Box(Modifier.graphicsLayer { with(morph) { shrinkHeld() } }.onGloballyPositioned { morph.body = it; morph.placeCovers() }.graphicsLayer { alpha = morph.contentAlpha() }
            .reclaimTopInset(sheet, WindowInsets.safeDrawing).safeDrawingPadding()) {
            Box(if (open) Modifier else Modifier.clearAndSetSemantics {}) { content() }
            if (!open) Box(Modifier.matchParentSize().pointerInput(Unit) {})
        }
    }
}
