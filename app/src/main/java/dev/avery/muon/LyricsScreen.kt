package dev.avery.muon

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.AnimationState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.animateTo
import androidx.compose.animation.core.tween
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.layout
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.drawText
import androidx.compose.ui.unit.offset
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import kotlin.math.roundToInt
import android.os.SystemClock
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.draw.BlurredEdgeTreatment
import androidx.compose.ui.draw.blur
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.Density
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.media3.common.MediaItem
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.withContext

/** Below this much room for the words, a large header is taking space the song needs. */
private const val LYRICS_MINIMUM_BODY = 200f

private val ROOMY_LYRICS = 260.dp

/** How tall the expanded header may be, or `null` when the window cannot afford one. */
internal fun lyricsHeaderHeight(windowHeight: Float, fontScale: Float): Float? =
    largeBarHeight(windowHeight, fontScale, LYRICS_MINIMUM_BODY)

/**
 * Keyed on the ID and queued song labels: Tauon can reuse a live ID while the queue still holds
 * an older item. Changed labels start fresh words, scroll and header state; identical duplicate
 * songs keep their place. Labels are a display revision, not proof of the server's audio identity.
 */
@Composable
internal fun LyricsScreen(item: MediaItem?, embedded: Boolean = false, position: () -> Long = { 0L },
    playing: Boolean = false, seek: (Long) -> Unit = {}, look: OpenLyrics = openLyrics(LyricsLook.Blur), back: () -> Unit) {
    key(item?.mediaId, item?.mediaMetadata?.title?.toString(),
        item?.mediaMetadata?.artist?.toString(), item?.mediaMetadata?.albumTitle?.toString()) {
        Lyrics(item, embedded, position, playing, seek, look, back)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun Lyrics(item: MediaItem?, embedded: Boolean, position: () -> Long, playing: Boolean, seek: (Long) -> Unit,
    look: OpenLyrics, back: () -> Unit) {
    var lyrics by remember { mutableStateOf("Loading lyrics…") }
    var missing by remember { mutableStateOf<NoLyrics?>(null) }
    var failure by remember { mutableStateOf<LiveLyricsView.Error?>(null) }
    // Real text rather than a placeholder, which is set smaller and carries no credit.
    var found by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    val flight = LocalLyricFlight.current
    var synced by remember { mutableStateOf(flight?.lines) }
    var carried by remember { mutableStateOf(synced != null) }
    var credit by remember { mutableStateOf<LyricsCredit?>(null) }
    var loaded by remember { mutableStateOf(false) }
    val prefs = rememberLyricsPreferences()
    val context = LocalContext.current
    LaunchedEffect(attempt, prefs.online) {
        missing = null; failure = null; found = false; loaded = false
        // Lines that came with the view stay while the same ones load.
        if (carried) carried = false else { synced = null; credit = null }
        if (item == null) { lyrics = "Play a song to view lyrics"; return@LaunchedEffect }
        if (isSavedHandle(item.mediaId)) {
            when (val view = savedSongLyrics(context, item, prefs.online)) {
                is SavedLyricsView.Synced -> { synced = view.lines; credit = LyricsCredit(view.source) }
                is SavedLyricsView.Plain -> { lyrics = view.text; credit = LyricsCredit(LyricsSource.Tauon); found = true }
                is SavedLyricsView.Missing -> missing = view.why
            }
            return@LaunchedEffect
        }
        lyrics = "Loading lyrics…"
        when (val view = liveSongLyrics(context, item, prefs.online)) {
            is LiveLyricsView.Synced -> { synced = view.lines; credit = view.credit; loaded = true }
            is LiveLyricsView.Plain -> { lyrics = view.text; credit = view.credit; found = true; loaded = true }
            is LiveLyricsView.Missing -> { missing = view.why; loaded = true }
            is LiveLyricsView.Error -> failure = view
        }
    }
    // The one place synced lyrics are offered: no dialog, and gone for good once closed or used.
    val offersSynced = loaded && !prefs.online && !prefs.hintDismissed
    val hint: @Composable () -> Unit = { SyncedLyricsHint(turnOn = { prefs.chooseOnline(true) }, close = prefs::dismissHint) }
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    val colors = MaterialTheme.colorScheme
    val backButton: @Composable () -> Unit = {
        IconButton(onClick = back, shapes = IconButtonDefaults.shapes(),
            modifier = Modifier.semantics { contentDescription = "Back to Now Playing" }) {
            MuonIcon("back")
        }
    }
    // The overlay hosting this screen already applied the system bar insets, so neither bar
    // below adds its own.
    // Scrolled, the bar takes Material's container colour, so lyrics pass under a surface instead of
    // vanishing behind the title's bare text.
    val barColors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background,
        scrolledContainerColor = colors.surfaceContainer)
    BoxWithConstraints(Modifier.fillMaxSize()) {
        // Embedded in Now Playing (its Lyrics view), the player's own header names the song.
        // Under the soft edge ([softEdges]), so the first line is sharp.
        val top = if (embedded) maxOf(PLAYER_VIEW_EDGE, maxHeight * SOFT_EDGE_BLUR_FRACTION) else 0.dp
        val header = if (embedded) null else lyricsHeaderHeight(maxHeight.value, LocalDensity.current.fontScale)
        Column(Modifier.fillMaxSize()
            .then(if (header != null) Modifier.nestedScroll(scrollBehavior.nestedScrollConnection) else Modifier)) {
            if (header != null) LargeTopAppBar(
                title = { SongTitle(item) },
                navigationIcon = backButton,
                colors = barColors,
                expandedHeight = header.dp,
                windowInsets = WindowInsets(0, 0, 0, 0),
                scrollBehavior = scrollBehavior,
            ) else if (!embedded) TopAppBar(
                // Too short a window for a large title and a useful amount of song.
                title = { SongTitle(item) },
                navigationIcon = backButton,
                colors = barColors,
                windowInsets = WindowInsets(0, 0, 0, 0),
            )
            val lines = synced
            if (lines != null) SyncedLines(lines, credit, position, playing, seek, look, top = top, height = this@BoxWithConstraints.maxHeight)
            else if (missing != null || failure != null) Column(Modifier.fillMaxSize().padding(horizontal = 16.dp).padding(top = top)) {
                if (offersSynced) hint()
                val tight = this@BoxWithConstraints.maxHeight < ROOMY_LYRICS
                Box(Modifier.fillMaxWidth().weight(1f).verticalScroll(rememberScrollState()), contentAlignment = Alignment.Center) {
                    missing?.let { EmptyScreen(it.icon, it.label, tight = tight) }
                    failure?.let { EmptyScreen(if (it.source == LyricsSource.Lrclib) "globe-off" else "desktop-off", it.text, tight = tight, action = "Retry") { attempt++ } }
                }
            }
            // On the bar title's 16 dp keyline, so the words line up under the song's name.
            else Column(Modifier.verticalScroll(rememberScrollState())
                .padding(horizontal = 16.dp).padding(top = top, bottom = 32.dp),
                verticalArrangement = Arrangement.spacedBy(20.dp)) {
                if (offersSynced) hint()
                if (found) SourceLine(credit)
                if (!found) Text(lyrics, style = MaterialTheme.typography.bodyLarge, color = colors.onSurfaceVariant)
                // Selectable, so a line can be copied out.
                else SelectionContainer {
                    Text(lyrics, style = MaterialTheme.typography.titleLarge,
                        lineHeight = MaterialTheme.typography.headlineMedium.lineHeight)
                }
            }
        }
    }
}

// Not asked of Tauon by track number, which may now name another song, nor of LRCLIB ([savedLyricsView]).
private suspend fun savedSongLyrics(context: android.content.Context, item: MediaItem, online: Boolean): SavedLyricsView =
    savedLyricsView(cached = {
        try { if (online) songSyncedLyrics(context, item, network = false) else null }
        catch (e: CancellationException) { throw e } catch (e: Exception) { null }
    }, stored = { withContext(Dispatchers.IO) { runCatching { OfflineStore.savedLyrics(item.mediaId) }.getOrNull() } })

private suspend fun liveSongLyrics(context: android.content.Context, item: MediaItem, online: Boolean): LiveLyricsView =
    resolveLiveLyrics(online = online, lrclib = { songSyncedLyrics(context, item, network = true) }, tauon = {
        val id = item.mediaId.substringAfterLast('/').toLong()
        TauonApi(ServerEndpoint.parse(item.mediaId.substringBeforeLast('/'))).lyrics(id)
    })

/** [item]'s timed lyrics, from wherever the Lyrics view would take them; null while loading and for a song with none. */
@Composable
internal fun rememberSyncedLines(item: MediaItem?): List<LyricLine>? {
    val prefs = rememberLyricsPreferences()
    val context = LocalContext.current
    val meta = item?.mediaMetadata
    // Keyed, so not even the first frame of a new song has the last one's lines.
    return key(item?.mediaId, meta?.title?.toString(), meta?.artist?.toString(), prefs.online) {
        produceState<List<LyricLine>?>(null) {
            value = when {
                item == null -> null
                isSavedHandle(item.mediaId) -> (savedSongLyrics(context, item, prefs.online) as? SavedLyricsView.Synced)?.lines
                else -> (liveSongLyrics(context, item, prefs.online) as? LiveLyricsView.Synced)?.lines
            }
        }.value
    }
}

/** The index in [lines] of the one being sung, or -1 before the first. */
@Composable
internal fun rememberCurrentLine(lines: List<LyricLine>, position: () -> Long, playing: Boolean): State<Int> {
    val clock = rememberLyricsClock(position, playing)
    // Paused, the exact position, so a tapped line is the one shown rather than its successor.
    val lead = if (playing) SYNCED_LYRICS_LEAD_MS else 0L
    return remember(lines, lead) { derivedStateOf { currentLine(lines, clock.longValue, lead) } }
}

private suspend fun songSyncedLyrics(context: android.content.Context, item: MediaItem, network: Boolean): SyncedLookup? {
    val meta = item.mediaMetadata
    return syncedLyrics(SyncedLyricsCache(context), if (network) Lrclib.forApp(context) else null,
        meta.title?.toString().orEmpty(), meta.artist?.toString().orEmpty(), meta.albumTitle?.toString().orEmpty(),
        ((meta.durationMs ?: 0L) / 1000).toInt())
}

/** After a scroll by hand, the lines stop following the song for this long, so a reader is not pulled away. */
private const val FOLLOW_PAUSE_MS = 4_000L

/** Item 0 is the credit line, so a lyric's item is one past its index. */
private const val CREDIT_ITEMS = 1

private const val LYRICS_TICK_MS = 50L

/**
 * [position] extrapolated every [LYRICS_TICK_MS] while [playing], as the player's own reading comes only
 * every [POSITION_TICK_MS]. Each reading restarts the ticks, which stop at [LYRICS_EXTRAPOLATION_CAP_MS]
 * until the next, so nothing runs once readings stop.
 */
@Composable
private fun rememberLyricsClock(position: () -> Long, playing: Boolean): LongState {
    val clock = remember { mutableLongStateOf(Snapshot.withoutReadObservation(position)) }
    LaunchedEffect(playing) {
        snapshotFlow(position).collectLatest { reading ->
            val readAt = SystemClock.uptimeMillis()
            while (true) {
                val time = SystemClock.uptimeMillis()
                val next = interpolatedPositionMs(reading, readAt, time, playing)
                clock.longValue = if (playing) steadyPositionMs(clock.longValue, next) else next
                if (!playing || time - readAt >= LYRICS_EXTRAPOLATION_CAP_MS) break
                delay(LYRICS_TICK_MS)
            }
        }
    }
    return clock
}

private const val LYRIC_LOOK_MILLIS = 500
private const val SPREAD_LINES = 5
private val LyricSpread = 30.dp

// A last line has no next one to say how long it is sung.
private const val LAST_LINE_MS = 5_000L

// The lines above change size on the way. animateScrollToItem aims at where the item was when it set off, so it
// goes too far and snaps back at the end; this places the item itself each frame, whatever they do.
private suspend fun LazyListState.glideToItem(item: Int, scrollOffset: Int) {
    val from = layoutInfo.visibleItemsInfo.firstOrNull { it.index == item }?.offset ?: return animateScrollToItem(item, scrollOffset)
    AnimationState(from.toFloat()).animateTo(-scrollOffset.toFloat(), tween(LYRIC_LOOK_MILLIS, easing = PageBackEasing)) {
        // Only a finger scrolls meanwhile, and asking for a place would end that.
        if (isScrollInProgress) cancelAnimation() else requestScrollToItem(item, -value.roundToInt())
    }
}

@Composable
private fun SyncedLines(lines: List<LyricLine>, credit: LyricsCredit?, position: () -> Long, playing: Boolean, seek: (Long) -> Unit,
    look: OpenLyrics, top: Dp, height: Dp) {
    val clock = rememberLyricsClock(position, playing)
    // Paused, the exact position, so a tapped line is the one shown rather than its successor.
    val lead = if (playing) SYNCED_LYRICS_LEAD_MS else 0L
    val now by remember(lines, lead) { derivedStateOf { currentLine(lines, clock.longValue, lead) } }
    fun above(view: Int) = -(view * if (look.centred) 0.36f else 0.2f).roundToInt()
    // Starts on the line being sung, rather than scrolling to it from the top of the song.
    val start = with(LocalDensity.current) { above(height.roundToPx()) }
    val list = rememberLazyListState(if (now < 0) 0 else now + CREDIT_ITEMS, if (now < 0) 0 else start)
    val flight = LocalLyricFlight.current
    var heldUntil by remember { mutableLongStateOf(0L) }
    LaunchedEffect(list) {
        list.interactionSource.interactions.collect { if (it is DragInteraction.Start) heldUntil = SystemClock.uptimeMillis() + FOLLOW_PAUSE_MS }
    }
    LaunchedEffect(now, look.centred) {
        if (now >= 0 && SystemClock.uptimeMillis() >= heldUntil) {
            list.glideToItem(now + CREDIT_ITEMS, above(list.layoutInfo.viewportSize.height))
        }
    }
    val colors = MaterialTheme.colorScheme
    val style = openLyricStyle(look)
    // The others close in on the line being sung as the view opens.
    fun Density.gather(distance: Int): Float = if (distance == 0) 0f else (flight?.openShift(now) ?: 0f) +
        distance.coerceIn(-SPREAD_LINES, SPREAD_LINES) * LyricSpread.toPx() * (1f - (flight?.way() ?: 1f))
    LazyColumn(Modifier.fillMaxSize(), state = list, contentPadding = PaddingValues(top = top, bottom = 320.dp)) {
        item(key = "credit", contentType = "credit") {
            SourceLine(credit, Modifier.graphicsLayer { translationY = gather(-1 - now.coerceAtLeast(0)) }.padding(start = 16.dp, end = 16.dp, bottom = 12.dp))
        }
        itemsIndexed(lines, key = { i, _ -> i }, contentType = { _, _ -> "line" }) { i, line ->
            // Before the first line starts, none is set apart, so none is hidden either.
            val distance = if (now < 0) 0 else i - now
            val sung = distance == 0 && now >= 0
            val spec = tween<Float>(LYRIC_LOOK_MILLIS, easing = PageBackEasing)
            val size by animateFloatAsState(look.scale(distance), spec, label = "line size")
            val flat by animateFloatAsState(look.flatten(distance), spec, label = "line tilt")
            val alpha by animateFloatAsState(look.alpha(distance), spec, label = "line fade")
            val ink by animateColorAsState(if (sung) colors.primary else colors.onSurface, tween(LYRIC_LOOK_MILLIS), label = "line ink")
            val blur = if (Expressive.blur) look.blurDp(distance) else 0f
            var rows by remember { mutableStateOf<TextLayoutResult?>(null) }
            val sings = sung && look.sings
            Text(line.text.ifBlank { "♪" }, style = style, color = if (sings) colors.primary.copy(alpha = 0.32f) else ink,
                onTextLayout = { rows = it },
                modifier = Modifier.fillMaxWidth().clickable(onClickLabel = "Play from here") { seek(line.atMs) }
                    .padding(horizontal = 16.dp, vertical = 8.dp)
                    .layout { measurable, constraints ->
                        val text = measurable.measure(constraints)
                        layout(text.width, (text.height * size * flat).roundToInt()) {
                            text.placeWithLayer(0, 0) {
                                transformOrigin = TransformOrigin(0f, 0f)
                                scaleX = size; scaleY = size * flat
                                this.alpha = if (sung && flight?.carries(i) == true) 0f else alpha
                                translationY = gather(distance)
                                compositingStrategy = if (sings) CompositingStrategy.Auto else CompositingStrategy.ModulateAlpha
                            }
                        }
                    }
                    .then(flight?.inOpen(i) ?: Modifier)
                    .cachedBlur(blur.dp)
                    .drawWithContent {
                        drawContent()
                        val laid = rows
                        if (!sings || laid == null) return@drawWithContent
                        val end = lines.getOrNull(i + 1)?.atMs ?: (line.atMs + LAST_LINE_MS)
                        val progress = (clock.longValue + lead - line.atMs).toFloat() / (end - line.atMs).coerceAtLeast(1)
                        val widths = List(laid.lineCount) { laid.getLineRight(it) - laid.getLineLeft(it) }
                        for (row in 0 until laid.lineCount) {
                            val left = laid.getLineLeft(row)
                            clipRect(left, laid.getLineTop(row), left + widths[row] * sungShare(progress, widths, row), laid.getLineBottom(row)) {
                                drawText(laid, colors.primary)
                            }
                        }
                    })
        }
    }
}

/** Padding around a cached blur layer so an unbounded Gaussian tail (3 sigma) is not clipped. */
internal fun blurBleedPx(radiusPx: Float): Int = if (radiusPx <= 0f) 0 else ceil(radiusPx * 3f).toInt()

// Caches the blurred result in an outer offscreen layer so moving backdrops do not re-run BlurEffect every frame.
private fun Modifier.cachedBlur(radius: Dp): Modifier = if (radius <= 0.dp) this else this
    .layout { measurable, constraints ->
        val pad = blurBleedPx(radius.toPx())
        val layer = measurable.measure(constraints.offset(pad * 2, pad * 2))
        layout((layer.width - pad * 2).coerceAtLeast(0), (layer.height - pad * 2).coerceAtLeast(0)) {
            layer.place(-pad, -pad)
        }
    }
    .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
    .layout { measurable, constraints ->
        val pad = blurBleedPx(radius.toPx())
        val content = measurable.measure(constraints.offset(-pad * 2, -pad * 2))
        layout(content.width + pad * 2, content.height + pad * 2) {
            content.place(pad, pad)
        }
    }
    .blur(radius, BlurredEdgeTreatment.Unbounded)

// Keeps its height without a [credit], so nothing moves once the source of lines that came with the view is known.
@Composable
private fun SourceLine(credit: LyricsCredit?, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    Row(modifier.heightIn(min = 20.dp).clearAndSetSemantics { if (credit != null) contentDescription = "Lyrics from ${credit.label}" },
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(7.dp)) {
        if (credit != null) CompositionLocalProvider(LocalContentColor provides colors.primary) {
            MuonIcon(credit.source.icon, Modifier.size(18.dp))
            Text(credit.label, style = MaterialTheme.typography.labelLarge)
        }
    }
}

@Composable
private fun SyncedLyricsHint(turnOn: () -> Unit, close: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = RoundedCornerShape(20.dp), color = colors.secondaryContainer.copy(alpha = 0.9f), modifier = Modifier.fillMaxWidth()) {
        Row(Modifier.padding(start = 16.dp, end = 4.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text("Lyrics aren't synced", style = MaterialTheme.typography.titleSmall, color = colors.onSecondaryContainer)
                Text("Sends title, artist, album, and length to LRCLIB", style = MaterialTheme.typography.bodySmall, color = colors.onSecondaryContainer)
            }
            Button(onClick = turnOn, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.ContentPadding) { Text("Turn on") }
            IconButton(onClick = close, shapes = IconButtonDefaults.shapes(), modifier = Modifier.semantics { contentDescription = "Close" }) { MuonIcon("close") }
        }
    }
}

@Composable
private fun SongTitle(item: MediaItem?) {
    val collapsed = inCollapsedBarSlot()
    val title = item?.mediaMetadata?.title?.toString().orEmpty().ifBlank { "Lyrics" }
    val artist = item?.mediaMetadata?.artist?.toString().orEmpty()
    Column {
        Text(title, maxLines = if (collapsed) 1 else 2, overflow = TextOverflow.Ellipsis,
            style = if (collapsed) MaterialTheme.typography.barTitle
                else MaterialTheme.typography.screenTitle)
        if (artist.isNotBlank()) Text(artist, maxLines = 1, overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = if (collapsed) MaterialTheme.typography.labelLarge
                else MaterialTheme.typography.titleMedium)
    }
}
