package dev.avery.muon

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.material3.pulltorefresh.PullToRefreshDefaults
import androidx.compose.material3.pulltorefresh.rememberPullToRefreshState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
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
import androidx.compose.ui.unit.dp
import java.time.Duration
import java.time.LocalTime
import java.time.temporal.ChronoUnit
import kotlinx.coroutines.delay

/** Below this much room for the list, a greeting is taking space the music needs. */
private const val LIBRARY_MINIMUM_LIST = 240f

/** How tall the greeting may be, or `null` when the window cannot afford one. */
internal fun libraryHeaderHeight(windowHeight: Float, fontScale: Float): Float? =
    largeBarHeight(windowHeight, fontScale, LIBRARY_MINIMUM_LIST)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun LibraryHeader(subtitle: String?, expandedHeight: Float?, titled: Boolean, offline: Boolean,
    scrollBehavior: TopAppBarScrollBehavior) {
    // Clear, for the art behind the page ([GroundArt]).
    val colors = TopAppBarDefaults.topAppBarColors(containerColor = Color.Transparent, scrolledContainerColor = Color.Transparent)
    // The scaffold already applies the status bar inset to this content.
    val insets = WindowInsets(0, 0, 0, 0)
    if (expandedHeight == null) {
        // Beside a rail, whose selected Library already names the screen, a bar saying so again
        // would spend a short window's height on nothing: the chips start at the top instead.
        if (!titled) return
        TopAppBar(title = { Text("Library", style = MaterialTheme.typography.barTitle) },
            colors = colors, windowInsets = insets)
    } else {
        LargeTopAppBar(
            title = { Greeting(subtitle, offline) },
            colors = colors,
            expandedHeight = expandedHeight.dp,
            windowInsets = insets,
            scrollBehavior = scrollBehavior,
        )
    }
}

