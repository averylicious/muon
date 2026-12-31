package dev.avery.muon

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.ui.zIndex
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.launch

/** [index] is its position in the player's list; [key] outlives that position. */
private class QueueEntry(val index: Int, val item: MediaItem, val key: String = "")

/** [upNext] is in playing order. */
private class QueueSnapshot(val current: QueueEntry?, val upNext: List<QueueEntry>, val shuffle: Boolean = false,
    val repeatAll: Boolean = false, val stamp: QueueActionStamp? = null)

private fun queueSnapshot(player: Player, revision: Int): QueueSnapshot {
    val count = player.mediaItemCount
    val current = player.currentMediaItemIndex
    if (count == 0 || current !in 0 until count) return QueueSnapshot(null, emptyList())
    val timeline = player.currentTimeline
    val shuffle = player.shuffleModeEnabled
    // Repeat is left out on purpose: *Next up* is what follows, once, not the loop back round. That the
    // queue starts over is said below the list instead, so Next working at the end is no surprise.
    val order = upNextOrder(current, count) { i ->
        if (i >= timeline.windowCount) C.INDEX_UNSET else timeline.getNextWindowIndex(i, Player.REPEAT_MODE_OFF, shuffle)
    }
    val items = order.map { player.getMediaItemAt(it) }
    val keys = queueRowKeys(items)
    return QueueSnapshot(QueueEntry(current, player.getMediaItemAt(current)),
        order.indices.map { QueueEntry(order[it], items[it], keys[it]) }, shuffle,
        repeatAll = player.repeatMode == Player.REPEAT_MODE_ALL,
        stamp = QueueActionStamp(revision, timeline, current, shuffle))
}

