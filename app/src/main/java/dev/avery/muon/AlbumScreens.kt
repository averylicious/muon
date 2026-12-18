package dev.avery.muon

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Its first track's larger picture, which the disk cache keeps. */
internal fun albumArt(endpoint: ServerEndpoint?, album: LibraryAlbum): String? =
    album.tracks.firstOrNull()?.let { endpoint?.url("/api1/pic/medium/${it.id}") }

/**
 * [albums] is null while the library is still being grouped or sorted. [state] is owned by the caller
 * so the position outlives an open album. [recent] leads the grid as Jump back in when there are
 * enough of them.
 */
@Composable
internal fun AlbumGrid(albums: List<LibraryAlbum>?, loading: Boolean, endpoint: ServerEndpoint?,
    state: LazyGridState, recent: List<LibraryAlbum> = emptyList(), sortBar: (@Composable () -> Unit)? = null,
    open: (LibraryAlbum) -> Unit) {
    if (albums.isNullOrEmpty()) EmptyMessageList(
        if (loading || albums == null) "Loading albums…" else "No albums yet. Add music in Tauon, then refresh.")
    else LazyVerticalGrid(GridCells.Adaptive(160.dp), Modifier.fillMaxSize(), state = state,
        // Each tile carries 8 dp of its own padding, so a press lights a box with room around the title;
        // the grid's own padding is smaller to match.
        contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 0.dp, bottom = 8.dp + LocalUnderBars.current)) {
        if (recent.size >= RECENT_ALBUMS_SHOWN_FROM) jumpBackIn(recent, endpoint, open)
        sortBar?.let { bar -> item(key = "sort", span = { GridItemSpan(maxLineSpan) }, contentType = "sort") { bar() } }
        items(albums, key = { it.key }, contentType = { "album" }) { album ->
            Column(springyClick("Open album", RoundedCornerShape(24.dp)) { openWhole(state, album, open) }.padding(8.dp)) {
                Artwork(albumArt(endpoint, album), sharedPicture(albumPictureKey(album.key))
                    .fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(16.dp)))
                Text(albumLabel(album.title), style = MaterialTheme.typography.titleSmall, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 2.dp, top = 8.dp))
                Text(artistLabel(displayCredits(album.artist)), style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(start = 2.dp, bottom = 4.dp))
            }
        }
    }
}

