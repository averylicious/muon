package dev.avery.muon

import android.content.pm.ApplicationInfo
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SettingsScreen(model: LibraryModel, appearance: AppearanceSettings, place: SettingsPlace, open: (SettingsPage) -> Unit,
    offlineNote: OfflineNote? = null, disconnect: () -> Unit) {
    val scrollBehavior = TopAppBarDefaults.exitUntilCollapsedScrollBehavior(place.bar)
    // Survives rotation and process death: a half-answered destructive question should not vanish.
    var confirmDisconnect by rememberSaveable { mutableStateOf(false) }
    var confirmClear by rememberSaveable { mutableStateOf(false) }
    var confirmClearPlayed by rememberSaveable { mutableStateOf(false) }
    var showLicenses by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    // The expanded title is 36sp, so its bar has to grow with the user's font scale or it clips.
    val fontScale = LocalDensity.current.fontScale.coerceIn(1f, 2f)
    val colors = MaterialTheme.colorScheme
    // The installed APK's own flag, not a build setting, so the banner cannot disagree with the app.
    val debuggable = remember(context) { (context.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0 }
    RevealFolds(place)
    val sideways = windowIsSideways()
    val version = @Composable { Text(appVersion(context), maxLines = 1, overflow = TextOverflow.Ellipsis) }
    val barColors = TopAppBarDefaults.topAppBarColors(containerColor = colors.background, scrolledContainerColor = colors.background)
    Column(Modifier.fillMaxSize().then(if (sideways) Modifier else Modifier.nestedScroll(scrollBehavior.nestedScrollConnection))) {
        // The tall bar keeps an empty row over its title, which a short window has no room for.
        if (sideways) TopAppBar(title = { Text("Settings", style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.Bold) }, subtitle = version,
            expandedHeight = TopAppBarDefaults.TopAppBarExpandedHeight * fontScale, colors = barColors, windowInsets = WindowInsets(0, 0, 0, 0))
        else LargeFlexibleTopAppBar(
            title = { CollapsingTitle("Settings") },
            subtitle = version,
            colors = barColors,
            expandedHeight = TopAppBarDefaults.LargeFlexibleAppBarWithSubtitleExpandedHeight * fontScale,
            // The scaffold already applied the status bar inset to this content.
            windowInsets = WindowInsets(0, 0, 0, 0),
            scrollBehavior = scrollBehavior,
        )
        Column(Modifier.onPlaced { place.viewport = it }.verticalScroll(place.scroll)
            .padding(horizontal = 16.dp).padding(bottom = 24.dp + LocalUnderBars.current),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            // A failed refresh keeps the previous library on screen; this says why it is stale.
            if (offlineNote != null) OfflineNoteRow(offlineNote)
            else model.error?.let { ErrorCard(it, "Retry", modifier = Modifier) { model.connect() } }
            if (debuggable) DiagnosticBuildBanner()
            ThemeCard(place, appearance)
            Column(verticalArrangement = Arrangement.spacedBy(FoldSpacing)) {
                TauonFold(place, model) { confirmDisconnect = true }
                BarsFold(place, appearance) { open(SettingsPage.Bars) }
                NowPlayingFold(place, appearance) { open(SettingsPage.Player) }
                VolumeFold(place)
                LyricsFold(place)
                StorageFold(place, model, clearPlayed = { confirmClearPlayed = true }) { confirmClear = true }
            }
            SettingsGroup {
                SettingsRow(index = 0, count = 1, headline = "Open-source licenses", leading = rowIcon("info"),
                    trailing = { MuonIcon("forward") }, onClick = { showLicenses = true })
            }
            PrivacyNote()
        }
    }
    if (confirmClear) MuonDialog("delete", "Clear data?",
        "Deletes every download on this device. Your settings and Tauon library stay as they are.", close = { confirmClear = false },
        confirm = "Clear", onConfirm = { confirmClear = false; OfflineStore.removeAll(context) }, other = "Cancel")
    if (confirmClearPlayed) MuonDialog("delete", "Clear cache?",
        "Deletes ${formatBytes(PlayedCacheState.used)} of songs cached while listening. Your Tauon library isn't changed.",
        close = { confirmClearPlayed = false },
        confirm = "Clear", onConfirm = { confirmClearPlayed = false; OfflineStore.clearPlayed(context) }, other = "Cancel")
    if (showLicenses) LicensesSheet { showLicenses = false }
    if (confirmDisconnect) MuonDialog("desktop-off", "Disconnect from Tauon?",
        "Stops playback and forgets ${model.address.removePrefix("http://")}. Your downloads are kept.", close = { confirmDisconnect = false },
        confirm = "Disconnect", onConfirm = { confirmDisconnect = false; disconnect() }, other = "Cancel")
}

private val FoldSpacing = 3.dp

@Composable
private fun TauonFold(place: SettingsPlace, model: LibraryModel, disconnect: () -> Unit) {
    // Flattening every playlist is O(library). Do it when the library changes, never while scrolling.
    val trackCount = remember(model.playlists, model.tracksByPlaylist) { model.allTracks.size }
    SettingsFoldCard(place, SettingsFold.Tauon, "desktop", "Tauon desktop",
        supporting = if (model.busy) model.progress.ifBlank { "Refreshing…" }
            else if (model.offline) model.progress
            else "$trackCount ${if (trackCount == 1) "song" else "songs"}",
        badge = { ConnectedBadge(model.offline) }) {
        Text(model.address.removePrefix("http://"), style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 4.dp))
        FoldPair {
            FoldButton("Refresh library", it, enabled = !model.busy) { model.connect() }
            ErrorFoldButton("Disconnect", it, onClick = disconnect)
        }
    }
}

