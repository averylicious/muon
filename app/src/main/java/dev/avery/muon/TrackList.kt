package dev.avery.muon

import androidx.compose.animation.togetherWith
import androidx.compose.animation.fadeOut
import androidx.compose.animation.fadeIn
import androidx.compose.animation.AnimatedContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.disabled
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.onLongClick
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

@Composable
internal fun TrackList(tracks: List<TauonTrack>, endpoint: ServerEndpoint?, currentIndex: Int, ready: Boolean,
    playing: () -> Boolean, emptyText: String, loading: Boolean = false, state: LazyListState = rememberLazyListState(),
    sections: ((TauonTrack) -> String)? = null, header: (LazyListScope.() -> Unit)? = null,
    actions: ((TauonTrack) -> Unit)? = null, play: (TauonTrack, Int) -> Unit) {
    if (tracks.isEmpty() && loading) PlaceholderRows()
    else if (tracks.isEmpty()) EmptyMessageList(emptyText)
    else {
        val keys = remember(tracks) { trackKeys(tracks) }
        // Only the real list takes [state]: a moment of loading or emptiness must not clamp a
        // position the caller is keeping.
        val indicator = rememberScrollIndicator(state)
        val grabbable = sections != null
        // Under see-through bars the list runs on behind them; its indicator and letter scroller stop above.
        val under = LocalUnderBars.current
        Box {
            LazyColumn(Modifier.scrollIndicator(indicator, MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.6f),
                width = if (grabbable) SCROLLER_WIDTH else INDICATOR_WIDTH,
                minLength = if (grabbable) SCROLLER_MIN_LENGTH else INDICATOR_MIN_LENGTH, bottomInset = under),
                state = state, contentPadding = PaddingValues(bottom = 12.dp + under)) {
                header?.invoke(this)
                itemsIndexed(tracks, key = { i, _ -> keys[i] }, contentType = { _, _ -> "track" }) { i, t ->
                    val current = i == currentIndex
                    TrackRow(t, endpoint, current, if (current) playing() else false, ready,
                        Modifier.animateItem(placementSpec = motionSpatial()).then(arriving(state, i)), actions = actions?.let { { it(t) } },
                        place = groupPlace(i, tracks.size), beside = besidePlaying(i, currentIndex)) { play(t, i) }
                }
            }
            if (sections != null) Box(Modifier.matchParentSize().padding(bottom = under)) {
                AlphabetScroller(indicator, tracks.size) { i ->
                    tracks.getOrNull(i)?.let(sections).orEmpty()
                }
            }
        }
    }
}

/** With a [place], the song is a row of its list's joined group. [beside] is [besidePlaying]. */
@Composable
internal fun TrackRow(t: TauonTrack, endpoint: ServerEndpoint?, current: Boolean, playing: Boolean, ready: Boolean,
    modifier: Modifier = Modifier, subtitle: String = trackSubtitle(t.artist, t.album, t.playable),
    actions: (() -> Unit)? = null, place: GroupPlace? = null, beside: Int = 0, play: () -> Unit) {
    val look = LocalSongLook.current
    // The current song's pill is the list item's selected shape, so the group shape is the resting one.
    val group = place?.let { groupShape(it, current = false) }
    // The item's own modifier (its placement animation) goes on the outermost layout, the swipe's,
    // and so does the gap above a joined row, so the swipe's action fills only the row itself.
    val outer = if (place == null || place.startsGroup) modifier else modifier.padding(top = GROUP_GAP)
    SwipeToQueue(t, t.playable && ready, outer, shape = if (group != null && current) GroupPill else group ?: LoneRow,
        inset = if (group != null) GROUP_INSET else 12.dp) {
        if (place != null && look != SongLook.Today) LabTrackRow(t, endpoint, look, current, playing, ready, place, beside,
            Modifier.saysTrack(t, subtitle, current, playing, joined = true, ready, actions, play), subtitle, actions, play)
        else ExpressiveTrackRow(t, endpoint, current, playing, ready, Modifier, subtitle, actions, group, play)
    }
}

/**
 * The ⋮ icon, made once for the app: a painter per song row was most of the button's composition while
 * scrolling. Compose shares a vector's rendering and tints at draw, so rows of either colour share it.
 */
internal val LocalMenuIcon = staticCompositionLocalOf<Painter?> { null }

