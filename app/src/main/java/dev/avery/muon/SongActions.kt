package dev.avery.muon

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalViewConfiguration
import androidx.compose.ui.platform.ViewConfiguration
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch

/** Null for a song without an album tag. */
internal fun songAlbum(track: TauonTrack, albums: List<LibraryAlbum>?): LibraryAlbum? {
    if (track.album.isBlank()) return null
    val key = trackAlbumKey(track)
    return albums?.firstOrNull { it.key == key }
}

/** In credit order; empty for an untagged song. */
internal fun songArtists(track: TauonTrack, artists: List<LibraryArtist>?): List<LibraryArtist> {
    if (artists == null || track.artist.isBlank()) return emptyList()
    val byKey = trackArtistKeys(track)
    return byKey.mapNotNull { key -> artists.firstOrNull { it.key == key } }
}

internal fun queuedMessage(title: String, next: Boolean): String {
    val name = "“${title.ifBlank { "Untitled" }}”"
    return if (next) "$name will play next" else "$name added to the queue"
}

/** [album] and [artists] leave out the page already on show. */
@Composable
internal fun SongActionsSheet(track: TauonTrack, endpoint: ServerEndpoint?, rise: MenuRise, canQueue: Boolean,
    album: LibraryAlbum?, artists: List<LibraryArtist>, dismiss: () -> Unit,
    queue: (next: Boolean) -> Unit, goToAlbum: (LibraryAlbum) -> Unit, goToArtist: (LibraryArtist) -> Unit,
    canSave: Boolean = false, save: () -> Unit = {}, play: (() -> Unit)? = null) {
    // A live song never removes or claims a copy saved earlier under its track number.
    val actions = listOfNotNull(
        play.takeIf { canQueue }?.let { MenuAction("play", "Play", formatTime(track.durationMs), leads = true, run = it) },
        if (canQueue) MenuAction("play-next", "Play next") { queue(true) } else null,
        if (canQueue) MenuAction("add-queue", "Add to queue") { queue(false) } else null,
        if (canSave) MenuAction("download", "Save a copy", formatBytes(downloadEstimate(listOf(track))), run = save) else null)
    SongSheet(track.title, track.artist, endpoint?.url("/api1/pic/medium/${track.id}"), track.coverSeed(), rise, dismiss, actions,
        SongPlaces(endpoint, album, artists, goToAlbum, goToArtist))
}

/** Where a song's menu can go. */
internal class SongPlaces(val endpoint: ServerEndpoint?, val album: LibraryAlbum?, val artists: List<LibraryArtist>,
    val goToAlbum: (LibraryAlbum) -> Unit, val goToArtist: (LibraryArtist) -> Unit)