@Composable
internal fun FoldButton(label: String, modifier: Modifier = Modifier, enabled: Boolean = true,
    color: Color = MaterialTheme.colorScheme.onSurface, ground: Color = MaterialTheme.colorScheme.surface, icon: String? = null, onClick: () -> Unit) =
    Button(onClick, shapes = ButtonDefaults.shapes(), modifier.heightIn(min = 48.dp), enabled = enabled, contentPadding = PaddingValues(horizontal = 12.dp),
        colors = ButtonDefaults.buttonColors(containerColor = ground, contentColor = color)) {
        if (icon != null) MuonIcon(icon, Modifier.padding(end = 8.dp).size(20.dp))
        Text(label, maxLines = 1, softWrap = false)
    }

// Side by side while half the width holds “Refresh library”, and one above the other with larger text.
@Composable
private fun FoldPair(buttons: @Composable (Modifier) -> Unit) = BoxWithConstraints {
    if (maxWidth >= 56.dp + 216.dp * LocalDensity.current.fontScale) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { buttons(Modifier.weight(1f)) }
    else Column(verticalArrangement = Arrangement.spacedBy(8.dp)) { buttons(Modifier.fillMaxWidth()) }
}

// Error-colored words are hard to read on the dark scheme's surface; on the light one a filled button is too loud.
@Composable
private fun ErrorFoldButton(label: String, modifier: Modifier, enabled: Boolean = true, icon: String? = null, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    FoldButton(label, modifier, enabled, color = if (colors.isDark()) colors.onError else colors.error,
        ground = if (colors.isDark()) colors.error else colors.surface, icon = icon, onClick = onClick)
}

// First and never shut away: the theme is switched by hand more often than anything else here.
@Composable
private fun ThemeCard(place: SettingsPlace, appearance: AppearanceSettings) {
    val dynamic = dynamicColorAvailable(Build.VERSION.SDK_INT)
    // Show what will actually render: a device without dynamic colour cannot honour Material You.
    val palette = effectivePalette(appearance.palette, dynamic)
    FoldCard("contrast", "Theme", paletteLabel(palette) + if (appearance.amoled) ", pure black" else "", place.themeOpen, first = true, last = true,
        toggle = { place.themeOpen = !place.themeOpen },
        always = { Choices(ThemeChoice.entries, appearance.theme, ::themeChoiceLabel) { appearance.chooseTheme(it) } }) {
        FoldLabel("Color")
        Choices(PaletteChoice.entries, palette, ::paletteLabel, enabled = { it != PaletteChoice.MaterialYou || dynamic }) { appearance.choose(it) }
        if (!dynamic) FoldNote(Caption.blocked("Material You needs Android 12+"))
        SettingsGroup {
            SettingsRow(index = 0, count = 2, headline = "Pure black", leading = rowIcon("contrast"),
                trailing = { Switch(checked = appearance.amoled, onCheckedChange = null) },
                toggled = appearance.amoled, onToggle = { appearance.chooseAmoled(it) })
            // Compose applies blur from Android 12; older phones keep the cover backdrop alone.
            SettingsRow(index = 1, count = 2, headline = "Blur", leading = rowIcon("blur"),
                supporting = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Caption.cost("Turn off if the app stutters")
                    else Caption.blocked("Blurred bars need Android 12+"),
                trailing = { Switch(checked = Expressive.blur, onCheckedChange = null) },
                toggled = Expressive.blur, onToggle = { appearance.chooseExpressiveBlur(it) })
        }
    }
}

