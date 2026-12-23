package dev.avery.muon

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private val GroupOuterCorner = 20.dp

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(model: LibraryModel, appearance: AppearanceSettings, openSaved: () -> Unit = {}, offlineNote: OfflineNote? = null,
    disconnect: () -> Unit) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(rememberTopAppBarState())
    // Survives rotation and process death: a half-answered destructive question should not vanish.
    var confirmDisconnect by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var confirmClearPlayed by rememberSaveable { mutableStateOf(false) }
    var showLicenses by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    // Flattening every playlist is O(library). Do it when the library changes, never while scrolling.
    val trackCount = remember(model.playlists, model.tracksByPlaylist) { model.allTracks.size }
    // The expanded title is 36sp, so its bar has to grow with the user's font scale or it clips.
    val fontScale = LocalDensity.current.fontScale.coerceIn(1f, 2f)
    val colors = MaterialTheme.colorScheme
    // The installed APK's own flag, not a build setting, so the banner cannot disagree with the app.
    val debuggable = remember(context) { (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 }
    Column(Modifier.fillMaxSize().nestedScroll(scrollBehavior.nestedScrollConnection)) {
        LargeFlexibleTopAppBar(
            title = { CollapsingTitle("Settings") },
            subtitle = { Text(appVersion(context), maxLines = 1, overflow = TextOverflow.Ellipsis) },
            colors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background,
                scrolledContainerColor = colors.background),
            expandedHeight = TopAppBarDefaults.LargeFlexibleAppBarWithSubtitleExpandedHeight * fontScale,
            // The scaffold already applied the status bar inset to this content.
            windowInsets = WindowInsets(0, 0, 0, 0),
            scrollBehavior = scrollBehavior,
        )
        Column(Modifier.verticalScroll(rememberScrollState())
            .padding(horizontal = 16.dp).padding(bottom = 24.dp + LocalUnderBars.current),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // A failed refresh keeps the previous library on screen; this says why it is stale.
            if (offlineNote != null) OfflineNoteRow(offlineNote)
            else model.error?.let { ErrorCard(it, "Retry", modifier = Modifier) { model.connect() } }
            if (debuggable) DiagnosticBuildBanner()

            GroupLabel("Connection")
            SettingsGroup {
                SettingsRow(index = 0, count = 3, headline = "Tauon desktop", supporting = model.address.removePrefix("http://"),
                    leading = rowIcon("desktop"), trailing = { ConnectedBadge(model.offline) })
                SettingsRow(index = 1, count = 3, headline = "Refresh library",
                    supporting = if (model.busy) model.progress.ifBlank { "Refreshing…" }
                        else if (model.offline) model.progress
                        else "$trackCount ${if (trackCount == 1) "song" else "songs"}",
                    enabled = !model.busy, leading = rowIcon("refresh"),
                    onClick = { model.connect() })
                SettingsRow(index = 2, count = 3, headline = "Disconnect",
                    supporting = "Stops playback and forgets this server",
                    headlineColor = colors.error, leading = rowIcon("close"),
                    onClick = { confirmDisconnect = true })
            }

            GroupLabel("Playback")
            PlaybackGroup()

            GroupLabel("Lyrics")
            LyricsGroup()

            GroupLabel("Storage")
            StorageGroup(openSaved, clearPlayed = { confirmClearPlayed = true }) { confirmClear = true }

            GroupLabel("Appearance")
            AppearanceGroup(appearance)

            GroupLabel("About")
            SettingsGroup {
                SettingsRow(index = 0, count = 1, headline = "Open-source licenses", leading = rowIcon("info"),
                    trailing = { MuonIcon("forward") }, onClick = { showLicenses = true })
            }

            PrivacyNote()
        }
    }
    if (confirmClear) AlertDialog(onDismissRequest = { confirmClear = false },
        title = { Text("Clear all downloads?") },
        text = { Text("Deletes every download on this device. Your Tauon library isn't changed.") },
        confirmButton = { TextButton(onClick = { confirmClear = false; OfflineStore.removeAll(context) }) { Text("Clear") } },
        dismissButton = { TextButton(onClick = { confirmClear = false }) { Text("Cancel") } })
    if (confirmClearPlayed) AlertDialog(onDismissRequest = { confirmClearPlayed = false },
        title = { Text("Clear played-song cache?") },
        text = { Text("Deletes ${formatBytes(PlayedCacheState.used)} of songs cached while listening. Your Tauon library isn't changed.") },
        confirmButton = { TextButton(onClick = { confirmClearPlayed = false; OfflineStore.clearPlayed(context) }) { Text("Clear") } },
        dismissButton = { TextButton(onClick = { confirmClearPlayed = false }) { Text("Cancel") } })
    if (showLicenses) LicensesSheet { showLicenses = false }
    if (confirmDisconnect) DisconnectDialog(model.address, dismiss = { confirmDisconnect = false }) {
        confirmDisconnect = false
        disconnect()
    }
}