/**
 * Read from the controller whenever [revision] moves, which happens on every queue, order and mode
 * change, so the list never shows a queue the player no longer has.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun QueueScreen(player: MediaController?, revision: () -> Int, sounding: Boolean, embedded: Boolean = false,
    swipePlaysNext: Boolean = false, places: (TauonTrack) -> List<SongPlace> = { emptyList() }, back: () -> Unit) {
    val rev = revision()
    val snapshot = remember(player, rev) { player?.let { queueSnapshot(it, rev) } ?: QueueSnapshot(null, emptyList()) }
    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    val notices = remember(scope, snackbar) { QueueNotices(scope, snackbar) }
    val dragHandle = painterResource(iconRes("drag-handle"))
    val more = LocalMenuIcon.current ?: painterResource(iconRes("more"))
    val icons = remember(dragHandle, more) { QueueRowIcons(dragHandle, more) }
    val currentPlayer by rememberUpdatedState(player)
    var opened by remember { mutableStateOf<QueueEntry?>(null) }
    val colors = MaterialTheme.colorScheme
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    val editable = player?.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS) == true
    // The first [QUEUE_WINDOW] songs, unless asked for all; a removal pulls the next one into view.
    var showAll by rememberSaveable { mutableStateOf(false) }
    val shown = if (showAll) snapshot.upNext else snapshot.upNext.take(QUEUE_WINDOW)
    // Reordering follows the list, which is the playing order only with shuffle off.
    val reorderable = editable && !snapshot.shuffle
    val listState = rememberLazyListState()
    val trayHeader = LocalTrayHeader.current
    DisposableEffect(trayHeader, listState) {
        trayHeader?.list = listState
        onDispose { trayHeader?.run { if (list === listState) list = null } }
    }
    val density = LocalDensity.current
    // A drag in progress: which row, how far it is from its slot, and the order it has made so far.
    // The player is told once, on release; until then only this local order moves.
    var dragKey by remember { mutableStateOf<String?>(null) }
    var dragOffset by remember { mutableFloatStateOf(0f) }
    var working by remember { mutableStateOf<List<QueueEntry>?>(null) }
    var dragStamp by remember { mutableStateOf<QueueActionStamp?>(null) }
    // A new queue from the player ends any drag that began on the old one.
    LaunchedEffect(snapshot) {
        if (dragStamp != snapshot.stamp) {
            dragKey = null; dragStamp = null; dragOffset = 0f; working = null
        }
    }
    val rows = working ?: shown

    /** Swaps the held row past a neighbour once its centre has crossed the neighbour's centre. */
    fun settleSwaps() {
        val key = dragKey ?: return
        val order = working ?: return
        val visible = listState.layoutInfo.visibleItemsInfo
        val held = visible.firstOrNull { it.key == "next:$key" } ?: return
        val at = order.indexOfFirst { it.key == key }
        val centre = held.offset + dragOffset + held.size / 2f
        val below = order.getOrNull(at + 1)?.let { n -> visible.firstOrNull { it.key == "next:${n.key}" } }
        val above = order.getOrNull(at - 1)?.let { n -> visible.firstOrNull { it.key == "next:${n.key}" } }
        if (dragOffset > 0 && below != null && centre > below.offset + below.size / 2f) {
            working = order.moved(at, at + 1); dragOffset -= below.size
        } else if (dragOffset < 0 && above != null && centre < above.offset + above.size / 2f) {
            working = order.moved(at, at - 1); dragOffset += above.size
        }
    }

    /** Commits a finished drag as one player move, if the queue still matches what was dragged. */
    fun drop() {
        val key = dragKey
        val order = working
        val stamp = dragStamp
        dragKey = null; dragStamp = null; dragOffset = 0f
        if (key == null || order == null) { working = null; return }
        val from = shown.indexOfFirst { it.key == key }
        val to = order.indexOfFirst { it.key == key }
        val move = queueMove(shown.map { it.index }, from, to)
        val p = player
        if (move != null && p != null && !p.shuffleModeEnabled &&
            queueEntryCurrent(p, stamp, revision(), move.first, shown[from].item)) {
            p.moveMediaItem(move.first, move.second)
        }
        working = null
    }

    /** One step up or down, for TalkBack, where dragging is not available. */
    fun step(entry: QueueEntry, by: Int) {
        val p = player ?: return
        val to = entry.index + by
        if (!reorderable || to !in (snapshot.current?.index ?: -1) + 1 until p.mediaItemCount) return
        if (queueEntryCurrent(p, snapshot.stamp, revision(), entry.index, entry.item))
            p.moveMediaItem(entry.index, to)
    }

    // While a row is held near the top or bottom, scroll so it can travel past what is on screen.
    LaunchedEffect(dragKey) {
        if (dragKey == null) return@LaunchedEffect
        val edge = with(density) { 72.dp.toPx() }
        val max = with(density) { 14.dp.toPx() }
        while (dragKey != null) {
            withFrameNanos { }
            val info = listState.layoutInfo
            val held = info.visibleItemsInfo.firstOrNull { it.key == "next:$dragKey" } ?: continue
            val top = held.offset + dragOffset
            val speed = edgeScroll(top, top + held.size, info.viewportStartOffset.toFloat(),
                info.viewportEndOffset.toFloat(), edge, max)
            if (speed != 0f) {
                val moved = listState.scrollBy(speed)
                // The list moved under the finger; keep the row where the finger is.
                dragOffset += moved
                settleSwaps()
            }
        }
    }

    /**
     * Asks the service to remove the song if its position still holds it. Nothing is reported until
     * the service acknowledges; a refusal calls [refused] (a swiped row goes back) and says so.
     */
    fun remove(entry: QueueEntry, refused: () -> Unit = {}) {
        val p = player
        val title = entry.item.mediaMetadata.title ?: "song"
        scope.launch {
            val removal = if (p != null && queueEntryCurrent(p, snapshot.stamp, revision(), entry.index, entry.item))
                QueueRemovalUndo.removeAwait(p, entry.index, entry.item) else null
            if (removal == null) {
                refused()
                notices.show("Couldn't confirm removal. Check the queue.")
                return@launch
            }
            try {
                val result = notices.show("Removed “$title”",
                    actionLabel = if (removal.restorable) "Undo" else null, duration = SnackbarDuration.Short)
                // The service restores the original shuffled slot as well as the playlist index,
                // and acknowledges the mutation before we report success.
                if (result == SnackbarResult.ActionPerformed &&
                    (currentPlayer !== p || !removal.undoAwait())) {
                    notices.show("Couldn't confirm Undo. Check the queue.")
                }
            } finally { removal.close() }
        }
    }

    fun play(entry: QueueEntry) {
        val p = player ?: return
        if (queueEntryCurrent(p, snapshot.stamp, revision(), entry.index, entry.item)) { p.seekToDefaultPosition(entry.index); p.play() }
    }

    /** Moves the song to just after the one playing. Only in the list's own order, where that place is one index. */
    fun playNext(entry: QueueEntry) {
        val p = player ?: return
        val to = (snapshot.current?.index ?: return) + 1
        if (!reorderable || entry.index <= to || !queueEntryCurrent(p, snapshot.stamp, revision(), entry.index, entry.item)) return
        p.moveMediaItem(entry.index, to)
        scope.launch {
            val undo = notices.show("“${entry.item.mediaMetadata.title ?: "Song"}” will play next", actionLabel = "Undo", duration = SnackbarDuration.Short)
            // Anything may have happened to the queue since, so the song goes back only if it is still where this put it.
            if (undo == SnackbarResult.ActionPerformed && currentPlayer === p && !p.shuffleModeEnabled && p.currentMediaItemIndex == to - 1 &&
                entry.index < p.mediaItemCount && p.getMediaItemAt(to) == entry.item) p.moveMediaItem(to, entry.index)
        }
    }

    Scaffold(
        modifier = Modifier.fillMaxSize().then(if (embedded) Modifier else Modifier.nestedScroll(scrollBehavior.nestedScrollConnection)),
        // Embedded in Now Playing (its Up next view), the player's own ground and header stand in.
        containerColor = if (embedded) Color.Transparent else colors.background,
        contentWindowInsets = WindowInsets(0, 0, 0, 0),
        snackbarHost = { SnackbarHost(snackbar) { data -> Snackbar(notices.observeAction(data)) } },
        topBar = {
            if (embedded) return@Scaffold
            val backButton: @Composable () -> Unit = {
                IconButton(onClick = back, shapes = IconButtonDefaults.shapes(), modifier = Modifier.semantics { contentDescription = "Back to Now Playing" }) {
                    MuonIcon("back")
                }
            }
            val barColors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background,
                scrolledContainerColor = colors.surfaceContainer)
            LargeFlexibleTopAppBar(
                title = { QueueTitle() },
                navigationIcon = backButton,
                colors = barColors,
                // The overlay hosting this screen already applied the system bar insets.
                windowInsets = WindowInsets(0, 0, 0, 0),
                scrollBehavior = scrollBehavior,
            )
        },
    ) { padding ->
        LazyColumn(Modifier.fillMaxSize().padding(padding), state = listState,
            contentPadding = PaddingValues(top = if (embedded) PLAYER_VIEW_EDGE else 0.dp, bottom = 24.dp)) {
            if (!embedded) item(key = "now-label", contentType = "label") { SectionLabel("Now playing") }
            if (!embedded) snapshot.current?.let { current ->
                item(key = "now:${current.index}:${current.item.mediaId}", contentType = "now") {
                    NowPlayingQueueRow(current.item, sounding)
                }
            }
            item(key = "next-label", contentType = "label") {
                val length = remember(snapshot) { queueLength(snapshot.upNext.map { it.item.mediaMetadata.durationMs }) }
                Row(Modifier.fillMaxWidth().padding(start = 24.dp, end = 24.dp, top = 20.dp, bottom = 4.dp),
                    verticalAlignment = Alignment.Bottom) {
                    Text("Next up", style = MaterialTheme.typography.titleSmall, color = colors.primary,
                        modifier = Modifier.weight(1f))
                    if (snapshot.upNext.isNotEmpty()) Text(queueSummary(snapshot.upNext.size, length),
                        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant)
                }
                if (editable && snapshot.shuffle && snapshot.upNext.size > 1) Text("Turn off shuffle to reorder",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(start = 24.dp, end = 24.dp, bottom = 8.dp))
            }
            if (snapshot.upNext.isEmpty()) item(key = "empty", contentType = "empty") {
                if (snapshot.repeatAll) EmptyScreen("repeat", "Repeats after this song", Modifier.padding(vertical = 48.dp))
                else EmptyScreen("queue", "End of queue", Modifier.padding(vertical = 48.dp))
            }
            itemsIndexed(rows, key = { _, it -> "next:${it.key}" }, contentType = { _, _ -> "next" }) { position, entry ->
                val state = rememberSwipeToDismissBoxState()
                val held = entry.key == dragKey
                val place = groupPlace(position, rows.size)
                val shape = groupShape(place, current = false)
                val gap = if (place.startsGroup) Modifier else Modifier.padding(top = GROUP_GAP)
                SwipeToDismissBox(
                    state = state,
                    // The held row floats above the others and follows the finger; the rest slide
                    // aside. No swiping while any row is being dragged.
                    modifier = (if (held) Modifier.zIndex(1f).graphicsLayer {
                        // The list item lifts itself, inside its inset (UpNextQueueRow).
                        translationY = dragOffset
                    } else Modifier.animateItem(fadeInSpec = null, placementSpec = motionSpatial(), fadeOutSpec = null)).then(gap),
                    gesturesEnabled = editable && dragKey == null,
                    // A refused removal (the queue changed under the finger) puts the row back.
                    enableDismissFromStartToEnd = !swipePlaysNext || reorderable,
                    onDismiss = { side ->
                        if (swipePlaysNext && side == SwipeToDismissBoxValue.StartToEnd) {
                            scope.launch { state.reset() }
                            playNext(entry)
                        } else remove(entry) { scope.launch { state.reset() } }
                    },
                    backgroundContent = {
                        val toEnd = state.dismissDirection == SwipeToDismissBoxValue.StartToEnd
                        val next = swipePlaysNext && toEnd
                        Box(Modifier.fillMaxSize().padding(horizontal = GROUP_INSET).clip(shape)
                            .background(if (next) colors.primary else colors.errorContainer).padding(horizontal = 24.dp),
                            contentAlignment = if (toEnd) Alignment.CenterStart else Alignment.CenterEnd) {
                            CompositionLocalProvider(LocalContentColor provides if (next) colors.onPrimary else colors.onErrorContainer) {
                                MuonIcon(if (next) "play-next" else "delete")
                            }
                        }
                    },
                ) {
                    // The drag detector outlives this composition (it is keyed on the row), so it reaches
                    // the current list and callbacks through these rather than the ones it began with.
                    val startDrag by rememberUpdatedState {
                        dragKey = entry.key; dragStamp = snapshot.stamp; dragOffset = 0f; working = rows
                    }
                    val dragBy by rememberUpdatedState { dy: Float -> dragOffset += dy; settleSwaps() }
                    val endDrag by rememberUpdatedState { drop() }
                    UpNextQueueRow(entry.item, icons, shape = shape, held = held,
                        play = { play(entry) }, more = { opened = entry },
                        // Swiping and dragging mean nothing to a screen reader; both stay one action away.
                        remove = if (editable) ({ remove(entry) }) else null,
                        playNext = if (reorderable && position > 0) ({ playNext(entry) }) else null,
                        moveUp = if (reorderable && position > 0) ({ step(entry, -1) }) else null,
                        moveDown = if (reorderable && position < snapshot.upNext.size - 1) ({ step(entry, 1) }) else null,
                        handle = if (!reorderable) null else Modifier.pointerInput(entry.key) {
                            detectVerticalDragGestures(
                                onDragStart = { startDrag() },
                                onDragEnd = { endDrag() },
                                // A cancelled drag changes nothing: the rows go back where the player has them.
                                onDragCancel = { dragKey = null; dragStamp = null; dragOffset = 0f; working = null },
                            ) { change, dy ->
                                change.consume()
                                dragBy(dy)
                            }
                        })
                }
            }
            val hidden = snapshot.upNext.size - shown.size
            if (hidden > 0) item(key = "show-all", contentType = "more") {
                TextButton(onClick = { showAll = true }, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.TextButtonContentPadding, modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Text("Show all ${snapshot.upNext.size} songs")
                }
            }
            if (snapshot.repeatAll && snapshot.upNext.isNotEmpty()) item(key = "repeat", contentType = "repeat") {
                Text("Repeats after the last song",
                    style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(horizontal = 24.dp, vertical = 12.dp))
            }
        }
    }
    opened?.let { entry ->
        val meta = entry.item.mediaMetadata
        val at = snapshot.upNext.indexOfFirst { it.key == entry.key }
        val actions = listOfNotNull(
            MenuAction("play", "Play", meta.durationMs?.takeIf { it > 0 }?.let(::formatTime), leads = true) { play(entry) },
            if (reorderable && at > 0) MenuAction("play-next", "Play next") { playNext(entry) } else null,
            MenuAction("delete", "Remove from queue") { remove(entry) })
        val track = remember(entry) { meta.extras?.getByteArray(SONG_EXTRA)?.let(::decodeSong) }
        SongSheet(meta.title?.toString().orEmpty(), meta.artist?.toString().orEmpty(), meta.artworkUri?.toString(), entry.item.coverSeed(),
            remember { MenuRise() }, dismiss = { opened = null }, actions, places = track?.let(places).orEmpty())
    }
}