@Composable
private fun BarsFold(place: SettingsPlace, appearance: AppearanceSettings, adjust: () -> Unit) {
    val bars = barChoices(appearance.barsDraft())
    SettingsFoldCard(place, SettingsFold.Bars, "bars", "Bottom bars",
        supporting = "${barSurfaceLabel(bars.shown)}, ${navBarStyleLabel(appearance.navBar).lowercase()}") {
        BarSurfacePictures(appearance.liquid, appearance.navBar == NavBarStyle.Floating, bars.offered, bars.shown, bars.frosted) { appearance.chooseBarSurface(it) }
        FoldNote(when {
            bars.frosted -> barSurfaceCaption(bars.shown)
            Build.VERSION.SDK_INT < Build.VERSION_CODES.S -> Caption.blocked("Frosted needs Android 12+")
            else -> Caption.blocked("Turn on Blur in Theme")
        })
        Choices(NavBarStyle.entries, appearance.navBar, ::navBarStyleLabel) { appearance.chooseNavBar(it) }
        FoldButton("Customize", Modifier.fillMaxWidth(), onClick = adjust)
    }
}

@Composable
private fun NowPlayingFold(place: SettingsPlace, appearance: AppearanceSettings, preview: () -> Unit) {
    val lab = appearance.playerLab
    var page by rememberSaveable { mutableStateOf(PlayerPage.Backdrop) }
    val backdrop = backdropStyleLabel(appearance.backdropStyle)
    SettingsFoldCard(place, SettingsFold.NowPlaying, "music", "Now Playing",
        supporting = if (lab.new) "$backdrop, ${lyricsLookLabel(lab.opened.look)} lyrics" else backdrop) {
        if (lab.new) Choices(PlayerPage.entries, page, { it.label }) { page = it }
        val heights = remember { IntArray(PlayerPage.entries.size) }
        val covered by rememberUpdatedState(coveredByBars())
        LaunchedEffect(place) {
            var before = page
            snapshotFlow { page }.drop(1).collectLatest { now ->
                // The page now shown is measured at its full height at once, while the fold still grows towards it.
                withFrameNanos {}
                val grows = heights[now.ordinal] - heights[before.ordinal]
                before = now
                place.reveal(SettingsFold.NowPlaying, closed = null, covered, grows)
            }
        }
        AnimatedContent(if (lab.new) page else PlayerPage.Backdrop, label = "Now Playing choices",
            transitionSpec = { fadeIn(motionMedium()) togetherWith fadeOut(motionShort()) using SizeTransform(clip = false) { _, _ -> motionSpatialFull() } }) { shown ->
            Column(Modifier.fillMaxWidth().onSizeChanged { heights[shown.ordinal] = it.height }, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (shown) {
                    PlayerPage.Backdrop -> {
                        BackdropPictures(appearance.backdropStyle, height = 88.dp, appearance::chooseBackdropStyle)
                        if (rememberFastScreen()) SmootherBackdropRow(appearance)
                    }
                    PlayerPage.Lyrics -> {
                        FoldLabel("At a glance")
                        ClosedLyricsPictures(lab.closed) { appearance.changePlayerLab(lab.copy(closed = it)) }
                        FoldLabel("Lyrics page")
                        OpenLyricsPictures(lab.opened.look) { appearance.changePlayerLab(lab.copy(opened = openLyrics(it))) }
                    }
                }
            }
        }
        FoldButton("Preview", Modifier.fillMaxWidth(), onClick = preview)
    }
}