/** Downloads are kept across disconnecting, since offline is exactly when they are wanted. */
@Composable
private fun StorageGroup(openSaved: () -> Unit, clearPlayed: () -> Unit, clear: () -> Unit) {
    val context = LocalContext.current
    val availability by OfflineStore.availability.collectAsState()
    if(availability!=StorageAvailability.Ready || OfflineStore.current()==null) {
        SettingsGroup { SettingsRow(index = 0, count = 1,headline="Saved storage",
            supporting=if(availability==StorageAvailability.Failed)
                "Couldn't open saved copies. Files are safe; restart Muon to retry."
            else "Opening saved copies…") }
        return
    }
    val colors = MaterialTheme.colorScheme
    val songs = DownloadMarks.done
    val used = PlayedCacheState.used
    val limit = PlayedCacheState.limit
    val full = cacheFull(used, limit)
    // Read once per visit; it changes slowly.
    val free = remember { runCatching { android.os.StatFs(context.filesDir.path).availableBytes }.getOrDefault(0L) }
    // Offered only while the card found when the store opened is still there; with no card at all, the
    // row is simply not there.
    val store = remember { OfflineStore.get(context) }
    val card = remember(store) { store.cardFolder?.takeIf { OfflineStore.cardAvailable() } }
    var onCard by remember { mutableStateOf(OfflineStore.storeOnCard()) }
    // That card gone, or the card chosen with none found: unavailable, not empty. The row stays so the
    // choice can be turned off.
    val cardUnavailable = card == null && (store.card != null || onCard)
    val rows = if (card != null || cardUnavailable) 5 else 4
    // Free space where new downloads go: the card's when they go there.
    val cardFreeSpace = remember(card) { card?.let { runCatching { android.os.StatFs(it.path).availableBytes }.getOrNull() } }
    StorageBar(if (DownloadMarks.bytesKnown && DownloadMarks.countsKnown && DownloadMarks.summary == DownloadSummaryStatus.Ready) DownloadMarks.bytes else 0L, used, if (onCard && cardFreeSpace != null) cardFreeSpace else free)
    SettingsGroup {
        SettingsRow(index = 0, count = rows, headline = "On this device",
            supporting = if (DownloadMarks.summary == DownloadSummaryStatus.Loading) "Loading totals…"
                else if (DownloadMarks.summary == DownloadSummaryStatus.Unavailable || !DownloadMarks.countsKnown) "Totals unavailable"
                else if (songs == 0L) "No downloads yet"
                else "$songs ${if (songs == 1L) "download" else "downloads"} · ${if (DownloadMarks.bytesKnown) formatBytes(DownloadMarks.bytes) else "Size unavailable"}",
            leading = rowIcon("phone"),
            trailing = {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    if (DownloadMarks.countsKnown && songs > 0) TextButton(onClick = clear) { Text("Clear") }
                    MuonIcon("forward")
                }
            },
            onClick = openSaved)
        // Full is not a fault: the oldest songs make room.
        SettingsRow(index = 1, count = rows, headline = "Played-song cache", leading = rowIcon("history"),
            supporting = (if (used == 0L) "Empty" else "${formatBytes(used)} of ${formatBytes(limit)}") +
                if (full) " · full, oldest removed" else "",
            trailing = { if (used > 0) TextButton(onClick = clearPlayed) { Text("Clear") } },
            below = { CacheMeter(used, limit) })
        ChoiceRow(index = 2, count = rows, headline = "Cache limit",
            headlineColor = if (full) colors.primary else colors.onSurface,
            options = CACHE_LIMITS, chosen = limit, label = ::formatBytes) { OfflineStore.setCacheLimit(context, it) }
        SettingsRow(index = 3, count = rows, headline = "Download quality", supporting = "Opus · 84 kbps",
            leading = rowIcon("download"))
        if (card != null) {
            val cardName = remember(card) { cardDescription(context, card) }
            val cardFree = remember(card) { runCatching { android.os.StatFs(card.path).availableBytes }.getOrDefault(0L) }
            SettingsRow(index = 4, count = rows, headline = "Store on SD card", leading = rowIcon("sd-card"),
                supporting = "$cardName · ${formatBytes(cardFree)} free",
                trailing = { Switch(checked = onCard, onCheckedChange = null) },
                toggled = onCard, onToggle = { onCard = it; OfflineStore.setStoreOnCard(context, it) })
        } else if (cardUnavailable) {
            SettingsRow(index = 4, count = rows, headline = "Store on SD card", leading = rowIcon("sd-card"),
                supporting = "Card unavailable · its downloads are hidden",
                trailing = { Switch(checked = onCard, onCheckedChange = null) },
                toggled = onCard, onToggle = { onCard = it; OfflineStore.setStoreOnCard(context, it) })
        }
    }
    if (card != null) Text(if (onCard) "New downloads go to the SD card."
        else "New downloads go to this phone.",
        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp))
    else if (cardUnavailable) Text(if (onCard) "Insert the SD card or turn this off to download to this phone."
            else "New downloads go to this phone; SD card copies are hidden.",
        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp))
    Text("Played songs cache as Opus for offline playback. Downloads stay until deleted.",
        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp))
}

