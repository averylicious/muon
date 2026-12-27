package dev.avery.muon

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import java.time.Duration
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import kotlin.math.roundToInt
import kotlinx.coroutines.delay

/** Below this much room for the list, a greeting is taking space the music needs. */
private const val LIBRARY_MINIMUM_LIST = 240f

/** How tall the greeting may be, or `null` when the window cannot afford one. */
internal fun libraryHeaderHeight(windowHeight: Float, fontScale: Float): Float? =
    largeBarHeight(windowHeight, fontScale, LIBRARY_MINIMUM_LIST)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryHeader(subtitle: String?, expandedHeight: Float?, titled: Boolean, offline: Boolean,
    scrollBehavior: TopAppBarScrollBehavior, saved: SavedSwitch?) {
    // Clear, for the art behind the page ([GroundArt]).
    val colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent)
    // The scaffold already applies the status bar inset to this content.
    val insets = WindowInsets(0, 0, 0, 0)
    if (expandedHeight == null) {
        // Beside a rail, whose selected Library already names the screen, a bar saying so again
        // would spend a short window's height on nothing: the chips start at the top instead.
        if (!titled) return
        TopAppBar(title = { Text("Library", style = MaterialTheme.typography.barTitle) },
            actions = { if (saved != null) SavedToggle(saved) },
            colors = colors, windowInsets = insets)
    } else {
        LargeTopAppBar(
            title = { Greeting(subtitle, offline) },
            actions = {
                val folded by remember(scrollBehavior) { derivedStateOf { scrollBehavior.state.collapsedFraction > SWITCH_HANDOVER } }
                AnimatedVisibility(saved != null && (folded || !titled), enter = fadeIn(motionShort()) + scaleIn(motionSpatial(), 0.6f), exit = fadeOut(motionShort())) {
                    if (saved != null) SavedToggle(saved)
                }
            },
            colors = colors,
            expandedHeight = expandedHeight.dp,
            windowInsets = insets,
            scrollBehavior = scrollBehavior,
        )
    }
}

/** Whether the Library shows saved songs only, and the way to the other. */
internal class SavedSwitch(val on: Boolean, val flip: () -> Unit)

// How far the greeting folds before the big shape hands the switch to the bar.
private const val SWITCH_HANDOVER = 0.5f
private const val SAVED_SWITCH_LABEL = "Saved songs"

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun SavedToggle(saved: SavedSwitch) {
    val colors = MaterialTheme.colorScheme
    OutlinedIconToggleButton(checked = saved.on, onCheckedChange = { saved.flip() }, shapes = IconButtonDefaults.toggleableShapes(),
        colors = IconButtonDefaults.outlinedIconToggleButtonColors(contentColor = colors.onSurface,
            checkedContainerColor = colors.primary, checkedContentColor = colors.onPrimary),
        border = if (saved.on) null else BorderStroke(2.dp, colors.onSurface),
        modifier = Modifier.semantics { contentDescription = SAVED_SWITCH_LABEL }) {
        MuonIcon(if (saved.on) "check" else "download", Modifier.size(20.dp))
    }
}

// Only takes the touch: [GroundArtLayer] draws the shape.
@Composable
private fun BigSwitch(saved: SavedSwitch, art: GroundArt, bar: TopAppBarState) {
    var from by remember { mutableStateOf(Offset.Zero) }
    val root = LocalWindowInfo.current.containerSize.width.toFloat()
    val haptics = LocalHapticFeedback.current
    val press = remember { MutableInteractionSource() }
    val pressed by press.collectIsPressedAsState()
    SideEffect { art.pressed = pressed }
    DisposableEffect(art) { onDispose { art.pressed = false } }
    val folded by remember(bar) { derivedStateOf { bar.collapsedFraction > SWITCH_HANDOVER } }
    Box(Modifier.fillMaxSize().onPlaced { from = it.positionInRoot() }) {
        if (!folded) with(LocalDensity.current) {
            val place = headerPlace(root)
            Box(Modifier.align(AbsoluteAlignment.TopLeft).absoluteOffset { IntOffset((place.x - place.radius - from.x).roundToInt(), (place.y - place.radius - from.y).roundToInt()) }
                .size((place.radius * 2f).toDp()).clip(CircleShape)
                .toggleable(saved.on, press, indication = null, role = Role.Switch) {
                    haptics.performHapticFeedback(if (it) HapticFeedbackType.ToggleOn else HapticFeedbackType.ToggleOff)
                    saved.flip()
                }.semantics { contentDescription = SAVED_SWITCH_LABEL })
        }
    }
}