@Composable
private fun SmootherBackdropRow(appearance: AppearanceSettings) {
    val powerSave = rememberPowerSaveMode()
    var asking by rememberSaveable { mutableStateOf(false) }
    val usable = appearance.backdropStyle != BackdropStyle.Static && !powerSave
    val on = usable && appearance.smootherBackdrop
    SettingsGroup {
        SettingsRow(index = 0, count = 1, headline = "Smoother backdrop",
            supporting = smootherBackdropCaption(appearance.backdropStyle, appearance.smootherBackdrop, powerSave), enabled = usable,
            trailing = { Switch(checked = on, onCheckedChange = null, enabled = usable) },
            toggled = on, onToggle = { if (it) asking = true else appearance.chooseSmootherBackdrop(false) })
    }
    if (asking) MuonDialog("motion", "Use smoother backdrop?",
        "The backdrop moves more smoothly, but drains the battery faster while Now Playing is open.", close = { asking = false },
        confirm = "Turn on", onConfirm = { asking = false; appearance.chooseSmootherBackdrop(true) }, other = "Keep off")
}

@Composable
private fun FoldNote(caption: Caption?) {
    if (caption != null) Text(caption.text, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(horizontal = 4.dp))
}

@Composable
internal fun FoldLabel(text: String) = Text(text, style = MaterialTheme.typography.titleSmall,
    modifier = Modifier.padding(horizontal = 4.dp).semantics { heading() })

// Off until chosen: it turns most songs down to meet the quieter ones.
@Composable
private fun VolumeFold(place: SettingsPlace) {
    val loudness = rememberReplayGainSettings()
    val data = PlaybackLoudness.current
    // An already-on preference can always be switched off, even before any tags are available.
    val canToggle = loudness.enabled || data.usable
    val status = when (data.source) {
        LoudnessSource.Checking -> if (data.mediaId == null) "Play a song to check loudness" else "Checking loudness…"
        LoudnessSource.Missing -> "No ReplayGain tags"
        LoudnessSource.Estimated -> "Estimated from other songs"
        LoudnessSource.Tagged -> "Using ReplayGain tags"
    }
    SettingsFoldCard(place, SettingsFold.Volume, "loudness", "Volume leveling",
        supporting = if (loudness.enabled) "On, ${loudnessTargetLabel(loudness.target)}" else if (canToggle) "Off" else status,
        control = { FoldSwitch("Volume leveling", loudness.enabled, enabled = canToggle) { loudness.choose(it) } }) {
        Choices(LoudnessTarget.entries, loudness.target, ::loudnessTargetLabel, enabled = { loudness.enabled }) { loudness.chooseTarget(it) }
        FoldNote(Caption.now(status))
    }
}

// Beside a header that opens the fold, so it needs its own name.
@Composable
private fun FoldSwitch(name: String, on: Boolean, enabled: Boolean = true, choose: (Boolean) -> Unit) =
    Switch(checked = on, onCheckedChange = choose, enabled = enabled, modifier = Modifier.semantics { contentDescription = name })

@Composable
private fun LyricsFold(place: SettingsPlace) {
    val prefs = rememberLyricsPreferences()
    // The switch works without opening the fold, so what it sends must be read beside it while it is off.
    SettingsFoldCard(place, SettingsFold.Lyrics, "lyrics", "Synced lyrics",
        supporting = if (prefs.online) "On, from LRCLIB" else "Sends title, artist, album, and length to LRCLIB",
        control = { FoldSwitch("Synced lyrics", prefs.online) { prefs.chooseOnline(it) } }) {
        FoldNote(Caption.sends("Looks songs up on LRCLIB (lrclib.net), then Tauon. Sends title, artist, album, and length."))
    }
}

@Composable
private fun StorageFold(place: SettingsPlace, model: LibraryModel, clearPlayed: () -> Unit, clear: () -> Unit) {
    val availability by OfflineStore.availability.collectAsState()
    val songs = DownloadMarks.done
    SettingsFoldCard(place, SettingsFold.Storage, "phone", "Storage",
        supporting = when {
            availability == StorageAvailability.Failed -> "Couldn't open offline songs"
            availability != StorageAvailability.Ready || DownloadMarks.summary == DownloadSummaryStatus.Loading -> "Loading totals…"
            DownloadMarks.summary == DownloadSummaryStatus.Unavailable || !DownloadMarks.countsKnown -> "Totals unavailable"
            songs == 0L -> "No downloads yet"
            else -> "$songs ${if (songs == 1L) "download" else "downloads"}" +
                if (DownloadMarks.bytesKnown) ", ${formatBytes(DownloadMarks.bytes)}" else ""
        }) { StorageGroup(model, clearPlayed, clear) }
}