private fun rowIcon(kind: String): @Composable () -> Unit = { MuonIcon(kind) }

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun CacheMeter(used: Long, limit: Long) {
    val share by animateFloatAsState(if (limit > 0) (used.toFloat() / limit).coerceIn(0f, 1f) else 0f, motionSpatial(), label = "cache share")
    // Still: the wave shows the fill, and nothing in Settings moves on its own.
    LinearWavyProgressIndicator(progress = { share }, waveSpeed = 0.dp,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 4.dp).clearAndSetSemantics {})
}

@Composable
private fun StorageBar(downloads: Long, cache: Long, free: Long) {
    val colors = MaterialTheme.colorScheme
    val total = (downloads + cache + free).coerceAtLeast(1)
    Surface(shape = RoundedCornerShape(GroupOuterCorner), color = colors.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 16.dp)) {
            Row(verticalAlignment = Alignment.Bottom) {
                Text("Muon uses ${formatBytes(downloads + cache)}", style = MaterialTheme.typography.titleMedium,
                    modifier = Modifier.weight(1f))
                Text("${formatBytes(free)} free", style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            }
            Row(Modifier.padding(vertical = 12.dp).fillMaxWidth().height(10.dp).clip(RoundedCornerShape(5.dp))
                .background(colors.surfaceVariant)) {
                // Anything stored shows at least as a sliver: a few megabytes of a phone's gigabytes would
                // otherwise draw nothing, and the bar would read as empty.
                val downloadShare = storageShare(downloads, total)
                val cacheShare = storageShare(cache, total)
                if (downloadShare > 0f) Box(Modifier.fillMaxHeight().weight(downloadShare).background(colors.primary))
                if (cacheShare > 0f) Box(Modifier.fillMaxHeight().weight(cacheShare).background(colors.primary.copy(alpha = 0.45f)))
                val rest = 1f - downloadShare - cacheShare
                if (rest > 0f) Spacer(Modifier.weight(rest))
            }
            Row(horizontalArrangement = Arrangement.spacedBy(16.dp), verticalAlignment = Alignment.CenterVertically) {
                Legend(colors.primary, "Downloads")
                Legend(colors.primary.copy(alpha = 0.45f), "Played-song cache")
                Legend(colors.surfaceVariant, "Free", outlined = true)
            }
        }
    }
}

@Composable
private fun Legend(color: Color, label: String, outlined: Boolean = false) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        // Free matches its card's own colour, so it is drawn with an outline to be seen at all.
        Box(Modifier.size(10.dp).clip(RoundedCornerShape(5.dp)).background(color)
            .then(if (outlined) Modifier.border(1.dp, MaterialTheme.colorScheme.outline, RoundedCornerShape(5.dp)) else Modifier))
        Text(label, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.padding(start = 6.dp))
    }
}