/** Bold, because regular weight reads wrong on a two-line greeting. */
@Composable
private fun Greeting(subtitle: String?, offline: Boolean) {
    val collapsed = inCollapsedBarSlot()
    if (collapsed) {
        Text("Library", style = MaterialTheme.typography.barTitle,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    } else Column(Modifier.padding(bottom = if (subtitle == null) 10.dp else 0.dp)) {
        val hour by rememberHourOfDay()
        AnimatedContent(greetingFor(hour, offline), transitionSpec = {
            (fadeIn(motionMedium()) + slideInVertically(motionSpatial()) { it / 3 })
                .togetherWith(fadeOut(motionShort()) + slideOutVertically(motionSpatial()) { -it / 3 })
        }, label = "greeting") { greeting ->
            Text(greeting, style = MaterialTheme.typography.displaySmall,
                fontWeight = FontWeight.Bold, maxLines = 2, overflow = TextOverflow.Ellipsis)
        }
        // The count is left to each view's own bar.
        if (subtitle != null) Text(subtitle,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** [hour] is 0 to 23. Always two lines, so the bar above the list keeps one height all day. */
internal fun greetingFor(hour: Int, offline: Boolean): String = when {
    offline -> "Your music,\nwith you."
    hour in 5..11 -> "Good\nmorning."
    hour in 12..16 -> "Good\nafternoon."
    hour in 17..21 -> "Good\nevening."
    else -> "Late-night\nlistening."
}

@Composable
private fun rememberHourOfDay(): State<Int> = produceState(LocalTime.now().hour) {
    while (true) {
        val now = LocalTime.now()
        // A second past the turn, so the clock has certainly moved on when this wakes.
        delay(Duration.between(now, now.truncatedTo(ChronoUnit.HOURS).plusHours(1)).toMillis().mod(3_600_000L) + 1_000)
        value = LocalTime.now().hour
    }
}

/**
 * [bar] is the greeting's fold, owned by the caller with the lists' positions, so a page opened from
 * here and closed again returns to the same fold as well as the same row. Otherwise the greeting
 * unfolds on return and pushes the kept row down the screen.
 *
 * [titled] false, beside a navigation rail, leaves a window too short for the greeting with no bar.
 *
 * [saved] is null while there is nothing to switch to. The rows come in again when [order] changes, as for another view.
 *
 * The collapsing bar's nested scroll sits *inside* the pull container, so a drag down at the top
 * unfolds the greeting, and only a further pull refreshes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryTop(tracks: Int, view: LibraryView, choose: (LibraryView) -> Unit,
    refreshing: Boolean, refresh: () -> Unit, bar: TopAppBarState = rememberTopAppBarState(),
    titled: Boolean = true, subtitle: String? = null, offline: Boolean = false, art: GroundArt? = null, order: Any? = null,
    views: List<LibraryView> = LibraryView.entries, saved: SavedSwitch? = null, content: @Composable BoxScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val expanded = libraryHeaderHeight(maxHeight.value, LocalDensity.current.fontScale)
        SideEffect { art?.headerFits = expanded != null }
        val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(bar)
        val arrival = rememberArrival(view, order)
        Column(Modifier.fillMaxSize()) {
            LibraryHeader(subtitle.takeIf { tracks > 0 }, expanded, titled, offline, scrollBehavior, saved)
            // Beside a rail there is no bar to hold the switch, nor a shape.
            LibraryViews(view, choose, views, saved.takeIf { expanded == null && !titled })
            LibraryPane(refreshing, refresh) {
                Box(Modifier.fillMaxSize().then(
                    if (expanded != null) Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
                    else Modifier)) {
                    CompositionLocalProvider(LocalArrival provides arrival) { content() }
                }
            }
        }
        if (saved != null && art != null && expanded != null && titled) BigSwitch(saved, art, bar)
    }
}

/**
 * A pull gesture means nothing to a screen reader and there is no Refresh button, so the same refresh
 * is also an explicit accessibility action, declined while [refreshing].
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun LibraryPane(refreshing: Boolean, refresh: () -> Unit, content: @Composable BoxScope.() -> Unit) {
    val state = rememberPullToRefreshState()
    PullToRefreshBox(
        isRefreshing = refreshing,
        onRefresh = refresh,
        state = state,
        indicator = { PullToRefreshDefaults.LoadingIndicator(state, refreshing, Modifier.align(Alignment.TopCenter)) },
        modifier = Modifier.fillMaxSize().semantics {
            customActions = listOf(CustomAccessibilityAction("Refresh library") {
                if (refreshing) false else { refresh(); true }
            })
        },
        content = content,
    )
}

@Composable
private fun LibraryViews(view: LibraryView, choose: (LibraryView) -> Unit, views: List<LibraryView>, saved: SavedSwitch?) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        LibraryWords(view, views, choose, Modifier.weight(1f))
        if (saved != null) {
            SavedToggle(saved)
            Spacer(Modifier.width(16.dp))
        }
    }
}

/**
 * What is listed, and its order. With [short] names the options are two, and a tap goes to the other one;
 * otherwise they open as a menu. [filter] stands in for the [count].
 */
@Composable
internal fun <T> SortBar(count: String?, options: List<T>, current: T, label: (T) -> String, inset: Dp = 0.dp,
    beside: (@Composable () -> Unit)? = null, short: ((T) -> String)? = null, filter: (@Composable (Modifier) -> Unit)? = null, choose: (T) -> Unit) {
    // [inset]: room the container already leaves, as the album grid's padding does.
    Row(Modifier.fillMaxWidth().padding(start = (if (filter != null) 12.dp else 18.dp) - inset, end = (12.dp - inset).coerceAtLeast(0.dp), bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically) {
        if (filter != null) filter(Modifier.weight(1f))
        else if (count != null) Text(count, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        else Spacer(Modifier.weight(1f))
        if (short != null) OrderToggle(options, current, label, short, choose)
        else OrderButton(options, current, label, choose = choose)
        if (beside != null) { Spacer(Modifier.width(8.dp)); beside() }
    }
}

@Composable
internal fun ShuffleAllButton(enabled: Boolean, shuffle: () -> Unit) =
    FilledIconButton(onClick = shuffle, enabled = enabled, modifier = Modifier.size(width = 44.dp, height = 40.dp)
        .semantics { contentDescription = "Shuffle all" }) { MuonIcon("shuffle", Modifier.size(20.dp)) }

@Composable
private fun <T> OrderToggle(options: List<T>, current: T, label: (T) -> String, short: (T) -> String, choose: (T) -> Unit) {
    val at = options.indexOf(current)
    val next = options[(at + 1) % options.size]
    FilledTonalButton(onClick = { choose(next) }, contentPadding = PaddingValues(start = 12.dp, end = 16.dp),
        modifier = Modifier.semantics {
            contentDescription = "Order: ${label(current)}"
            onClick("Sort by ${label(next)}", null)
        }) {
        MuonIcon("sort", Modifier.size(20.dp))
        Spacer(Modifier.width(7.dp))
        AnimatedContent(at, Modifier.clearAndSetSemantics {}, transitionSpec = {
            val way = if (targetState > initialState) 1 else -1
            (slideInVertically(WordRoll) { it * way } + fadeIn(motionMedium()))
                .togetherWith(slideOutVertically(WordRoll) { -it * way } + fadeOut(motionShort()))
                .using(SizeTransform { _, _ -> spring(dampingRatio = 0.7f, stiffness = 380f) })
        }, label = "order") { Text(short(options[it]), maxLines = 1, softWrap = false) }
    }
}

private val WordRoll = spring<IntOffset>(dampingRatio = 0.7f, stiffness = 380f)

@Composable
internal fun <T> OrderButton(options: List<T>, current: T, label: (T) -> String, modifier: Modifier = Modifier,
    shape: Shape = ButtonDefaults.filledTonalShape, choose: (T) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        // Without the chevron the order reads as a label.
        val order: @Composable RowScope.() -> Unit = {
            Text(label(current), maxLines = 1)
            Spacer(Modifier.width(4.dp))
            MuonIcon("collapse", Modifier.size(18.dp))
        }
        val described = modifier.semantics { contentDescription = "Order: ${label(current)}" }
        FilledTonalButton(onClick = { open = true }, modifier = described, shape = shape,
            contentPadding = PaddingValues(start = 16.dp, end = 12.dp), content = order)
        DropdownMenuPopup(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuGroup(shapes = MenuDefaults.groupShape(0, 1)) {
                options.forEachIndexed { index, option ->
                    SelectableDropdownMenuItem(selected = option == current,
                        onClick = { open = false; choose(option) },
                        text = { Text(label(option)) },
                        shapes = MenuDefaults.itemShape(index, options.size),
                        // As behind the current song, rather than Material's default tertiary.
                        colors = MenuDefaults.selectableItemColors(
                            selectedContainerColor = MaterialTheme.colorScheme.secondaryContainer,
                            selectedTextColor = MaterialTheme.colorScheme.onSecondaryContainer,
                            selectedLeadingIconColor = MaterialTheme.colorScheme.onSecondaryContainer),
                        selectedLeadingIcon = { MuonIcon("check", Modifier.size(18.dp)) })
                }
            }
        }
    }
}

/**
 * Empty playlists are left out: they cannot be opened to anything, and Tauon tends to accumulate them.
 *
 * [state] is owned by the caller so the position outlives an open playlist; the empty or loading
 * message scrolls with its own state so it cannot clamp the kept position.
 */
@Composable
internal fun PlaylistsView(playlists: List<TauonPlaylist>, loading: Boolean, state: LazyListState, tracks: Map<String, List<TauonTrack>>,
    endpoint: ServerEndpoint?, canPlay: Boolean, play: (TauonPlaylist, List<TauonTrack>) -> Unit, open: (String) -> Unit) {
    val listed = playlists.filter { it.count > 0 }
    if (listed.isEmpty()) EmptyMessageList(
        if (loading) "Loading playlists…" else "No playlists yet. Add one in Tauon, then refresh.")
    else BoxWithConstraints(Modifier.fillMaxSize()) {
        val columns = playlistColumns(maxWidth.value - 2 * PLAYLIST_TILE_INSET.value, LocalDensity.current.fontScale)
        LazyColumn(Modifier.fillMaxSize().scrollIndicator(rememberScrollIndicator(state),
            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), bottomInset = LocalUnderBars.current), state = state,
            contentPadding = PaddingValues(start = PLAYLIST_TILE_INSET, end = PLAYLIST_TILE_INSET, top = 10.dp, bottom = 12.dp + LocalUnderBars.current)) {
            itemsIndexed(listed.chunked(columns), key = { _, row -> row.first().id }, contentType = { _, _ -> "playlists" }) { i, row ->
                Row(Modifier.fillMaxWidth().then(arriving(state, i))) {
                    row.forEach { playlist ->
                        val songs = tracks[playlist.id].orEmpty()
                        PlaylistTile(playlist, songs, endpoint, canPlay && songs.any { it.playable }, Modifier.weight(1f), { play(playlist, songs) }) { open(playlist.id) }
                    }
                    if (row.size < columns) Spacer(Modifier.weight((columns - row.size).toFloat()))
                }
            }
        }
    }
}

private val PLAYLIST_TILE_INSET = 6.dp
internal val PLAYLIST_TILE_CORNER = 32.dp

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun PlaylistTile(playlist: TauonPlaylist, songs: List<TauonTrack>, endpoint: ServerEndpoint?, canPlay: Boolean, modifier: Modifier,
    play: () -> Unit, open: () -> Unit) {
    val covers = remember(songs, endpoint) {
        if (endpoint == null) emptyList() else playlistCoverTracks(songs, 4).map { endpoint.url("/api1/pic/medium/${it.id}") }
    }
    val words = flightWords(playlistPictureKey(playlist.id))
    Column(modifier.then(springyClick("Open playlist", RoundedCornerShape(38.dp), open)).padding(PLAYLIST_TILE_INSET)) {
        Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
            val shape = sharedPicture(playlistPictureKey(playlist.id), PLAYLIST_TILE_CORNER).fillMaxSize().clip(RoundedCornerShape(PLAYLIST_TILE_CORNER)).clearAndSetSemantics {}
            if (covers.isEmpty()) CoverPlaceholder(shape, coverSeed(playlist.name, "")) else CoverMosaic(covers, shape)
            FilledIconButton(onClick = play, enabled = canPlay, shape = MaterialShapes.Cookie9Sided.toShape(),
                modifier = words.align(Alignment.BottomEnd).padding(10.dp).size(52.dp)
                    .semantics { contentDescription = "Play ${playlist.name}" }) { MuonIcon("play", Modifier.size(22.dp)) }
        }
        Text(playlist.name, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.SemiBold, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = words.padding(start = 6.dp, top = 8.dp))
        Text("${playlist.count} ${if (playlist.count == 1) "song" else "songs"}", style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, modifier = words.padding(start = 6.dp, bottom = 6.dp))
    }
}

/**
 * [artists] is null while the library is still being grouped or sorted.
 *
 * [state] is owned by the caller so the position outlives an open artist page. The loading and empty message
 * deliberately scrolls with its own state: a moment of loading would otherwise clamp the kept position to its
 * single row.
 */
@Composable
internal fun ArtistsView(artists: List<LibraryArtist>?, loading: Boolean, state: LazyListState, order: ArtistOrder,
    endpoint: ServerEndpoint? = null, open: (LibraryArtist) -> Unit) {
    if (artists.isNullOrEmpty()) EmptyMessageList(
        if (loading || artists == null) "Loading artists…" else "No artists yet. Add music in Tauon, then refresh.")
    else ArtistTiles(artists, { it.key }, { it.name }, { it.tracks.size }, state, podium = order == ArtistOrder.MostSongs,
        picture = { artist, side, mask -> ArtistAvatar(artist, side, endpoint, sharedPicture(artistPictureKey(artist.key)), mask.shape, covers = 1, mask) },
        open = open)
}

internal val ARTIST_TILE_INSET = 5.dp

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun artistShapes(): List<Shape> = listOf(MaterialShapes.Cookie9Sided.toShape(), MaterialShapes.Cookie4Sided.toShape(),
    MaterialShapes.Cookie12Sided.toShape(), MaterialShapes.Cookie6Sided.toShape())

internal fun <T> List<T>.ofArtist(key: String): T = this[Math.floorMod(key.hashCode(), size)]

/** An artist's own, on their tile and their page alike. */
@Composable
internal fun artistShape(key: String): Shape = artistShapes().ofArtist(key)

@Composable
internal fun rememberArtistMasks(side: Dp): List<ShapeMask> {
    val shapes = artistShapes()
    val px = with(LocalDensity.current) { side.roundToPx() }
    return remember(shapes, px) { shapes.map { ShapeMask(it, px) } }
}

/**
 * Artists in cookie shapes, each its own everywhere it is listed. With [podium] the first ones stand largest
 * ([artistTiers]). [lead] adds exactly [leadItems] items above them, which scroll with them.
 */
@Composable
internal fun <A : Any> ArtistTiles(artists: List<A>, key: (A) -> String, name: (A) -> String, songs: (A) -> Int, state: LazyListState,
    podium: Boolean, picture: @Composable (A, Dp, ShapeMask) -> Unit, leadItems: Int = 0, lead: LazyListScope.() -> Unit = {}, open: (A) -> Unit) {
    val shapes = artistShapes()
    val density = LocalDensity.current
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val width = maxWidth - ARTIST_TILE_INSET * 2
        val columns = artistColumns(width.value, density.fontScale)
        val tiers = remember(artists, podium, columns) { artistTiers(artists, podium, columns) }
        val starts = remember(tiers) { rowStarts(tiers.map { it.size }) }
        KeepPlace(state, leadItems, starts, columns.rest)
        // Shared by every tile of a size, so scrolling draws no shapes.
        val masks = remember(shapes, width, columns, density) {
            listOf(columns.first, columns.second, columns.rest).map { across ->
                val side = with(density) { (width / across - ARTIST_TILE_INSET * 2).roundToPx() }
                shapes.map { ShapeMask(it, side) }
            }
        }
        LazyColumn(Modifier.fillMaxSize().scrollIndicator(rememberScrollIndicator(state),
            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), bottomInset = LocalUnderBars.current), state = state,
            contentPadding = PaddingValues(start = ARTIST_TILE_INSET, end = ARTIST_TILE_INSET, bottom = 12.dp + LocalUnderBars.current)) {
            lead()
            itemsIndexed(tiers, key = { _, tier -> "artists:" + key(tier.first()) },
                contentType = { i, _ -> if (podium) minOf(i, 2) else 1 }) { i, tier ->
                val rank = if (podium) minOf(i, 2) else 1
                val across = when (rank) { 0 -> columns.first; 1 -> columns.second; else -> columns.rest }
                val cell = width / across
                // An unfinished row stands in the middle, as the rows above do.
                Row(Modifier.fillMaxWidth().then(arriving(state, leadItems + i)), horizontalArrangement = Arrangement.Center) {
                    tier.forEach { artist ->
                        ArtistTile(name(artist), songs(artist), rank, flightWords(artistPictureKey(key(artist))), Modifier.width(cell), { open(artist) }) {
                            picture(artist, cell - ARTIST_TILE_INSET * 2, masks[rank].ofArtist(key(artist)))
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ArtistTile(name: String, songs: Int, rank: Int, words: Modifier, modifier: Modifier, open: () -> Unit, picture: @Composable () -> Unit) {
    val type = MaterialTheme.typography
    Column(modifier.then(springyClick("Open artist", RoundedCornerShape(24.dp), open)).padding(ARTIST_TILE_INSET),
        horizontalAlignment = Alignment.CenterHorizontally) {
        picture()
        Text(artistLabel(name), style = when (rank) { 0 -> type.titleLarge; 1 -> type.titleSmall; else -> type.labelMedium },
            fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = words.padding(top = 6.dp))
        Text(artistSongCount(songs), style = if (rank == 0) type.bodyMedium else type.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = words)
    }
}

/**
 * An artist's own newest album cover, or from 64 dp up a mosaic of four if there are that many, since
 * Tauon has no artist photos. With no covers it falls back to initials, or a generic artist icon for a
 * blank name.
 *
 * [side] is its width; only the initials' circle grows with the font scale.
 */
@Composable
internal fun ArtistAvatar(artist: LibraryArtist, side: Dp = 40.dp, pictures: CoverSource? = null,
    modifier: Modifier = Modifier, shape: Shape = CircleShape, covers: Int = artistCovers(side), mask: ShapeMask? = null) {
    val shown = remember(artist.key, artist.tracks.size, pictures, covers) {
        if (pictures == null) emptyList()
        else artistCoverTracks(artist, covers).mapNotNull(pictures::cover)
    }
    ArtistPicture(artist.key, artist.name, shown, side, modifier, shape, mask)
}

/** How many covers a circle this wide has room for. */
internal fun artistCovers(side: Dp): Int = if (side >= 64.dp) 4 else 1

/** [ArtistAvatar], given its [covers], at most [artistCovers] of them. */
@Composable
internal fun ArtistPicture(key: String, name: String, covers: List<String>, side: Dp, modifier: Modifier = Modifier,
    shape: Shape = CircleShape, mask: ShapeMask? = null) {
    if (mask != null && covers.size == 1) {
        Artwork(covers[0], modifier.size(side).clearAndSetSemantics {}, mask = mask)
        return
    }
    if (covers.isNotEmpty()) {
        CoverMosaic(covers, modifier.size(side).clip(shape).clearAndSetSemantics {})
        return
    }
    val colors = MaterialTheme.colorScheme
    val large = artistCovers(side) > 1
    val (container, content) = when (artistTone(key)) {
        0 -> colors.primaryContainer to colors.onPrimaryContainer
        1 -> colors.secondaryContainer to colors.onSecondaryContainer
        else -> colors.tertiaryContainer to colors.onTertiaryContainer
    }
    val initials = artistInitials(name)
    // Grows with the text so the initials fit, but from 64 dp only a little: doubled, the circle would
    // squeeze the name beside it into a column.
    val scaled = if (shape === CircleShape) side * LocalDensity.current.fontScale.coerceIn(1f, if (large) 1.25f else 2f) else side
    Box(modifier.size(scaled).clip(shape).background(container).clearAndSetSemantics {},
        contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalContentColor provides content) {
            if (initials.isEmpty()) MuonIcon("artist", Modifier.size(side / 2))
            else Text(initials, style = if (side >= 200.dp) MaterialTheme.typography.displayLarge else if (large) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.labelLarge,
                fontWeight = if (large) FontWeight.Medium else null, maxLines = 1, softWrap = false)
        }
    }
}

/** A null [count] is not yet known and shows nothing. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlaylistBar(name: String, count: Int?, backLabel: String = "Back to playlists", back: () -> Unit) {
    TopAppBar(
        title = { Text(name, style = MaterialTheme.typography.barTitle,
            maxLines = 1, overflow = TextOverflow.Ellipsis) },
        navigationIcon = {
            IconButton(onClick = back,
                modifier = Modifier.semantics { contentDescription = backLabel }) {
                MuonIcon("back")
            }
        },
        actions = {
            if (count != null) Text("$count ${if (count == 1) "song" else "songs"}", style = MaterialTheme.typography.labelLarge,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.padding(end = 16.dp))
        },
        colors = TopAppBarDefaults.topAppBarColors(containerColor = MaterialTheme.colorScheme.background),
        // The scaffold already applies the status bar inset to this content.
        windowInsets = WindowInsets(0, 0, 0, 0),
    )
}

private val ChoicePadding = 17.dp

/**
 * One of a few [options], marked by shape as well as colour. The pressed button widens and the others give way,
 * within a width that fits every label; with large text the row scrolls instead.
 */
@Composable
internal fun <T> ConnectedChoices(options: List<T>, current: T, label: (T) -> String, described: (T) -> String, choose: (T) -> Unit, modifier: Modifier) {
    val style = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val widths = remember(style, density, options) {
        with(density) { options.map { measurer.measure(label(it), style).size.width.toDp() + ChoicePadding * 2 } }
    }
    val gap = ButtonGroupDefaults.ConnectedSpaceBetween
    BoxWithConstraints(modifier) {
        val whole = widths.fold(gap * (options.size - 1)) { sum, width -> sum + width }
        val fits = whole <= maxWidth
        Row((if (fits) Modifier.width(whole) else Modifier.horizontalScroll(rememberScrollState())).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(gap)) {
            options.forEachIndexed { index, choice ->
                val press = remember { MutableInteractionSource() }
                ToggleButton(checked = current == choice, onCheckedChange = { choose(choice) }, interactionSource = press,
                    shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                    contentPadding = PaddingValues(horizontal = if (fits) 0.dp else ChoicePadding),
                    // One choice of several, so it reads as a radio button.
                    modifier = (if (fits) pressedWeight(press, widths[index].value) else Modifier)
                        .semantics { role = Role.RadioButton; contentDescription = described(choice) }) {
                    Text(label(choice), maxLines = 1, softWrap = false, modifier = Modifier.clearAndSetSemantics {})
                }
            }
        }
    }
}

@Composable
internal fun CoverMosaic(covers: List<String>, modifier: Modifier) {
    Box(modifier) {
        if (covers.size < 4) Artwork(covers.firstOrNull(), Modifier.fillMaxSize())
        else Column(Modifier.fillMaxSize()) {
            covers.take(4).chunked(2).forEach { pair ->
                Row(Modifier.weight(1f)) { pair.forEach { Artwork(it, Modifier.weight(1f).fillMaxHeight()) } }
            }
        }
    }
}