/** Downloads are kept across disconnecting, since offline is exactly when they are wanted. */
@Composable
private fun StorageGroup(model: LibraryModel, clearPlayed: () -> Unit, clear: () -> Unit) {
    val context = LocalContext.current
    val availability by OfflineStore.availability.collectAsState()
    if(availability!=StorageAvailability.Ready || OfflineStore.current()==null) {
        SettingsGroup { SettingsRow(index = 0, count = 1,headline="Offline storage",
            supporting = Caption.now(if (availability == StorageAvailability.Failed)
                "Couldn't open offline songs. Files are safe; restart Muon to try again."
            else "Loading offline songs…")) }
        return
    }
    val colors = MaterialTheme.colorScheme
    val used = PlayedCacheState.used
    val limit = PlayedCacheState.limit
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
    val rows = if (card != null || cardUnavailable) 3 else 2
    val cardFree = remember(card) { card?.let { runCatching { android.os.StatFs(it.path).availableBytes }.getOrDefault(0L) } }
    val saved by model.savedLibrary.state.collectAsState()
    // Nothing else reads the saved songs until one of their screens opens.
    LaunchedEffect(model) { if (saved !is SavedLibraryState.Ready) model.refreshSaved() }
    StorageBreakdown(saved, model.allTracks.takeIf { !model.offline }, used, free, cardFree, context)
    SettingsGroup {
        ChoiceRow(index = 0, count = rows, headline = "Cache limit",
            options = CACHE_LIMITS, chosen = limit, label = ::formatBytes) { OfflineStore.setCacheLimit(context, it) }
        SettingsRow(index = 1, count = rows, headline = "Download quality", supporting = Caption.now("Opus · 84 kbps"),
            leading = rowIcon("download"))
        if (card != null) {
            val cardName = remember(card) { cardDescription(context, card) }
            SettingsRow(index = 2, count = rows, headline = "Store on SD card", leading = rowIcon("sd-card"),
                supporting = Caption.now("$cardName · ${formatBytes(cardFree ?: 0L)} free"),
                trailing = { Switch(checked = onCard, onCheckedChange = null) },
                toggled = onCard, onToggle = { onCard = it; OfflineStore.setStoreOnCard(context, it) })
        } else if (cardUnavailable) {
            SettingsRow(index = 2, count = rows, headline = "Store on SD card", leading = rowIcon("sd-card"),
                supporting = Caption.blocked("SD card isn't connected · downloads on it are hidden"),
                trailing = { Switch(checked = onCard, onCheckedChange = null) },
                toggled = onCard, onToggle = { onCard = it; OfflineStore.setStoreOnCard(context, it) })
        }
    }
    FoldPair {
        FoldButton("Clear cache", it, enabled = used > 0, onClick = clearPlayed)
        ErrorFoldButton("Clear data", it, enabled = DownloadMarks.countsKnown && DownloadMarks.done > 0, icon = "delete", onClick = clear)
    }
    if (card != null && onCard) Text("Existing downloads stay where they are.",
        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp))
    else if (cardUnavailable) Text(if (onCard) "Insert the SD card or turn this off to download to this phone."
            else "New downloads go to this phone; downloads on the SD card are hidden.",
        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp))
    Text("Songs you play are cached in Opus for offline listening. Downloads stay until you delete them.",
        style = MaterialTheme.typography.bodySmall, color = colors.onSurfaceVariant,
        modifier = Modifier.padding(horizontal = 16.dp))
}

internal fun rowIcon(kind: String): @Composable () -> Unit = { MuonIcon(kind) }