/** Opens the same panel as a long press, so the panel is one tap away as well as one hold. */
@Composable
internal fun SongMenuButton(title: String, artist: String, tint: Color, open: () -> Unit) {
    val who = displayCredits(artist)
    IconButton(onClick = open, colors = IconButtonDefaults.iconButtonColors(contentColor = tint),
        modifier = Modifier.size(48.dp).semantics {
            contentDescription = "More options for ${title.ifBlank { "Untitled" }}" + if (who.isNotBlank()) ", $who" else ""
        }) { Icon(LocalMenuIcon.current ?: painterResource(iconRes("more")), contentDescription = null, Modifier.size(24.dp)) }
}

@Composable
private fun TrackCover(t: TauonTrack, endpoint: ServerEndpoint?, current: Boolean, playing: Boolean) {
    Box(Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)), contentAlignment = Alignment.Center) {
        Artwork(endpoint?.url("/api1/pic/medium/${t.id}"), Modifier.fillMaxSize(), t.coverSeed())
        if (current) {
            Box(Modifier.fillMaxSize().background(Color.Black.copy(alpha = 0.45f)))
            NowPlayingBars(playing, color = Color.White)
        }
    }
}

private val LoneRow = RoundedCornerShape(16.dp)
private val GroupPill = RoundedCornerShape(GROUP_END)

/**
 * The current song is the list item's selected state; a row that cannot play keeps its colours, so the
 * disabled ones follow [current] too. Remembered per theme: every row of a fling asks for them.
 */
@Composable
private fun trackRowColors(joined: Boolean, current: Boolean): ListItemColors {
    val scheme = MaterialTheme.colorScheme
    val base = if (joined) ListItemDefaults.segmentedColors() else ListItemDefaults.colors()
    return remember(base, scheme, joined, current) {
        val rest = if (joined) scheme.surfaceContainerLow else Color.Transparent
        val selectedQuiet = scheme.onSecondaryContainer.copy(alpha = 0.8f)
        val ground = if (current) scheme.secondaryContainer else rest
        val ink = if (current) scheme.onSecondaryContainer else scheme.onSurface
        val quiet = if (current) selectedQuiet else scheme.onSurfaceVariant
        base.copy(containerColor = rest, contentColor = scheme.onSurface,
            supportingContentColor = scheme.onSurfaceVariant, trailingContentColor = scheme.onSurfaceVariant,
            selectedContainerColor = scheme.secondaryContainer, selectedContentColor = scheme.onSecondaryContainer,
            selectedSupportingContentColor = selectedQuiet, selectedTrailingContentColor = selectedQuiet,
            disabledContainerColor = ground, disabledContentColor = ink,
            disabledSupportingContentColor = quiet, disabledTrailingContentColor = quiet,
            disabledLeadingContentColor = ink)
    }
}

// One accessibility node per row: Compose walks every node each frame while an accessibility service
// is on, and the texts and menu button would each be one.
private fun Modifier.saysTrack(t: TauonTrack, subtitle: String, current: Boolean, playing: Boolean, joined: Boolean, ready: Boolean,
    actions: (() -> Unit)?, play: () -> Unit): Modifier = clearAndSetSemantics {
    contentDescription = trackRowLabel(t.title, subtitle, t.durationMs)
    // A joined row also shows "Playing" or "Paused" in words, so it says that too.
    if (current) stateDescription = listOfNotNull("Now playing",
        if (joined) (if (playing) "Playing" else "Paused") else null).joinToString(", ")
    // Not disabled() when the menu stays: a disabled node loses its long click and refuses actions.
    if (t.playable && ready) onClick { play(); true } else if (actions == null) disabled()
    actions?.let { open -> onLongClick("More options") { open(); true } }
}

