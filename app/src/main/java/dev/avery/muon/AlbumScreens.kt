package dev.avery.muon

import androidx.compose.animation.Crossfade
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.remember
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Its first track's larger picture, which the disk cache keeps. */
internal fun albumArt(pictures: CoverSource?, album: LibraryAlbum): String? = album.tracks.firstOrNull()?.let { pictures?.cover(it) }

/** What the Library's screens show of an album, whether its songs are Tauon's or copies on this device. */
internal data class AlbumFace(val key: String, val title: String, val artist: String, val cover: String?) {
    val seed: Int get() = coverSeed(title, artist)
}

internal fun LibraryAlbum.face(endpoint: ServerEndpoint?) = AlbumFace(key, title, artist, albumArt(endpoint, this))

/**
 * [albums] is null while the library is still being grouped or sorted. [state] is owned by the caller
 * so the position outlives an open album.
 */
@Composable
internal fun AlbumsView(albums: List<LibraryAlbum>?, loading: Boolean, endpoint: ServerEndpoint?,
    state: LazyListState, kind: AlbumKind, order: AlbumOrder, open: (LibraryAlbum) -> Unit) {
    if (albums.isNullOrEmpty()) EmptyMessageList(
        if (loading || albums == null) Empty("Loading albums…") else Empty("No albums yet", "album", ADD_MUSIC))
    else {
        val shown = remember(albums, kind) { albums.filter { kind.lists(it.tracks.size) } }
        if (shown.isEmpty()) EmptyMessageList(Empty(if (kind == AlbumKind.Singles) "No singles yet" else "No album has more than one song yet", "album"))
        // Keyed, so the place kept for one kind's rows is not looked for among another's.
        else key(kind) { AlbumTiles(shown, { it.key }, { it.face(endpoint) }, { it.tracks.size }, state, even = kind == AlbumKind.Albums, byLetter = order == AlbumOrder.Title, open = open) }
    }
}

internal val ALBUM_TILE_INSET = 5.dp

/**
 * Covers in two sizes, the big ones for more [songs] ([mixedRows]), or all in one with [even]. Each row is an ordinary list item, so opening, Back and the kept position
 * work as in any list. [lead] adds exactly [leadItems] items above the tiles, which scroll with them.
 */
@Composable
internal fun <A : Any> AlbumTiles(albums: List<A>, key: (A) -> String, face: (A) -> AlbumFace, songs: (A) -> Int, state: LazyListState,
    even: Boolean = false, byLetter: Boolean = false, leadItems: Int = 0, lead: LazyListScope.() -> Unit = {}, open: (A) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val mixed = albumColumns(maxWidth.value - 2 * ALBUM_TILE_INSET.value, LocalDensity.current.fontScale)
        val columns = if (even) evenColumns(mixed) else mixed
        val rows = remember(albums, columns, even) { mixedRows(albums, columns) { if (even) 0 else songs(it) } }
        val starts = remember(rows) { rowStarts(rows.map { it.items.size }) }
        KeepPlace(state, leadItems, starts, columns)
        // Each tile carries its own padding, so a press lights a box with room around the title; the list's is
        // smaller to match.
        PulledList(state, rows.size, { i -> if (byLetter) sectionLetter(face(rows[i].items.first()).title) else placeIn(starts[i]) }) { modifier -> LazyColumn(modifier.fillMaxSize(), state = state,
            contentPadding = PaddingValues(start = ALBUM_TILE_INSET, end = ALBUM_TILE_INSET, bottom = 8.dp + LocalUnderBars.current)) {
            lead()
            itemsIndexed(rows, key = { _, row -> "albums:" + key(row.items.first()) }, contentType = { _, row -> row.kind }) { i, row ->
                val rowKey = "albums:" + key(row.items.first())
                @Composable
                fun Tile(album: A, modifier: Modifier, big: Boolean = false, lower: Boolean = false) =
                    AlbumTile(face(album), if (big || even) songs(album) else 0, big, modifier) { showWhole(state, rowKey, lower); open(album) }
                val beside = columns - 2
                Row(Modifier.fillMaxWidth().then(arriving(state, leadItems + i))) {
                    if (row.kind == TileRowKind.Plain) {
                        row.items.forEach { Tile(it, Modifier.weight(1f)) }
                        if (row.items.size < columns) Spacer(Modifier.weight((columns - row.items.size).toFloat()))
                    } else {
                        val big = if (row.kind == TileRowKind.BigStart) 0 else beside
                        val small = row.items.filterIndexed { i, _ -> i != big }
                        if (row.kind == TileRowKind.BigStart) Tile(row.items[big], Modifier.weight(2f), big = true)
                        if (beside > 0) Column(Modifier.weight(beside.toFloat())) {
                            Row { small.take(beside).forEach { Tile(it, Modifier.weight(1f)) } }
                            Row { small.drop(beside).forEach { Tile(it, Modifier.weight(1f), lower = true) } }
                        }
                        if (row.kind == TileRowKind.BigEnd) Tile(row.items[big], Modifier.weight(2f), big = true)
                    }
                }
            }
        } }
    }
}

