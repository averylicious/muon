package dev.avery.muon

import android.os.PowerManager
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlin.math.ceil

/** A playlist's page in the Library: a wall of its covers, drifting while [awake], then its name, Play and its songs. */
@Composable
internal fun PlaylistPage(playlist: TauonPlaylist, tracks: List<TauonTrack>, endpoint: ServerEndpoint?, currentIndex: Int,
    playing: () -> Boolean, ready: Boolean, loading: Boolean, awake: () -> Boolean, saveKey: String, actions: (TauonTrack) -> Unit,
    back: () -> Unit, playAll: (shuffle: Boolean) -> Unit, play: (TauonTrack, Int) -> Unit) {
    val songs: @Composable (LazyListState, header: (LazyListScope.() -> Unit)?) -> Unit = { state, header ->
        TrackList(tracks, endpoint, currentIndex, ready, playing, state = state, barAbove = if (header == null) 0.dp else PAGE_BAR_HEIGHT, header = header, actions = actions, loading = loading,
            empty = Empty("This playlist is empty", "music", "Add songs in Tauon, then refresh your library"), play = play)
    }
    val state = rememberLazyListState()
    if (tracks.isEmpty()) {
        Column {
            PlaylistBar(playlist.name, playlist.count, back = back)
            songs(state, null)
        }
        return
    }
    val playable = ready && remember(tracks) { tracks.any { it.playable } }
    val summary = remember(tracks) { albumSummary(tracks) }
    val covers = remember(tracks, endpoint) { playlistCoverTracks(tracks, WALL_COVERS).map { endpoint?.cover(it) } }
    val colors = MaterialTheme.colorScheme
    FlightFaceOf(FlightFace(playlist.name, MaterialTheme.typography.displayLarge, artistSongCount(playlist.count), colors, PLAYLIST_TILE_CORNER) { _, modifier ->
        CoverMosaic(covers.filterNotNull(), modifier)
    })
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val sideways = sidewaysLayout(maxWidth.value, maxHeight.value)
        val above = LocalAbovePage.current
        val wall = if (sideways) maxHeight * 0.5f + above else 330.dp
        val nameTop = (wall - above - 58.dp).coerceAtLeast(56.dp)
        // Behind the list rather than in it, as the list is cut off below the status bar.
        CoverWall(covers, { state.firstVisibleItemIndex == 0 && awake() }, Modifier.offset {
            val header = state.layoutInfo.visibleItemsInfo.firstOrNull { it.key == "header" }
            IntOffset(0, (header?.offset ?: -wall.roundToPx()) - above.roundToPx())
        }.fillMaxWidth().height(wall))
        StatusBarGround()
        songs(state) {
            item(key = "header", contentType = "header") {
                Row(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = nameTop, bottom = 4.dp), verticalAlignment = Alignment.Bottom) {
                    Column(Modifier.weight(1f)) {
                        Text(playlist.name, style = if (sideways) MaterialTheme.typography.displaySmall else MaterialTheme.typography.displayLarge,
                            fontWeight = FontWeight.Bold, maxLines = if (sideways) 1 else 3, overflow = TextOverflow.Ellipsis,
                            modifier = flightTitle().semantics { heading() })
                        Text(summary, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.padding(top = 6.dp))
                    }
                    if (sideways) Box(Modifier.weight(1.2f)) { PlayAllButtons(playable, playAll, tracks, endpoint, PaddingValues(start = 20.dp), saveKey) }
                }
            }
            if (!sideways) item(key = "actions", contentType = "actions") { PlayAllButtons(playable, playAll, tracks, endpoint, saveKey = saveKey) }
        }
        PageBar(state, nameTop - PAGE_BAR_HEIGHT, playlist.name, playable, "Back to playlists", back) { playAll(false) }
    }
}