@Composable
private fun ExpressiveTrackRow(t: TauonTrack, endpoint: ServerEndpoint?, current: Boolean, playing: Boolean,
    ready: Boolean, modifier: Modifier, subtitle: String, actions: (() -> Unit)?, group: Shape?, play: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val quiet = if (current) colors.onSecondaryContainer.copy(alpha = 0.8f) else colors.onSurfaceVariant
    val defaultShapes = ListItemDefaults.shapes()
    val shapes = remember(defaultShapes, group) {
        defaultShapes.copy(shape = group ?: LoneRow, selectedShape = if (group != null) GroupPill else LoneRow)
    }
    val rowColors = trackRowColors(joined = group != null, current = current)
    // Cleared after the inset, so focus outlines the card; the list item's own semantics (its selected
    // radio-button role too) come after this modifier, so they are cleared as well.
    val rowModifier = modifier.fillMaxWidth().padding(horizontal = if (group != null) GROUP_INSET else 12.dp)
        .saysTrack(t, subtitle, current, playing, joined = group != null, ready, actions, play)
    val padding = PaddingValues(start = 12.dp, end = if (actions != null) 0.dp else 12.dp, top = 8.dp, bottom = 8.dp)
    val leading: @Composable () -> Unit = { TrackCover(t, endpoint, current, playing) }
    // An untagged file has nothing to say here, so the line is left out. A joined row that is the
    // current song says "Playing" or "Paused" in words as well as the cover's bars.
    val status = group != null && current
    val supporting: (@Composable () -> Unit)? = if (subtitle.isEmpty() && !status) null else {
        {
            Column {
                if (subtitle.isNotEmpty()) Text(subtitle, maxLines = 1, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
                if (status) AnimatedContent(playing, transitionSpec = { fadeIn(motionMedium()) togetherWith fadeOut(motionShort()) },
                    label = "playing state") { on ->
                    Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                        MuonIcon(if (on) "pause" else "play", Modifier.size(14.dp))
                        Spacer(Modifier.width(4.dp))
                        Text(if (on) "Playing" else "Paused", style = MaterialTheme.typography.bodySmall, fontWeight = FontWeight.Medium)
                    }
                }
            }
        }
    }
    val trailing: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(formatTime(t.durationMs), style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.End,
                maxLines = 1, softWrap = false, modifier = Modifier.widthIn(min = 44.dp))
            actions?.let { SongMenuButton(t.title, t.artist, quiet, it) }
        }
    }
    val title: @Composable () -> Unit = {
        Text(t.title.ifBlank { "Untitled" }, maxLines = 1, overflow = TextOverflow.Ellipsis,
            fontWeight = if (current) FontWeight.SemiBold else FontWeight.Medium)
    }
    // Centred however many lines in both: Material top-aligns a tall row's cover.
    if (group != null) SegmentedListItem(selected = current, onClick = play, shapes = shapes, modifier = rowModifier,
        enabled = t.playable && ready, onLongClick = actions, colors = rowColors,
        contentPadding = padding, leadingContent = leading, supportingContent = supporting, trailingContent = trailing,
        verticalAlignment = Alignment.CenterVertically, content = title)
    else ListItem(selected = current, onClick = play, enabled = t.playable && ready, onLongClick = actions,
        modifier = rowModifier, shapes = shapes, colors = rowColors,
        contentPadding = padding, leadingContent = leading, supportingContent = supporting, trailingContent = trailing,
        verticalAlignment = Alignment.CenterVertically, content = title)
}

// Without these rows the screen reads as an empty library until every playlist has been fetched.
@Composable
private fun PlaceholderRows() {
    val colour = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.12f)
    Column(Modifier.fillMaxWidth().then(quietAtFirst())) {
        repeat(8) { index ->
            Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(horizontal = 24.dp, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(52.dp).clip(RoundedCornerShape(10.dp)).background(colour))
                Column(Modifier.weight(1f).padding(horizontal = 14.dp)) {
                    // Uneven widths so it reads as a list of titles.
                    Box(Modifier.fillMaxWidth(if (index % 3 == 0) 0.7f else 0.5f).height(12.dp)
                        .clip(RoundedCornerShape(6.dp)).background(colour))
                    Spacer(Modifier.height(8.dp))
                    Box(Modifier.fillMaxWidth(if (index % 2 == 0) 0.35f else 0.45f).height(10.dp)
                        .clip(RoundedCornerShape(5.dp)).background(colour))
                }
            }
        }
    }
}

/**
 * Only what the file actually carries: a tag that is missing or blank is left out with its separator,
 * so a file with no tags gives an empty line. A track the server will not stream says so first, and
 * keeps its artist for recognition; its album is left out, because the reason it cannot play is the
 * more useful half of a single line.
 */
internal fun trackSubtitle(artist: String, album: String, playable: Boolean): String =
    listOfNotNull(
        if (playable) null else "Unavailable for direct streaming",
        displayCredits(artist).ifBlank { null },
        if (playable) album.trim().ifBlank { null } else null,
    ).joinToString(" · ")

/** What a screen reader says for a song row: title, then the visible second line, then the length. */
internal fun trackRowLabel(title: String, subtitle: String, durationMs: Long): String =
    listOfNotNull(title.ifBlank { "Untitled" }, subtitle.replace(" · ", ", ").ifBlank { null }, formatTime(durationMs))
        .joinToString(", ")

internal fun formatTime(ms: Long): String = "${ms / 60000}:${(ms / 1000 % 60).toString().padStart(2, '0')}"