@Composable
private fun QueueTitle() {
    val collapsed = inCollapsedBarSlot()
    Text("Queue", maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = if (collapsed) MaterialTheme.typography.barTitle else MaterialTheme.typography.screenTitle)
}

@Composable
private fun SectionLabel(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 24.dp, end = 24.dp, top = 8.dp, bottom = 4.dp))
}

// One painter each for the whole list, as [LocalMenuIcon] explains.
private class QueueRowIcons(val dragHandle: Painter, val more: Painter)

@Composable
private fun NowPlayingQueueRow(item: MediaItem, sounding: Boolean) {
    val colors = MaterialTheme.colorScheme
    val meta = item.mediaMetadata
    Row(Modifier.fillMaxWidth().background(colors.background)
        .padding(horizontal = GROUP_INSET).clip(RoundedCornerShape(GROUP_END)).background(colors.secondaryContainer)
        .heightIn(min = 64.dp).padding(horizontal = 12.dp, vertical = 8.dp)
        .semantics(mergeDescendants = true) { stateDescription = "Now playing" },
        verticalAlignment = Alignment.CenterVertically) {
        QueueCover(meta.artworkUri?.toString(), item.coverSeed(), playing = true, sounding = sounding)
        Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
            Text(meta.title?.toString().orEmpty().ifBlank { "Untitled" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = colors.onSecondaryContainer, fontWeight = FontWeight.SemiBold)
            val artist = meta.artist?.toString().orEmpty()
            if (artist.isNotBlank()) Text(artist, style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
        QueueDuration(meta.durationMs, colors.onSurfaceVariant)
    }
}

/**
 * Material's dragged state (lift, shadow and corners) follows drag interactions on the row's source.
 * They follow [held], not the handle's gesture, so a drag the queue ends for any reason drops the row too.
 */
@Composable
private fun UpNextQueueRow(item: MediaItem, icons: QueueRowIcons, shape: Shape, held: Boolean, play: () -> Unit, more: () -> Unit,
    remove: (() -> Unit)?, playNext: (() -> Unit)?, moveUp: (() -> Unit)?, moveDown: (() -> Unit)?, handle: Modifier?) {
    val colors = MaterialTheme.colorScheme
    val meta = item.mediaMetadata
    val title = meta.title?.toString().orEmpty().ifBlank { "Untitled" }
    val source = remember { MutableInteractionSource() }
    LaunchedEffect(held) {
        if (!held) return@LaunchedEffect
        val start = DragInteraction.Start()
        source.emit(start)
        try { awaitCancellation() } finally { source.tryEmit(DragInteraction.Stop(start)) }
    }
    val defaultShapes = ListItemDefaults.shapes()
    val shapes = remember(defaultShapes, shape) { defaultShapes.copy(shape = shape) }
    val defaultColors = ListItemDefaults.segmentedColors()
    // A held row keeps the group's ground: only its lift and corners change.
    val rowColors = remember(defaultColors, colors) {
        defaultColors.copy(containerColor = colors.surfaceContainerLow, contentColor = colors.onSurface,
            leadingContentColor = colors.onSurfaceVariant, supportingContentColor = colors.onSurfaceVariant,
            trailingContentColor = colors.onSurfaceVariant,
            draggedContainerColor = colors.surfaceContainerLow, draggedContentColor = colors.onSurface,
            draggedLeadingContentColor = colors.onSurfaceVariant, draggedSupportingContentColor = colors.onSurfaceVariant,
            draggedTrailingContentColor = colors.onSurfaceVariant)
    }
    val artist = meta.artist?.toString().orEmpty()
    SegmentedListItem(onClick = play, shapes = shapes, colors = rowColors, interactionSource = source,
        modifier = Modifier.fillMaxWidth().padding(horizontal = GROUP_INSET).semantics {
            onClick(label = "Play") { play(); true }
            customActions = listOfNotNull(
                moveUp?.let { CustomAccessibilityAction("Move up") { it(); true } },
                moveDown?.let { CustomAccessibilityAction("Move down") { it(); true } },
                playNext?.let { CustomAccessibilityAction("Play next") { it(); true } },
                remove?.let { CustomAccessibilityAction("Remove from queue") { it(); true } },
            )
        },
        contentPadding = PaddingValues(start = if (handle != null) 4.dp else 12.dp, end = if (remove != null) 0.dp else 12.dp,
            top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        leadingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                // Only the handle starts a drag, so the row still scrolls and swipes.
                if (handle != null) Box(handle.padding(end = 6.dp).size(40.dp), contentAlignment = Alignment.Center) {
                    Icon(icons.dragHandle, contentDescription = null, Modifier.size(24.dp))
                }
                QueueCover(meta.artworkUri?.toString(), item.coverSeed(), playing = false, sounding = false)
            }
        },
        supportingContent = if (artist.isBlank()) null else {
            { Text(artist, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis) }
        },
        trailingContent = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                QueueDuration(meta.durationMs, LocalContentColor.current)
                if (remove != null) IconButton(onClick = more, modifier = Modifier.size(48.dp).semantics {
                    contentDescription = "More options for $title"
                }) { Icon(icons.more, contentDescription = null, Modifier.size(24.dp)) }
            }
        },
    ) {
        Text(title, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
    }
}