private const val WALL_COVERS = 12
private val WALL_TILE = 112.dp
private val WALL_STEP = WALL_TILE + 10.dp
private const val WALL_TILT = 9f
// The sine of WALL_TILT, rounded up: how much higher the wall gets for each step to the side.
private const val WALL_RISE = 0.157f
// In dp a second; a negative one drifts the other way.
private val WALL_PACE = floatArrayOf(-16f, 12.6f, -14.6f, 11.5f)

/** Which of [covers] each place of a row shows, for at least [places]. The row repeats, so its last never matches its first, nor does a row start as the one above. */
internal fun wallRow(covers: Int, places: Int, row: Int): List<Int> {
    if (covers <= 0) return emptyList()
    val length = if (covers > 1 && places % covers == 1) places + 1 else places
    val next = if (length % covers == 0) covers / 2 else length
    return List(length) { (row * next + it) % covers }
}

@Composable
private fun CoverWall(covers: List<String?>, moving: () -> Boolean, modifier: Modifier) {
    val drift = wallDrift(moving)
    val ground = MaterialTheme.colorScheme.background
    // One way round in every language: a picture, not a list.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        BoxWithConstraints(modifier.clipToBounds().clearAndSetSemantics {}) {
            val across = maxWidth * 1.385f
            val rise = across * WALL_RISE
            val places = ceil(across / WALL_STEP).toInt() + 1
            val rows = ceil((maxHeight * 0.8f + rise) / WALL_STEP).toInt()
            Column(Modifier.wrapContentSize(Alignment.TopStart, unbounded = true)
                .offset(x = (maxWidth - across) / 2, y = -(rise / 2 + 8.dp)).width(across)
                .graphicsLayer { rotationZ = -WALL_TILT }, verticalArrangement = Arrangement.spacedBy(WALL_STEP - WALL_TILE)) {
                repeat(rows) { row ->
                    val shown = remember(covers.size, places, row) { wallRow(covers.size, places, row) }
                    Row(Modifier.wrapContentWidth(Alignment.Start, unbounded = true).graphicsLayer {
                        val length = shown.size * WALL_STEP.toPx()
                        translationX = (drift.floatValue * WALL_PACE[row % WALL_PACE.size].dp.toPx()).mod(length) - length
                    }, horizontalArrangement = Arrangement.spacedBy(WALL_STEP - WALL_TILE)) {
                        repeat(2) { shown.forEach { Artwork(covers[it], Modifier.size(WALL_TILE).clip(RoundedCornerShape(26.dp)), it) } }
                    }
                }
            }
            Spacer(Modifier.fillMaxSize().background(Brush.verticalGradient(0.34f to ground.copy(alpha = 0f), 0.88f to ground)))
        }
    }
}

// Seconds drifted, for reading while drawing. Eases to a stop when not moving, and then asks for no frames.
@Composable
private fun wallDrift(moving: () -> Boolean): FloatState {
    val context = LocalContext.current
    val drift = remember { mutableFloatStateOf(0f) }
    val wish by rememberUpdatedState(moving)
    LaunchedEffect(context) {
        if (!systemAnimationsOn(context)) return@LaunchedEffect
        val power = context.getSystemService(PowerManager::class.java)
        fun wanted() = wish() && power?.isPowerSaveMode != true
        while (true) {
            snapshotFlow { wish() }.first { it }
            var pace = 0f
            var last = withFrameNanos { it }
            while (wanted() || pace > 0.01f) {
                val now = withFrameNanos { it }
                // Slow enough that half a fast screen's frames do.
                if (now - last < HEADER_FRAME_NANOS) continue
                val seconds = ((now - last) / 1e9f).coerceAtMost(0.05f)
                last = now
                pace += ((if (wanted()) 1f else 0f) - pace) * (seconds * 3f).coerceAtMost(1f)
                drift.floatValue += seconds * pace
            }
            // On battery saver the wish alone would start this again at once.
            if (wish()) snapshotFlow { wish() }.first { !it }
        }
    }
    return drift
}