/** A song's menu: its [cover] over the edge, then [actions], then [places]. The sheet closes before the chosen one runs. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SongSheet(title: String, credits: String, cover: String?, seed: Int, rise: MenuRise, dismiss: () -> Unit,
    actions: List<MenuAction>, places: SongPlaces?) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    var choosing by remember { mutableStateOf(false) }
    fun choose(action: () -> Unit) {
        if (choosing) return
        choosing = true
        scope.launch {
            try { completeSheetAction({ sheet.hide() }, { !sheet.isVisible }, dismiss, action) }
            finally { choosing = false }
        }
    }
    CoverTheme(cover) {
        val colors = MaterialTheme.colorScheme
        // Clear, as the cover stands above the sheet's own edge, which the content draws.
        ModalBottomSheet(onDismissRequest = dismiss, sheetState = sheet, shape = RectangleShape, containerColor = Color.Transparent,
            contentColor = colors.onSurface, dragHandle = null, contentWindowInsets = { WindowInsets(0) }) {
            DisposableEffect(rise) { onDispose { rise.share = 0f } }
            Box(Modifier.onGloballyPositioned {
                val floor = it.findRootCoordinates().size.height
                rise.share = if (it.size.height > 0) ((floor - it.positionInRoot().y) / it.size.height).coerceIn(0f, 1f) else 0f
            }) {
                Column(Modifier.padding(top = MENU_COVER_RISE).fillMaxWidth().clip(RoundedCornerShape(topStart = 34.dp, topEnd = 34.dp))
                    .background(if (colors.isDark()) colors.surfaceContainerLow else colors.surfaceContainer)
                    .verticalScroll(rememberScrollState()).navigationBarsPadding().padding(start = 12.dp, end = 12.dp, bottom = 12.dp)) {
                    Column(Modifier.fillMaxWidth().heightIn(min = MENU_COVER - MENU_COVER_RISE + 16.dp)
                        .padding(start = 6.dp + MENU_COVER + 16.dp, end = 6.dp, top = 14.dp, bottom = 16.dp), verticalArrangement = Arrangement.Bottom) {
                        Text(title.ifBlank { "Untitled" }, style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.SemiBold, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        displayCredits(credits).ifBlank { null }?.let {
                            Text(it, style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant,
                                maxLines = 1, overflow = TextOverflow.Ellipsis)
                        }
                    }
                    actions.forEachIndexed { i, action ->
                        MenuTile(action.label, action.detail, groupPlace(i, actions.size), action.leads, onClick = { choose(action.run) }) { MenuIcon(action.icon, action.leads) }
                    }
                    if (places != null) PlaceTiles(places, apart = actions.isNotEmpty(), ::choose)
                }
                Artwork(cover, Modifier.padding(start = 18.dp).size(MENU_COVER).shadow(10.dp, RoundedCornerShape(32.dp)), seed)
            }
        }
    }
}

@Composable
private fun PlaceTiles(places: SongPlaces, apart: Boolean, choose: (() -> Unit) -> Unit) {
    val count = listOfNotNull(places.album).size + places.artists.size
    if (apart && count > 0) Spacer(Modifier.height(10.dp))
    places.album?.let { a ->
        MenuTile(albumLabel(a.title), if (AlbumKind.Singles.lists(a.tracks.size)) "Single" else "Album", groupPlace(0, count),
            says = "Go to album, ${albumLabel(a.title)}", onClick = { choose { places.goToAlbum(a) } }) {
            Artwork(albumArt(places.endpoint, a), Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)), coverSeed(a.title, a.artist))
        }
    }
    places.artists.forEachIndexed { i, a ->
        MenuTile(artistLabel(a.name), "Artist", groupPlace(count - places.artists.size + i, count),
            says = "Go to artist, ${artistLabel(a.name)}", onClick = { choose { places.goToArtist(a) } }) {
            ArtistAvatar(a, 42.dp, places.endpoint, shape = artistShape(a.key))
        }
    }
}

private val MENU_COVER = 116.dp
private val MENU_COVER_RISE = 40.dp

internal class MenuAction(val icon: String, val label: String, val detail: String? = null, val leads: Boolean = false, val run: () -> Unit)

// In a circle of its own; the one that leads is already on a filled tile.
@Composable
internal fun MenuIcon(icon: String, leads: Boolean = false) {
    val colors = MaterialTheme.colorScheme
    Box(Modifier.size(42.dp).background(if (leads) Color.Transparent else colors.secondaryContainer, CircleShape), contentAlignment = Alignment.Center) {
        CompositionLocalProvider(LocalContentColor provides if (leads) colors.onPrimary else colors.onSecondaryContainer) { MuonIcon(icon, Modifier.size(22.dp)) }
    }
}

/**
 * A row of a menu's group, whose corners round off under the finger. [says] is for a screen reader where the [label]
 * is only a name, which then also gets an arrow.
 */
@Composable
internal fun MenuTile(label: String, detail: String?, place: GroupPlace, leads: Boolean = false, says: String? = null, modifier: Modifier = Modifier, onClick: () -> Unit,
    leading: @Composable () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val quiet = if (leads) colors.onPrimary else colors.onSurfaceVariant
    SegmentedListItem(onClick = onClick,
        shapes = ListItemDefaults.shapes(shape = groupShape(place, false), pressedShape = RoundedCornerShape(30.dp)),
        colors = ListItemDefaults.segmentedColors(
            containerColor = if (leads) colors.primary else if (colors.isDark()) colors.surfaceContainerHigh else colors.surfaceContainerLow,
            contentColor = if (leads) colors.onPrimary else colors.onSurface),
        leadingContent = leading,
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (detail != null) Text(detail, color = quiet, style = MaterialTheme.typography.bodyMedium, maxLines = 1)
                if (says != null) { Spacer(Modifier.width(4.dp)); MuonIcon("forward", Modifier.size(18.dp)) }
            }
        },
        contentPadding = PaddingValues(start = 11.dp, end = 18.dp, top = if (leads) 12.dp else 9.dp, bottom = if (leads) 12.dp else 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.padding(top = if (place.startsGroup) 0.dp else GROUP_GAP).then(modifier).fillMaxWidth()
            .then(if (says != null) Modifier.semantics { contentDescription = says } else Modifier)) {
        Text(label, style = MaterialTheme.typography.titleMedium, fontWeight = if (leads) FontWeight.Bold else FontWeight.SemiBold,
            maxLines = 1, overflow = TextOverflow.Ellipsis)
    }
}

/** Android waits 400 ms before a hold counts, which feels slow for a menu. A longer wait the user has set for themselves stays. */
@Composable
internal fun rememberSoonerHold(): ViewConfiguration {
    val base = LocalViewConfiguration.current
    return remember(base) {
        object : ViewConfiguration by base {
            override val longPressTimeoutMillis get() = base.longPressTimeoutMillis.let { if (it > ANDROID_HOLD_MILLIS) it else minOf(it, HOLD_MILLIS) }
        }
    }
}

private const val ANDROID_HOLD_MILLIS = 400L
private const val HOLD_MILLIS = 290L

internal fun ColorScheme.isDark(): Boolean = background.luminance() < 0.5f