@Composable
private fun DiagnosticBuildBanner() {
    // A temporary debuggable test build (docs/ci.md). Error colours make it hard to miss, and the
    // words say what it is, so the warning never depends on colour; TalkBack reads it as one item.
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.errorContainer, contentColor = colors.onErrorContainer, shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Diagnostic build — debugging enabled", style = MaterialTheme.typography.titleMedium)
            Text("Temporary debug build; performance isn't representative. Use Canary or Stable for everyday listening.", style = MaterialTheme.typography.bodyMedium)
        }
    }
}

@Composable
internal fun CollapsingTitle(text: String) {
    val collapsed = inCollapsedBarSlot()
    Text(text, maxLines = 1, overflow = TextOverflow.Ellipsis,
        style = if (collapsed) MaterialTheme.typography.barTitle else MaterialTheme.typography.screenTitle)
}

@Composable
private fun GroupLabel(text: String) {
    Text(text, style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary,
        modifier = Modifier.padding(start = 16.dp, top = 8.dp).semantics { heading() })
}

@Composable
private fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) =
    Column(verticalArrangement = Arrangement.spacedBy(2.dp), content = content)

/**
 * One row, number [index] of the [count] in its group. The whole row is the target, so any control
 * it carries is passive: [onClick] acts on the row, a row with [toggled] is a switch that calls
 * [onToggle] with its new value, and a row with [selected] is a radio choice.
 */