/** [songs] is said when there are any. */
@Composable
private fun AlbumTile(album: AlbumFace, songs: Int, big: Boolean, modifier: Modifier, open: () -> Unit) {
    val type = MaterialTheme.typography
    Column(modifier.then(springyClick("Open album", RoundedCornerShape(if (big) 38.dp else 24.dp), open)).padding(ALBUM_TILE_INSET)) {
        Artwork(album.cover, sharedPicture(albumPictureKey(album.key), if (big) 34.dp else 20.dp)
            .fillMaxWidth().aspectRatio(1f).clip(RoundedCornerShape(if (big) 34.dp else 20.dp)), album.seed, seedTheme = true)
        val words = flightWords(albumPictureKey(album.key))
        Text(albumLabel(album.title), style = if (big) type.titleLarge else type.titleSmall,
            fontWeight = if (big) FontWeight.SemiBold else null, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = words.padding(start = 4.dp, top = 8.dp))
        val artist = artistLabel(displayCredits(album.artist))
        Text(if (songs > 0) "$artist · ${artistSongCount(songs)}" else artist, style = if (big) type.bodyMedium else type.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis,
            modifier = words.padding(start = 4.dp, bottom = 6.dp))
    }
}

@Composable
internal fun AlbumTrackRow(index: Int, count: Int, track: TauonTrack, albumArtist: String,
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
            onLongClickLabel = "More options", onLongClick = actions, onClick = play)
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
 * First brings the row fully into view when part of the opened tile is hidden above the viewport: the cover
 * flies from the whole tile, and Back flies it home to the whole tile. Applied at the next layout, the same
 * one the flight measures from.
 */
private fun showWhole(state: LazyListState, rowKey: String, lower: Boolean) {
    val row = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == rowKey } ?: return
    if (tileHiddenAbove(row.offset + if (lower) row.size / 2 else 0)) state.requestScrollToItem(row.index)
}

/** Wide enough for a three-digit track number in labelLarge. */
private val TRACK_NUMBER_SLOT = 32.dp

/** [offsetY] is from the top of the list's viewport. */
internal fun tileHiddenAbove(offsetY: Int): Boolean = offsetY < 0

internal val PAGE_ACTIONS_PADDING = PaddingValues(horizontal = 20.dp, vertical = 12.dp)