@Composable
private fun DiagnosticBuildBanner() {
    // A temporary debuggable test build (docs/ci.md). Error colours make it hard to miss, and the
    // words say what it is, so the warning never depends on colour; TalkBack reads it as one item.
    val colors = MaterialTheme.colorScheme
    Surface(color = colors.errorContainer, contentColor = colors.onErrorContainer, shape = RoundedCornerShape(20.dp),
        modifier = Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
        Column(Modifier.padding(horizontal = 20.dp, vertical = 14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text("Diagnostic build — debugging enabled", style = MaterialTheme.typography.titleMedium)
            Text("Temporary debug build; it may run slower than usual. Use Canary or Stable for everyday listening.", style = MaterialTheme.typography.bodyMedium)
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
internal fun rowGround(): Color = LocalRowGround.current ?: MaterialTheme.colorScheme.surfaceContainerHigh

@Composable
internal fun SettingsGroup(content: @Composable ColumnScope.() -> Unit) =
    Column(verticalArrangement = Arrangement.spacedBy(2.dp), content = content)

/**
 * One row, number [index] of the [count] in its group. The whole row is the target, so any control
 * it carries is passive: [onClick] acts on the row, a row with [toggled] is a switch that calls
 * [onToggle] with its new value, and a row with [selected] is a radio choice.
 */
@Composable
internal fun SettingsRow(index: Int, count: Int, headline: String, supporting: Caption? = null,
    enabled: Boolean = true,
    trailing: @Composable (() -> Unit)? = null, leading: @Composable (() -> Unit)? = null,
    onClick: (() -> Unit)? = null,
    toggled: Boolean? = null, onToggle: ((Boolean) -> Unit)? = null, selected: Boolean? = null) {
    val faded = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.38f)
    val headlineText: @Composable () -> Unit = { Text(headline, color = if (!enabled) faded else Color.Unspecified) }
    val supportingText: (@Composable () -> Unit)? = supporting?.let { { Text(it.text, color = if (!enabled) faded else Color.Unspecified) } }
    ExpressiveSettingsRow(index, count, enabled, headlineText, supportingText, trailing, leading,
        onClick, toggled, onToggle, selected)
}

@Composable
private fun ExpressiveSettingsRow(index: Int, count: Int, enabled: Boolean,
    headline: @Composable () -> Unit, supporting: (@Composable () -> Unit)?,
    trailing: @Composable (() -> Unit)?, leading: @Composable (() -> Unit)?,
    onClick: (() -> Unit)?, toggled: Boolean?, onToggle: ((Boolean) -> Unit)?, selected: Boolean?) {
    val shapes = ListItemDefaults.segmentedShapes(index, count)
    val ground = rowGround()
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
internal fun <T> ChoiceRow(index: Int, count: Int, headline: String, options: List<T>, chosen: T,
    label: (T) -> String,
    enabled: (T) -> Boolean = { true }, choose: (T) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(shape = ListItemDefaults.segmentedShapes(index, count).shape,
        color = rowGround(), modifier = Modifier.fillMaxWidth()) {
        Column(Modifier.padding(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 16.dp)) {
            Text(headline, style = MaterialTheme.typography.bodyLarge, color = colors.onSurface)
            Choices(options, chosen, label, Modifier.padding(top = 12.dp), enabled, colors.surfaceContainer, choose)
        }
    }
}

/** Joined buttons to pick one of. Straight on an open fold, or in a [ChoiceRow]. */
@Composable
internal fun <T> Choices(options: List<T>, chosen: T, label: (T) -> String, modifier: Modifier = Modifier,
    enabled: (T) -> Boolean = { true }, ground: Color = rowGround(), choose: (T) -> Unit) {
    Row(modifier.fillMaxWidth().selectableGroup(), horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
        options.forEachIndexed { i, option ->
            ToggleButton(checked = option == chosen, onCheckedChange = { choose(option) }, enabled = enabled(option),
                shapes = when (i) {
                    0 -> ButtonGroupDefaults.connectedLeadingButtonShapes()
                    options.lastIndex -> ButtonGroupDefaults.connectedTrailingButtonShapes()
                    else -> ButtonGroupDefaults.connectedMiddleButtonShapes()
                },
                colors = ToggleButtonDefaults.colors(containerColor = ground),
                contentPadding = PaddingValues(horizontal = 8.dp),
                modifier = Modifier.weight(1f).semantics { role = Role.RadioButton }) {
                Text(label(option), maxLines = 1, softWrap = false)
            }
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

@Composable
internal fun PrivacyNote() {
    HorizontalDivider()
    Text("Trusted networks only", style = MaterialTheme.typography.titleMedium)
    Text("Tauon uses unencrypted HTTP with no login. Never expose port 7814 to the Internet.", color = MaterialTheme.colorScheme.onSurfaceVariant)
}

private fun appVersion(context: android.content.Context): String =
    runCatching { "Version " + context.packageManager.getPackageInfo(context.packageName, 0).versionName }
        .getOrDefault("Muon")