/**
 * [album] is null while this library's albums are still being grouped, when the page waits with its
 * [title] and Back still works.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AlbumPage(album: LibraryAlbum?, title: String, endpoint: ServerEndpoint?, currentIndex: Int,
    playing: () -> Boolean, ready: Boolean, backLabel: String = "Back to albums", saveKey: String? = null,
    actions: (TauonTrack) -> Unit, back: () -> Unit, playAll: (shuffle: Boolean) -> Unit, play: (TauonTrack, Int) -> Unit) {
    val colors = MaterialTheme.colorScheme
    val playable = album?.tracks?.any { it.playable } == true && ready
    val state = rememberLazyListState()
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Sideways the stacked cover alone filled the height; beside the title, the first songs show too.
        val sideways = sidewaysLayout(maxWidth.value, maxHeight.value)
        val cover = (maxHeight * 0.32f).coerceIn(96.dp, 144.dp)
        LazyColumn(Modifier.fillMaxSize(), state = state,
            contentPadding = PaddingValues(bottom = 16.dp + LocalUnderBars.current + PAGE_TOOLBAR_ROOM)) {
            item(key = "back", contentType = "back") {
                IconButton(onClick = back, modifier = Modifier.padding(start = 8.dp)
                    .semantics { contentDescription = backLabel }) { MuonIcon("back") }
            }
            if (sideways) item(key = "header", contentType = "header") {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Artwork(album?.let { albumArt(endpoint, it) },
                        (album?.let { sharedPicture(albumPictureKey(it.key)) } ?: Modifier).size(cover)
                            .clip(RoundedCornerShape(24.dp)))
                    Column(Modifier.weight(1f).padding(start = 16.dp)) {
                        Text(albumLabel(album?.title ?: title), style = MaterialTheme.typography.headlineSmall,
                            fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (album != null) Text("${artistLabel(displayCredits(album.artist))} · ${albumSummary(album.tracks)}",
                            style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 1,
                            overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 4.dp))
                        PlayAllButtons(playable, playAll, album?.tracks.orEmpty(), endpoint, PaddingValues(top = 12.dp), saveKey)
                    }
                }
            } else item(key = "header", contentType = "header") {
                Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 4.dp, bottom = 12.dp),
                    horizontalAlignment = Alignment.CenterHorizontally) {
                    Artwork(album?.let { albumArt(endpoint, it) },
                        (album?.let { sharedPicture(albumPictureKey(it.key)) } ?: Modifier).fillMaxWidth(0.62f).aspectRatio(1f)
                            .clip(RoundedCornerShape(32.dp)))
                    Text(albumLabel(album?.title ?: title), style = MaterialTheme.typography.headlineSmall,
                        fontWeight = FontWeight.Medium, maxLines = 3, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center,
                        modifier = Modifier.padding(top = 16.dp))
                    if (album != null) Text("${artistLabel(displayCredits(album.artist))} · ${albumSummary(album.tracks)}",
                        style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant, maxLines = 2,
                        overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center, modifier = Modifier.padding(top = 4.dp))
                }
            }
            if (!sideways) item(key = "actions", contentType = "actions") { PlayAllButtons(playable, playAll, album?.tracks.orEmpty(), endpoint, saveKey = saveKey) }
            if (album != null) item(key = "download", contentType = "download") { DownloadAll(album.tracks, endpoint) }
            if (album == null) item(key = "waiting", contentType = "waiting") {
                Text("Loading album…", color = colors.onSurfaceVariant, modifier = Modifier.padding(24.dp))
            } else itemsIndexed(album.tracks, key = { i, t -> "${t.id}#$i" }, contentType = { _, _ -> "track" }) { i, track ->
                val current = i == currentIndex
                AlbumTrackRow(
                    index = i,
                    count = album.tracks.size,
                    track = track,
                    albumArtist = album.artist,
                    current = current,
                    playing = if (current) playing() else false,
                    ready = ready,
                    play = { play(track, i) },
                    actions = { actions(track) },
                )
            }
        }
        PageToolbar(state, actionsIndex = pageActionsIndex(sideways), enabled = playable, backLabel = backLabel, back = back, playAll = playAll)
    }
}

@Composable
private fun AlbumTrackRow(index: Int, count: Int, track: TauonTrack, albumArtist: String,
    current: Boolean, playing: Boolean, ready: Boolean, play: () -> Unit, actions: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val place = groupPlace(index, count)
    val shape = groupShape(place, current)
    val ground = rowGround(current, if (current) colors.secondaryContainer else colors.surfaceContainerLow)
    Row(Modifier.fillMaxWidth()
        .padding(start = GROUP_INSET, end = GROUP_INSET, top = if (place.startsGroup) 0.dp else GROUP_GAP)
        .heightIn(min = 56.dp)
        .clip(shape)
        .background(ground)
        .combinedClickable(enabled = track.playable && ready, onClickLabel = "Play",
            onLongClickLabel = "Song actions", onLongClick = actions, onClick = play)
        .padding(start = 16.dp, end = 0.dp, top = 8.dp, bottom = 8.dp)
        .semantics { if (current) stateDescription = "Now playing" },
        verticalAlignment = Alignment.CenterVertically) {
        // Tabular digits, so 1, 10 and the playing bars share one column.
        Box(Modifier.width(TRACK_NUMBER_SLOT), contentAlignment = Alignment.Center) {
            if (current) NowPlayingBars(playing)
            // Numbered down the page: an album the library holds only part of would otherwise
            // skip numbers where its tags leave gaps.
            else Text("${index + 1}", style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                color = colors.onSurfaceVariant, maxLines = 1, softWrap = false)
        }
        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
            Text(track.title.ifBlank { "Untitled" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = if (current) colors.onSecondaryContainer else if (track.playable) colors.onSurface else colors.onSurfaceVariant,
                fontWeight = if (current) FontWeight.SemiBold else FontWeight.Medium)
            // Only a guest artist is worth a line: the album's own artist is already above.
            val credits = displayCredits(track.artist)
            if (credits.isNotBlank() && !credits.equals(displayCredits(albumArtist), ignoreCase = true))
                Text(credits, style = MaterialTheme.typography.bodySmall,
                    color = if (current) colors.onSecondaryContainer.copy(alpha = 0.8f) else colors.onSurfaceVariant,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        Text(formatTime(track.durationMs), style = MaterialTheme.typography.labelSmall,
            color = if (current) colors.onSecondaryContainer else colors.onSurfaceVariant,
            textAlign = TextAlign.End, maxLines = 1, softWrap = false, modifier = Modifier.widthIn(min = 44.dp))
        SongMenuButton(track.title, track.artist,
            if (current) colors.onSecondaryContainer else colors.onSurfaceVariant, actions)
    }
}

/**
 * Opens an album from the grid, first bringing its tile fully into view when part of it is hidden
 * above the viewport: the cover flies from the whole tile, and Back flies it home to the whole tile.
 * Applied at the next layout, the same one the flight measures from.
 */
private fun openWhole(state: LazyGridState, album: LibraryAlbum, open: (LibraryAlbum) -> Unit) {
    val tile = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == album.key }
    if (tile != null && tileHiddenAbove(tile.offset.y)) state.requestScrollToItem(tile.index)
    open(album)
}

/** Wide enough for a three-digit track number in labelLarge. */
private val TRACK_NUMBER_SLOT = 32.dp

/** [offsetY] is from the top of the grid's viewport. */
internal fun tileHiddenAbove(offsetY: Int): Boolean = offsetY < 0