/**
 * [saveKey] names the page for [SaveBatches]: its Download all shows that batch's progress, and says
 * whether it is on screen so the floating pill can stand in for it when it isn't.
 */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun PlayAllButtons(enabled: Boolean, playAll: (shuffle: Boolean) -> Unit,
    saveTracks: List<TauonTrack> = emptyList(), endpoint: ServerEndpoint? = null,
    padding: PaddingValues = PAGE_ACTIONS_PADDING, saveKey: String? = null) {
    val context = LocalContext.current
    val saveable = remember(saveTracks) { saveTracks.filter { it.playable } }
    val canSave = endpoint != null && saveable.isNotEmpty()
    val size = remember(saveable) { downloadEstimate(saveable).takeIf { it > 0 }?.let(::formatBytes) }
    val shapes = ButtonDefaults.shapes(CircleShape, RoundedCornerShape(16.dp))
    val height = Modifier.heightIn(min = 56.dp)
    BoxWithConstraints(Modifier.fillMaxWidth().padding(padding)) {
        // Beside a cover, with the phone sideways, the download's size gives way first, then the word Play.
        val text = LocalDensity.current.fontScale.coerceAtLeast(1f)
        val narrow = maxWidth < 320.dp * text
        val named = maxWidth - 64.dp * (if (canSave) 2 else 1) >= 52.dp + 36.dp * text
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(onClick = { playAll(false) }, enabled = enabled, shapes = shapes, contentPadding = PaddingValues(horizontal = 12.dp),
                modifier = Modifier.weight(1f).then(height).then(if (named) Modifier else Modifier.semantics { contentDescription = "Play" })) {
                MuonIcon("play", Modifier.size(if (named) 20.dp else 24.dp))
                if (named) Text("Play", Modifier.padding(start = 8.dp), style = MaterialTheme.typography.titleMedium, maxLines = 1, softWrap = false)
            }
            FilledTonalButton(onClick = { playAll(true) }, enabled = enabled, shapes = shapes, contentPadding = PaddingValues(0.dp),
                modifier = Modifier.width(if (narrow) 56.dp else 72.dp).then(height).semantics { contentDescription = "Shuffle" }) { MuonIcon("shuffle", Modifier.size(22.dp)) }
            if (canSave) {
                val sized = size != null && !narrow
                val batch = SaveBatches.batch?.takeIf { saveKey != null && it.sourceKey == saveKey }
                val token = remember { Any() }
                DisposableEffect(token) { onDispose { SaveBatches.saveButtonShown(token, null) } }
                FilledTonalButton(onClick = {
                    if (batch?.active == true) OfflineStore.stopSaving(context) else endpoint?.let { OfflineStore.add(context, it, saveable, saveKey) }
                },
                    shapes = shapes, contentPadding = PaddingValues(start = 12.dp, end = if (!sized) 12.dp else 18.dp),
                    modifier = height.onGloballyPositioned { SaveBatches.saveButtonShown(token, saveKey?.takeIf { _ -> mostlyOnScreen(it) }) }
                        .semantics {
                            contentDescription = if (batch?.active == true) "Stop downloading" else if (size == null) "Download all" else "Download all, about $size"
                            if (batch != null && batch.active) stateDescription = "Downloading ${batch.doneCount} of ${batch.totalCount}"
                            else if (batch != null && batch.justFinished) stateDescription = "Downloaded"
                        }) {
                    Box(Modifier.size(32.dp), contentAlignment = Alignment.Center) { SaveCopiesIcon(batch) }
                    if (sized) Text(size.orEmpty(), maxLines = 1, softWrap = false, modifier = Modifier.padding(start = 4.dp).clearAndSetSemantics {})
                }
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
                Box(contentAlignment = Alignment.Center) {
                    if ((batch?.doneCount ?: 0) > 0) CircularWavyProgressIndicator(progress = { share },
                        modifier = Modifier.size(32.dp), color = ink, trackColor = track, waveSpeed = 0.dp)
                    else CircularWavyProgressIndicator(modifier = Modifier.size(32.dp), color = ink, trackColor = track)
                    MuonIcon("close", Modifier.size(20.dp))
                }
            }
            SavePhase.Done -> MuonIcon("check", Modifier.size(22.dp))
            SavePhase.Idle -> MuonIcon("download", Modifier.size(22.dp))
        }
    }
}

// At least half of it inside every clipping parent, such as a list's viewport.
private fun mostlyOnScreen(coordinates: LayoutCoordinates): Boolean =
    coordinates.isAttached && coordinates.boundsInWindow().height * 2 >= coordinates.size.height