/** Bold, because regular weight reads wrong on a two-line greeting. */
@Composable
private fun Greeting(subtitle: String?, offline: Boolean) {
    val collapsed = inCollapsedBarSlot()
    if (collapsed) {
        Text("Library", style = MaterialTheme.typography.barTitle,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    } else Column {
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
 * [beside] stands at the end of the views' row.
 *
 * The collapsing bar's nested scroll sits *inside* the pull container, so a drag down at the top
 * unfolds the greeting, and only a further pull refreshes.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LibraryTop(tracks: Int, view: LibraryView, choose: (LibraryView) -> Unit,
    refreshing: Boolean, refresh: () -> Unit, bar: TopAppBarState = rememberTopAppBarState(),
    titled: Boolean = true, subtitle: String = "Streaming from Tauon on your desktop", offline: Boolean = false, art: GroundArt? = null,
    views: List<LibraryView> = LibraryView.entries, beside: (@Composable () -> Unit)? = null, content: @Composable BoxScope.() -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val expanded = libraryHeaderHeight(maxHeight.value, LocalDensity.current.fontScale)
        SideEffect { art?.headerFits = expanded != null }
        val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(bar)
        Column(Modifier.fillMaxSize()) {
            LibraryHeader(subtitle.takeIf { tracks > 0 }, expanded, titled, offline, scrollBehavior)
            LibraryChips(view, choose, views, beside)
            LibraryPane(refreshing, refresh) {
                Box(Modifier.fillMaxSize().then(
                    if (expanded != null) Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)
                    else Modifier)) {
                    content()
                }
            }
        }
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
internal fun LibraryChips(view: LibraryView, choose: (LibraryView) -> Unit, views: List<LibraryView> = LibraryView.entries,
    beside: (@Composable () -> Unit)? = null) {
    if (beside == null) ConnectedViews(view, views, choose, Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 4.dp))
    else Row(Modifier.padding(start = 24.dp, end = 16.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        ConnectedViews(view, views, choose, Modifier.weight(1f))
        Spacer(Modifier.width(8.dp))
        beside()
    }
}

/**
 * The order is a menu rather than more chips, so it does not compete with the views above it, and the
 * chosen order is marked by a check, not by colour alone.
 */
@Composable
internal fun <T> SortBar(count: String?, options: List<T>, current: T, label: (T) -> String, inset: Dp = 0.dp,
    choose: (T) -> Unit) {
    // [inset]: room the container already leaves, as the album grid's padding does.
    Row(Modifier.fillMaxWidth().padding(start = 24.dp - inset, end = (12.dp - inset).coerceAtLeast(0.dp)),
        verticalAlignment = Alignment.CenterVertically) {
        if (count != null) Text(count, style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        else Spacer(Modifier.weight(1f))
        OrderButton(options, current, label, choose = choose)
    }
}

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
internal fun PlaylistRows(playlists: List<TauonPlaylist>, loading: Boolean, state: LazyListState,
    tracks: Map<String, List<TauonTrack>> = emptyMap(), endpoint: ServerEndpoint? = null, open: (String) -> Unit) {
    val listed = playlists.filter { it.count > 0 }
    if (listed.isEmpty()) EmptyMessageList(
        if (loading) "Loading playlists…" else "No playlists yet. Add one in Tauon, then refresh.")
    else LazyColumn(Modifier.fillMaxSize().scrollIndicator(rememberScrollIndicator(state),
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), bottomInset = LocalUnderBars.current), state = state,
        contentPadding = PaddingValues(bottom = 12.dp + LocalUnderBars.current)) {
        items(listed, key = { it.id }, contentType = { "playlist" }) { playlist ->
            ListItem(
                onClick = { open(playlist.id) },
                supportingContent = {
                    Text("${playlist.count} ${if (playlist.count == 1) "song" else "songs"}")
                },
                leadingContent = {
                    val covers = remember(tracks[playlist.id], endpoint) {
                        if (endpoint == null) emptyList()
                        else playlistCoverTracks(tracks[playlist.id].orEmpty(), 4).map { endpoint.url("/api1/pic/medium/${it.id}") }
                    }
                    if (covers.isEmpty()) MuonIcon("library")
                    else CoverMosaic(covers, Modifier.size(56.dp).clip(RoundedCornerShape(12.dp)).clearAndSetSemantics {})
                },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.semantics { onClick(label = "Open playlist") { open(playlist.id); true } },
            ) { Text(playlist.name, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/**
 * [artists] is null while the library is still being grouped or sorted. Each row is announced by the
 * artist's full name; the avatar is decoration.
 *
 * [state] is owned by the caller so the position outlives an open artist page. Rows are keyed, so a
 * refresh that moved the first visible artist finds it again; one that removed it keeps the index,
 * within the new length. The loading and empty message deliberately scrolls with its own state: a
 * moment of loading would otherwise clamp the kept position to its single row.
 */
@Composable
internal fun ArtistRows(artists: List<LibraryArtist>?, loading: Boolean, state: LazyListState,
    endpoint: ServerEndpoint? = null, open: (LibraryArtist) -> Unit) {
    if (artists.isNullOrEmpty()) EmptyMessageList(
        if (loading || artists == null) "Loading artists…" else "No artists yet. Add music in Tauon, then refresh.")
    else ArtistList(artists, { it.key }, { it.name }, { it.tracks.size }, state,
        picture = { ArtistAvatar(it, endpoint = endpoint, modifier = sharedPicture(artistPictureKey(it.key))) }, open = open)
}

/** [lead] stands above the artists and scrolls with them. */
@Composable
internal fun <A : Any> ArtistList(artists: List<A>, key: (A) -> String, name: (A) -> String, songs: (A) -> Int, state: LazyListState,
    picture: @Composable (A) -> Unit, lead: LazyListScope.() -> Unit = {}, open: (A) -> Unit) {
    LazyColumn(Modifier.fillMaxSize().scrollIndicator(rememberScrollIndicator(state),
        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f), bottomInset = LocalUnderBars.current), state = state,
        contentPadding = PaddingValues(bottom = 12.dp + LocalUnderBars.current)) {
        lead()
        items(artists, key = key, contentType = { "artist" }) { artist ->
            ListItem(
                onClick = { open(artist) },
                supportingContent = { Text(artistSongCount(songs(artist))) },
                leadingContent = { picture(artist) },
                colors = ListItemDefaults.colors(containerColor = MaterialTheme.colorScheme.background),
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.semantics { onClick(label = "Open artist") { open(artist); true } },
            ) { Text(artistLabel(name(artist)), maxLines = 1, overflow = TextOverflow.Ellipsis) }
        }
    }
}

/**
 * An artist's own newest album cover, or from 64 dp up a mosaic of four if there are that many, since
 * Tauon has no artist photos. With no covers it falls back to initials, or a generic artist icon for a
 * blank name.
 *
 * [side] is the circle's width; only the initials' circle grows with the font scale.
 */
@Composable
internal fun ArtistAvatar(artist: LibraryArtist, side: Dp = 40.dp, endpoint: ServerEndpoint? = null,
    modifier: Modifier = Modifier) {
    val covers = remember(artist.key, artist.tracks.size, endpoint, side) {
        if (endpoint == null) emptyList()
        else artistCoverTracks(artist, artistCovers(side)).map { endpoint.url("/api1/pic/medium/${it.id}") }
    }
    ArtistPicture(artist.key, artist.name, covers, side, modifier)
}

/** How many covers a circle this wide has room for. */
internal fun artistCovers(side: Dp): Int = if (side >= 64.dp) 4 else 1

/** [ArtistAvatar], given its [covers], at most [artistCovers] of them. */
@Composable
internal fun ArtistPicture(key: String, name: String, covers: List<String>, side: Dp, modifier: Modifier = Modifier) {
    if (covers.isNotEmpty()) {
        CoverMosaic(covers, modifier.size(side).clip(CircleShape).clearAndSetSemantics {})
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
    val scaled = side * LocalDensity.current.fontScale.coerceIn(1f, if (large) 1.25f else 2f)
    Box(modifier.size(scaled).clip(CircleShape).background(container).clearAndSetSemantics {},
        contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalContentColor provides content) {
            if (initials.isEmpty()) MuonIcon("artist", Modifier.size(side / 2))
            else Text(initials, style = if (large) MaterialTheme.typography.headlineLarge else MaterialTheme.typography.labelLarge,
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

/** Also counted in the width each view button needs. */
private val ViewButtonPadding = 12.dp

/**
 * The chosen view's button is marked by shape as well as colour. The buttons share the width while every
 * label fits; with large text they keep their own widths and the row scrolls.
 */
@Composable
private fun ConnectedViews(view: LibraryView, views: List<LibraryView>, choose: (LibraryView) -> Unit, modifier: Modifier) {
    val style = MaterialTheme.typography.labelLarge
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val widest = remember(style, density, views) {
        with(density) { views.maxOf { measurer.measure(it.name, style).size.width }.toDp() }
    }
    val gap = ButtonGroupDefaults.ConnectedSpaceBetween
    BoxWithConstraints(modifier) {
        val fits = (widest + ViewButtonPadding * 2) * views.size + gap * (views.size - 1) <= maxWidth
        Row((if (fits) Modifier.fillMaxWidth() else Modifier.horizontalScroll(rememberScrollState())).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(gap)) {
            views.forEachIndexed { index, choice ->
                ToggleButton(checked = view == choice, onCheckedChange = { choose(choice) },
                    shapes = when (index) {
                        0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                        views.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                        else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                    },
                    contentPadding = PaddingValues(horizontal = ViewButtonPadding),
                    // One choice of several, so it reads as a radio button.
                    modifier = (if (fits) Modifier.weight(1f) else Modifier).semantics { role = Role.RadioButton }) {
                    Text(choice.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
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