/** Up next in little room: a tap plays, and changing the queue is left to Now Playing. */
@Composable
internal fun UpNextList(player: MediaController?, revision: () -> Int, modifier: Modifier = Modifier) {
    val rev = revision()
    val snapshot = remember(player, rev) { player?.let { queueSnapshot(it, rev) } ?: QueueSnapshot(null, emptyList()) }
    val colors = MaterialTheme.colorScheme
    val ground = if (colors.background.luminance() < 0.5f) colors.secondaryContainer.copy(alpha = 0.6f) else colors.surface.copy(alpha = 0.8f)
    val rows = snapshot.upNext.take(QUEUE_WINDOW)
    LazyColumn(modifier, contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = PLAYER_VIEW_EDGE), verticalArrangement = Arrangement.spacedBy(GROUP_GAP)) {
        if (rows.isEmpty()) item(key = "empty") {
            Text(if (snapshot.repeatAll) "Repeats after this song" else "End of queue", color = colors.onSurfaceVariant, modifier = Modifier.padding(4.dp))
        }
        itemsIndexed(rows, key = { _, entry -> entry.key }) { i, entry ->
            val meta = entry.item.mediaMetadata
            Surface(onClick = {
                if (player != null && queueEntryCurrent(player, snapshot.stamp, revision(), entry.index, entry.item)) { player.seekToDefaultPosition(entry.index); player.play() }
            }, shape = groupShape(groupPlace(i, rows.size), current = false), color = ground, contentColor = colors.onSurface, modifier = Modifier.animateItem(motionMedium(), motionSpatial(), motionShort())) {
                Row(Modifier.fillMaxWidth().heightIn(min = 52.dp).padding(start = 6.dp, end = 10.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    QueueCover(meta.artworkUri?.toString(), entry.item.coverSeed(), playing = false, sounding = false, side = 40.dp)
                    Column(Modifier.weight(1f)) {
                        Text(meta.title?.toString().orEmpty().ifBlank { "Untitled" }, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(meta.artist?.toString().orEmpty(), style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueCover(artwork: String?, seed: Int, playing: Boolean, sounding: Boolean, side: Dp = 52.dp) {
    Box(Modifier.size(side).clip(RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
        Artwork(artwork, Modifier.fillMaxSize(), seed)
        if (playing) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)))
            NowPlayingBars(sounding, color = Color.White)
        }
    }
}

/** For display only; unknown lengths are left blank. */
@Composable
private fun QueueDuration(durationMs: Long?, color: Color) {
    durationMs?.takeIf { it > 0 }?.let {
        Text(formatTime(it), style = MaterialTheme.typography.labelSmall, color = color,
            textAlign = TextAlign.End, maxLines = 1, softWrap = false, modifier = Modifier.widthIn(min = 44.dp))
    }
}