@Composable
private fun SettingsRow(index: Int, count: Int, headline: String, supporting: String? = null,
    enabled: Boolean = true, headlineColor: Color = Color.Unspecified,
    trailing: @Composable (() -> Unit)? = null, leading: @Composable (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    toggled: Boolean? = null, onToggle: ((Boolean) -> Unit)? = null, selected: Boolean? = null,
    below: (@Composable () -> Unit)? = null) {
    val colors = MaterialTheme.colorScheme
    val faded = colors.onSurface.copy(alpha = 0.38f)
    val headlineText: @Composable () -> Unit = { Text(headline, color = if (!enabled) faded else headlineColor) }
    // [below] goes under the supporting line, such as the cache's meter.
    val supportingText: (@Composable () -> Unit)? = if (supporting == null && below == null) null else {
        {
            Column {
                supporting?.let { Text(it, color = if (!enabled) faded else Color.Unspecified) }
                below?.invoke()
            }
        }
    }
    ExpressiveSettingsRow(index, count, enabled, headlineText, supportingText, trailing, leading,
        onClick, toggled, onToggle, selected)
}

@Composable
private fun ExpressiveSettingsRow(index: Int, count: Int, enabled: Boolean,
    headline: @Composable () -> Unit, supporting: (@Composable () -> Unit)?,
    trailing: @Composable (() -> Unit)?, leading: @Composable (() -> Unit)?,
    onClick: (() -> Unit)?, toggled: Boolean?, onToggle: ((Boolean) -> Unit)?, selected: Boolean?) {
    val shapes = ListItemDefaults.segmentedShapes(index, count)
    val ground = MaterialTheme.colorScheme.surfaceContainerHigh
    // A disabled row keeps its ground, or it would come apart from its group: Material's segmented
    // default for it is the page's surface.
    val rowColors = ListItemDefaults.segmentedColors(containerColor = ground, disabledContainerColor = ground)
    val wide = Modifier.fillMaxWidth()
    // Centred however many lines the row has: Material top-aligns a tall row's icon and trailing control.
    val centred = Alignment.CenterVertically
    when {
        // A switch keeps its switch semantics: the plain click overload adds none of its own, where
        // the checked overload would announce a checkbox.
        toggled != null && onToggle != null -> SegmentedListItem(onClick = { onToggle(!toggled) }, shapes = shapes,
            modifier = wide.semantics { role = Role.Switch; toggleableState = ToggleableState(toggled) },
            enabled = enabled, leadingContent = leading, trailingContent = trailing,
            supportingContent = supporting, colors = rowColors, verticalAlignment = centred, content = headline)
        selected != null && onClick != null -> SegmentedListItem(selected = selected, onClick = onClick,
            shapes = shapes, modifier = wide, enabled = enabled, leadingContent = leading, trailingContent = trailing,
            supportingContent = supporting, colors = rowColors, verticalAlignment = centred, content = headline)
        onClick != null -> SegmentedListItem(onClick = onClick, shapes = shapes, modifier = wide, enabled = enabled,
            leadingContent = leading, trailingContent = trailing, supportingContent = supporting,
            colors = rowColors, verticalAlignment = centred, content = headline)
        else -> SegmentedListItem(shapes = shapes, modifier = wide, enabled = enabled, leadingContent = leading,
            trailingContent = trailing, supportingContent = supporting, colors = rowColors, verticalAlignment = centred, content = headline)
    }
}

@Composable
private fun <T> ChoiceRow(index: Int, count: Int, headline: String, supporting: String? = null, options: List<T>, chosen: T,
    label: (T) -> String, headlineColor: Color = MaterialTheme.colorScheme.onSurface,
    enabled: (T) -> Boolean = { true }, choose: (T) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = ListItemDefaults.segmentedShapes(index, count).shape,
        color = colors.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp)) {
            Text(headline, style = MaterialTheme.typography.bodyLarge, color = headlineColor)
            supporting?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant) }
            Row(Modifier.fillMaxWidth().padding(top = 12.dp).selectableGroup(),
                horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
                options.forEachIndexed { i, option ->
                    ToggleButton(checked = option == chosen, onCheckedChange = { choose(option) }, enabled = enabled(option),
                        shapes = when (i) {
                            0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                            options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                            else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                        },
                        contentPadding = PaddingValues(horizontal = 8.dp),
                        modifier = Modifier.weight(1f).semantics { role = Role.RadioButton }) {
                        Text(label(option), maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

/**
 * [change] follows the finger, so what it sizes can be watched changing; [done] runs once the finger
 * lifts, which is when a value is worth storing.
 */
@Composable
private fun SliderRow(index: Int, count: Int, headline: String, supporting: String, value: Float,
    range: ClosedFloatingPointRange<Float>, steps: Int, change: (Float) -> Unit, done: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = ListItemDefaults.segmentedShapes(index, count).shape,
        color = colors.surfaceContainerHigh, modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 4.dp)) {
            Text(headline, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
            Text(supporting, style = MaterialTheme.typography.bodyMedium, color = colors.onSurfaceVariant)
            Slider(value = value, onValueChange = change, valueRange = range, steps = steps,
                onValueChangeFinished = done, modifier = Modifier.semantics { contentDescription = headline })
        }
    }
}

@Composable
private fun ConnectedBadge(offline: Boolean = false) {
    // Offline is not an error: the downloads still play.
    Surface(color = if (offline) MaterialTheme.colorScheme.surfaceVariant else MaterialTheme.colorScheme.secondaryContainer,
        contentColor = if (offline) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSecondaryContainer,
        shape = RoundedCornerShape(50)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            // A mark as well as a word, never colour alone.
            Box(Modifier.size(7.dp).background(LocalContentColor.current, CircleShape))
            Spacer(Modifier.width(6.dp))
            Text(if (offline) "Offline" else "Connected", style = MaterialTheme.typography.labelLarge)
        }
    }
}

/** Off until chosen, and saying exactly what is sent and where. */
@Composable
private fun LyricsGroup() {
    val prefs = rememberLyricsPreferences()
    SettingsGroup {
        SettingsRow(index = 0, count = 1, headline = "Find synced lyrics online", leading = rowIcon("lyrics"),
            supporting = "Sends title, artist, album, and length to LRCLIB (lrclib.net); falls back to Tauon",
            trailing = { Switch(checked = prefs.online, onCheckedChange = null) },
            toggled = prefs.online, onToggle = { prefs.chooseOnline(it) })
    }
}

/** Off until chosen: it turns most songs down to meet the quieter ones. */
@Composable
private fun PlaybackGroup() {
    val loudness = rememberReplayGainSettings()
    val data = PlaybackLoudness.current
    // An already-on preference can always be switched off, even before any tags are available.
    val canToggle = loudness.enabled || data.usable
    val explanation = when (data.source) {
        LoudnessSource.Checking -> if (data.mediaId == null) "Play a song to check loudness" else "Checking loudness…"
        LoudnessSource.Missing -> "No ReplayGain tags"
        LoudnessSource.Estimated -> "Estimated from other songs"
        LoudnessSource.Tagged -> "Using ReplayGain tags"
    }
    val rows = if (loudness.enabled) 2 else 1
    SettingsGroup {
        SettingsRow(index = 0, count = rows, headline = "Even out volume",
            supporting = explanation, enabled = canToggle, leading = rowIcon("loudness"),
            trailing = { Switch(checked = loudness.enabled, enabled = canToggle, onCheckedChange = null) },
            toggled = loudness.enabled, onToggle = { loudness.choose(it) })
        if (loudness.enabled) ChoiceRow(index = 1, count = rows, headline = "Loudness",
            options = LoudnessTarget.entries, chosen = loudness.target, label = ::loudnessTargetLabel) { loudness.chooseTarget(it) }
    }
}

private enum class LiquidStart(val label: String, val glass: LiquidGlass) {
    Clear("Clear", LiquidGlass.Clear), Soft("Soft", LiquidGlass.Soft), Deep("Deep", LiquidGlass.Deep)
}

@Composable
private fun LiquidRows(appearance: AppearanceSettings, first: Int, rows: Int) {
    val glass = appearance.liquid
    @Composable
    fun dial(row: Int, headline: String, shown: String, value: Float, range: ClosedFloatingPointRange<Float>, next: (Float) -> LiquidGlass) =
        SliderRow(index = first + row, count = rows, headline = headline, supporting = shown, value = value, range = range, steps = 0,
            change = { appearance.previewLiquid(next(it)) }, done = { appearance.changeLiquid(appearance.liquid) })
    ChoiceRow(index = first, count = rows, headline = "Start from", options = LiquidStart.entries,
        chosen = LiquidStart.entries.firstOrNull { it.glass == glass }, label = { it?.label.orEmpty() }) { start -> start?.let { appearance.changeLiquid(it.glass) } }
    dial(1, "Bend", "${glass.bendDp.roundToInt()} dp", glass.bendDp, LIQUID_BEND_DP) { glass.copy(bendDp = it) }
    dial(2, "Glass blur", "${glass.blurDp.roundToInt()} dp", glass.blurDp, LIQUID_BLUR_DP) { glass.copy(blurDp = it) }
    dial(3, "Tint", "${(glass.tint * 100).roundToInt()}%", glass.tint, LIQUID_TINT) { glass.copy(tint = it) }
    dial(4, "Shine", "${(glass.shine * 100).roundToInt()}%", glass.shine, LIQUID_SHINE) { glass.copy(shine = it) }
}

@Composable
private fun BarLookRows(appearance: AppearanceSettings, first: Int, rows: Int) {
    val look = appearance.barLook
    @Composable
    fun dial(row: Int, headline: String, shown: String, value: Float, range: ClosedFloatingPointRange<Float>, stops: Int, next: (Float) -> BarLook) =
        SliderRow(index = first + row, count = rows, headline = headline, supporting = shown, value = value, range = range, steps = stops,
            change = { appearance.previewBarLook(next(it)) }, done = { appearance.changeBarLook(appearance.barLook) })
    fun span(dp: IntRange) = dp.first.toFloat()..dp.last.toFloat()
    dial(0, "Corners", if (look.round == 1f) "Full" else "${(look.round * 100).roundToInt()}%", look.round, 0f..1f, 0) { look.copy(round = it) }
    dial(1, "Distance from edge", "${look.edgeDp} dp", look.edgeDp.toFloat(), span(BAR_EDGE_DP),
        (BAR_EDGE_DP.last - BAR_EDGE_DP.first) / BAR_EDGE_STEP_DP - 1) { look.copy(edgeDp = it.roundToInt()) }
    ChoiceRow(index = first + 2, count = rows, headline = "Bars", options = listOf(false, true), chosen = look.joined,
        label = { if (it) "Joined" else "Separate" }) { appearance.changeBarLook(look.copy(joined = it)) }
    dial(3, "Gap", if (look.joined) "${look.gapDp} dp while tucked" else "${look.gapDp} dp", look.gapDp.toFloat(), span(BAR_GAP_DP), 0) { look.copy(gapDp = it.roundToInt()) }
    ChoiceRow(index = first + 4, count = rows, headline = "Tab labels", options = TabLabels.entries, chosen = look.labels,
        label = { it.label }) { appearance.changeBarLook(look.copy(labels = it)) }
    SettingsRow(index = first + 5, count = rows, headline = "Slide between tabs", leading = rowIcon("motion"),
        supporting = "Drag along the tabs to switch",
        trailing = { Switch(checked = look.slide, onCheckedChange = null) },
        toggled = look.slide, onToggle = { appearance.changeBarLook(look.copy(slide = it)) })
    dial(6, "Bounce", if (look.bounce == 0f) "Off" else "${(look.bounce * 100).roundToInt()}%", look.bounce, 0f..1f, 0) { look.copy(bounce = it) }
}

@Composable
private fun AppearanceGroup(appearance: AppearanceSettings) {
    val sdk = Build.VERSION.SDK_INT
    val dynamicAvailable = dynamicColorAvailable(sdk)
    // Show what will actually render: a device without dynamic colour cannot honour Material You.
    val shown = effectivePalette(appearance.palette, dynamicAvailable)
    // Compose applies blur from Android 12; older phones keep the cover backdrop alone.
    val blurAvailable = sdk >= Build.VERSION_CODES.S
    val frosted = frostedAvailable(Expressive.blur, sdk)
    val floating = appearance.navBar == NavBarStyle.Floating
    // Offered only where it does something: Frosted bars on Android 17 QPR2.
    val liquidOffered = liquidAvailable(appearance.navBar, backdropOnThisPhone)
    val surface = effectiveBarSurface(appearance.barSurface, Expressive.blur, sdk, liquidOffered)
    val systemBlurOffered = backdropOnThisPhone && surface == BarSurface.Frosted
    val liquid = surface == BarSurface.Liquid
    val rows = PaletteChoice.entries.size + (if (floating) 16 else 6) + (if (systemBlurOffered) 1 else 0) + (if (liquid) 5 else 0)
    SettingsGroup {
        PaletteChoice.entries.forEachIndexed { index, choice ->
            val enabled = choice != PaletteChoice.MaterialYou || dynamicAvailable
            SettingsRow(index = index, count = rows,
                headline = paletteLabel(choice), supporting = paletteDescription(choice), enabled = enabled,
                leading = rowIcon(if (choice == PaletteChoice.MaterialYou) "palette" else "music"),
                // A radio mark, not a tint, so the choice is readable without relying on colour.
                trailing = { RadioButton(selected = shown == choice, onClick = null, enabled = enabled) },
                selected = shown == choice, onClick = { appearance.choose(choice) })
        }
        val after = PaletteChoice.entries.size
        // Blur and Bar surface move down while Floating's own rows show under Navigation bar.
        val below = after + if (floating) 13 else 3
        ChoiceRow(index = after, count = rows, headline = "Theme",
            options = ThemeChoice.entries, chosen = appearance.theme, label = ::themeChoiceLabel) { appearance.chooseTheme(it) }
        SettingsRow(index = after + 1, count = rows,
            headline = "Pure black", supporting = "True black in dark mode", leading = rowIcon("contrast"),
            trailing = { Switch(checked = appearance.amoled, onCheckedChange = null) },
            toggled = appearance.amoled, onToggle = {
                appearance.chooseAmoled(it)
            })
        ChoiceRow(index = after + 2, count = rows, headline = "Navigation bar",
            options = NavBarStyle.entries, chosen = appearance.navBar, label = ::navBarStyleLabel) { appearance.chooseNavBar(it) }
        if (floating) {
            val widthSteps = ((1f - FLOAT_WIDTH_MIN) / FLOAT_WIDTH_STEP).roundToInt() - 1
            SliderRow(index = after + 3, count = rows, headline = "Bar width",
                supporting = "${(appearance.floatWidth * 100).roundToInt()}%",
                value = appearance.floatWidth, range = FLOAT_WIDTH_MIN..1f, steps = widthSteps,
                change = { appearance.previewFloatWidth(it) }, done = { appearance.saveFloatSize() })
            val heightSteps = (FLOAT_TAB_HEIGHT_MAX_DP - FLOAT_TAB_HEIGHT_MIN_DP) / FLOAT_TAB_HEIGHT_STEP_DP - 1
            SliderRow(index = after + 4, count = rows, headline = "Tab height",
                supporting = "${appearance.floatTabHeight} dp",
                value = appearance.floatTabHeight.toFloat(),
                range = FLOAT_TAB_HEIGHT_MIN_DP.toFloat()..FLOAT_TAB_HEIGHT_MAX_DP.toFloat(), steps = heightSteps,
                change = { appearance.previewFloatTabHeight(it.roundToInt()) }, done = { appearance.saveFloatSize() })
        }
        if (floating) BarLookRows(appearance, after + 5, rows)
        if (floating) SettingsRow(index = after + 12, count = rows, headline = "Tuck in while scrolling", leading = rowIcon("motion"),
            supporting = "Folds mini player beside the tab",
            trailing = { Switch(checked = appearance.tuckIn, onCheckedChange = null) },
            toggled = appearance.tuckIn, onToggle = { appearance.chooseTuckIn(it) })
        SettingsRow(index = below, count = rows, headline = "Blur", leading = rowIcon("blur"),
            supporting = if (blurAvailable) "Frosted bars and cover blur; turn off if it stutters"
                else "Blurred cover only (frosted bars need Android 12+)",
            trailing = { Switch(checked = Expressive.blur, onCheckedChange = null) },
            toggled = Expressive.blur, onToggle = {
                appearance.chooseExpressiveBlur(it)
            })
        // Right under Blur, so Frosted greying out when Blur goes off is seen happening.
        ChoiceRow(index = below + 1, count = rows, headline = "Bar surface",
            supporting = when {
                frosted -> if (liquidOffered) "Liquid and Frosted use more battery" else "Frosted uses more battery"
                !blurAvailable -> "Frosted needs Android 12+"
                else -> "Frosted needs Blur"
            },
            options = BarSurface.entries.filter { it != BarSurface.Liquid || liquidOffered }, chosen = surface,
            label = ::barSurfaceLabel, enabled = { it != BarSurface.Frosted && it != BarSurface.Liquid || frosted }) { appearance.chooseBarSurface(it) }
        if (liquid) LiquidRows(appearance, below + 2, rows)
        if (systemBlurOffered) SettingsRow(index = below + 2, count = rows, headline = "Android 17 backdrop blur", leading = rowIcon("blur"),
            supporting = "System blur for bars; player stays solid while opening",
            trailing = { Switch(checked = appearance.backdropBars, onCheckedChange = null) },
            toggled = appearance.backdropBars, onToggle = { appearance.chooseBackdropBars(it) })
        ChoiceRow(index = rows - 1, count = rows, headline = "Now Playing backdrop",
            supporting = "Tune it live from Now Playing",
            options = BackdropStyle.entries, chosen = appearance.backdropStyle,
            label = ::backdropStyleLabel) { appearance.chooseBackdropStyle(it) }
    }
    if (!dynamicAvailable) Text("Material You needs Android 12+.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp))
}

@Composable
private fun DisconnectDialog(address: String, dismiss: () -> Unit, confirm: () -> Unit) {
    AlertDialog(
        onDismissRequest = dismiss,
        title = { Text("Disconnect from Tauon?") },
        text = { Text("Stops playback and forgets ${address.removePrefix("http://")}.") },
        confirmButton = {
            TextButton(onClick = confirm) { Text("Disconnect", color = MaterialTheme.colorScheme.error) }
        },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } },
    )
}

@Composable
internal fun PrivacyNote() {
    HorizontalDivider()
    Text("Trusted networks only", style = MaterialTheme.typography.titleMedium)
    Text("Tauon's HTTP API has no login or encryption. Never expose port 7814 to the Internet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
    Text("Streams original audio · Downloads save Opus\nPlayback stays independent from desktop", style = MaterialTheme.typography.bodySmall)
}

private fun appVersion(context: android.content.Context): String =
    runCatching { "Version " + context.packageManager.getPackageInfo(context.packageName, 0).versionName }
        .getOrDefault("Muon")

/** A stored amount's share of the storage bar: its true share, but never less than a visible sliver. */
internal fun storageShare(bytes: Long, total: Long): Float =
    if (bytes <= 0 || total <= 0) 0f else maxOf(bytes.toFloat() / total, 0.015f).coerceAtMost(1f)