/**
 * [saveKey] names the page for [SaveBatches]: its Save copies shows that batch's progress, and says
 * whether it is on screen so the floating pill can stand in for it when it isn't.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PlayAllButtons(enabled: Boolean, playAll: (shuffle: Boolean) -> Unit,
    saveTracks: List<TauonTrack> = emptyList(), endpoint: ServerEndpoint? = null,
    padding: PaddingValues = PaddingValues(horizontal = 20.dp, vertical = 12.dp), saveKey: String? = null) {
    val context = LocalContext.current
    val saveable = remember(saveTracks) { saveTracks.filter { it.playable } }
    val canSave = endpoint != null && saveable.isNotEmpty()
    val outer = 26.dp
    val inner = 8.dp
    val pressed = RoundedCornerShape(50)
    Row(Modifier.fillMaxWidth().padding(padding),
        horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        val playPress = remember { MutableInteractionSource() }
        val shufflePress = remember { MutableInteractionSource() }
        val labelPadding = PaddingValues(horizontal = 16.dp, vertical = 8.dp)
        Button(onClick = { playAll(false) }, enabled = enabled, interactionSource = playPress,
            contentPadding = labelPadding,
            modifier = pressedWeight(playPress, 1.3f).heightIn(min = 56.dp),
            shapes = ButtonDefaults.shapes(RoundedCornerShape(outer, inner, inner, outer), pressed)) {
            MuonIcon("play", Modifier.size(20.dp)); Spacer(Modifier.width(8.dp))
            Text("Play", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        }
        FilledTonalButton(onClick = { playAll(true) }, enabled = enabled, interactionSource = shufflePress,
            contentPadding = labelPadding,
            modifier = pressedWeight(shufflePress, 1f).heightIn(min = 56.dp),
            shapes = ButtonDefaults.shapes(if (canSave) RoundedCornerShape(inner) else RoundedCornerShape(inner, outer, outer, inner), pressed)) {
            MuonIcon("shuffle", Modifier.size(20.dp)); Spacer(Modifier.width(8.dp))
            Text("Shuffle", maxLines = 1, softWrap = false, overflow = TextOverflow.Ellipsis)
        }
        if (canSave) {
            val batch = SaveBatches.batch?.takeIf { saveKey != null && it.sourceKey == saveKey }
            val token = remember { Any() }
            DisposableEffect(token) { onDispose { SaveBatches.saveButtonShown(token, null) } }
            // While its batch runs, another tap would only save the same songs twice.
            FilledTonalButton(onClick = { if (batch?.active != true) endpoint?.let { OfflineStore.add(context, it, saveable, saveKey) } },
                contentPadding = PaddingValues(0.dp),
                modifier = Modifier.width(60.dp).heightIn(min = 56.dp)
                    .onGloballyPositioned { SaveBatches.saveButtonShown(token, saveKey?.takeIf { _ -> mostlyOnScreen(it) }) }
                    .semantics {
                        contentDescription = "Save copies"
                        if (batch != null && batch.active) stateDescription = "Saving ${batch.doneCount} of ${batch.totalCount}"
                        else if (batch != null && batch.justFinished) stateDescription = "Saved"
                    },
                shapes = ButtonDefaults.shapes(RoundedCornerShape(inner, outer, outer, inner), pressed)) {
                SaveCopiesIcon(batch)
            }
        }
    }
}

private enum class SavePhase { Idle, Saving, Done }

// A 32 dp ring of songs settled out of those accepted, then a check for SAVE_BATCH_DONE_MS.
@Composable
private fun SaveCopiesIcon(batch: ActiveSaveBatch?) {
    val phase = when {
        batch?.active == true -> SavePhase.Saving
        batch?.justFinished == true -> SavePhase.Done
        else -> SavePhase.Idle
    }
    val share by animateFloatAsState(batch?.progress ?: 0f, WavyProgressIndicatorDefaults.ProgressAnimationSpec, label = "save batch")
    Crossfade(phase, animationSpec = motionShort(), label = "save copies") { shown ->
        when (shown) {
            SavePhase.Saving -> {
                val ink = LocalContentColor.current
                val track = ink.copy(alpha = 0.24f)
                if ((batch?.doneCount ?: 0) > 0) CircularWavyProgressIndicator(progress = { share },
                    modifier = Modifier.size(32.dp), color = ink, trackColor = track)
                else CircularWavyProgressIndicator(modifier = Modifier.size(32.dp), color = ink, trackColor = track)
            }
            SavePhase.Done -> MuonIcon("check", Modifier.size(22.dp))
            SavePhase.Idle -> MuonIcon("download", Modifier.size(22.dp))
        }
    }
}

// At least half of it inside every clipping parent, such as a list's viewport.
private fun mostlyOnScreen(coordinates: LayoutCoordinates): Boolean =
    coordinates.isAttached && coordinates.boundsInWindow().height * 2 >= coordinates.size.height
