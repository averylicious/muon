package dev.avery.muon

import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.ToggleButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

private enum class LabPage(val label: String) { Layout("Layout"), Lyrics("Lyrics"), Backdrop("Backdrop") }

// Low enough that the cover stays in view above the sheet, where its lyrics are being tuned.
private val LabSheetHeight = 360.dp

/**
 * The on-device tuning sheet for Now Playing. Its scrim is nearly clear, so the player can be watched
 * reacting behind it; [togglePlay] is there to try the pause taper without closing it.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun NowPlayingLabSheet(appearance: AppearanceSettings, playing: Boolean, togglePlay: () -> Unit,
    dismiss: () -> Unit) {
    val sheet = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    var page by rememberSaveable { mutableStateOf(LabPage.Layout) }
    ModalBottomSheet(onDismissRequest = dismiss, sheetState = sheet, scrimColor = Color.Black.copy(alpha = 0.08f)) {
        Column(Modifier.fillMaxWidth().heightIn(max = LabSheetHeight).verticalScroll(rememberScrollState())
            .padding(start = 20.dp, end = 20.dp, bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Now Playing lab", style = MaterialTheme.typography.titleMedium, modifier = Modifier.weight(1f))
                FilledTonalIconButton(onClick = togglePlay, shapes = IconButtonDefaults.shapes(),
                    modifier = Modifier.semantics { contentDescription = if (playing) "Pause" else "Play" }) {
                    MuonIcon(if (playing) "pause" else "play", Modifier.size(20.dp))
                }
                TextButton(onClick = { if (page == LabPage.Backdrop) appearance.resetBackdrop() else { appearance.changePlayerLab(PlayerLab()); appearance.chooseSongLook(SongLook.Blend) } }, shapes = ButtonDefaults.shapes(), contentPadding = ButtonDefaults.TextButtonContentPadding) { Text("Reset") }
            }
            LabChoice("Tune", LabPage.entries, page, { it.label }) { page = it }
            when (page) {
                LabPage.Layout -> LayoutLab(appearance)
                LabPage.Lyrics -> LyricsLab(appearance)
                LabPage.Backdrop -> BackdropLab(appearance, playing)
            }
        }
    }
}

@Composable
private fun LayoutLab(appearance: AppearanceSettings) {
    val lab = appearance.playerLab
    val change = appearance::changePlayerLab
    LabChoice("Song list", SongLook.entries, appearance.songLook, ::songLookLabel) { appearance.chooseSongLook(it) }
    LabChoice("Layout", PlayerLayout.entries, lab.layout, ::playerLayoutLabel) { change(lab.copy(layout = it)) }
    if (!lab.new) return
    LabChoice("Lyrics while closed", ClosedLyrics.entries, lab.closed, ::closedLyricsLabel) { change(lab.copy(closed = it)) }
    LabChoice("Under open lyrics", OpenLayout.entries, lab.lyricsOpen, ::openLayoutLabel) { change(lab.copy(lyricsOpen = it)) }
    LabChoice("Under Up next", OpenLayout.entries, lab.queueOpen, ::openLayoutLabel) { change(lab.copy(queueOpen = it)) }
    LabSwitch("Swipe to play next", lab.swipePlaysNext, supporting = "In Up next, swipe a song right") { change(lab.copy(swipePlaysNext = it)) }
}

@Composable
private fun LyricsLab(appearance: AppearanceSettings) {
    val lab = appearance.playerLab
    if (!lab.new) {
        Text("Needs the New layout", style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        return
    }
    val change = appearance::changePlayerLab
    @Composable
    fun dial(headline: String, value: String, current: Float, range: ClosedFloatingPointRange<Float>, next: (Float) -> PlayerLab) =
        LabSlider(headline, value, current, range, { appearance.previewPlayerLab(next(it)) }, { change(appearance.playerLab) })
    fun percent(share: Float) = "${(share * 100).roundToInt()}%"
    Text("On the cover", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    dial("Active size", "${lab.coverTextSp.roundToInt()} sp", lab.coverTextSp, COVER_TEXT_SP) { lab.copy(coverTextSp = it) }
    dial("Inactive size", percent(lab.coverNextScale), lab.coverNextScale, COVER_NEXT_SCALE) { lab.copy(coverNextScale = it) }
    dial("Inactive opacity", percent(lab.coverRestAlpha), lab.coverRestAlpha, REST_ALPHA) { lab.copy(coverRestAlpha = it) }
    dial("Inactive blur", "%.1f dp".format(lab.coverRestBlurDp), lab.coverRestBlurDp, COVER_REST_BLUR_DP) { lab.copy(coverRestBlurDp = it) }
    dial("Gap at the bottom", "${lab.coverGapDp.roundToInt()} dp", lab.coverGapDp, COVER_GAP_DP) { lab.copy(coverGapDp = it) }
    dial("Shadow", percent(lab.coverShadow), lab.coverShadow, 0f..1f) { lab.copy(coverShadow = it) }
    LabChoice("Cover lines", (1..COVER_LINES_MAX).toList(), lab.coverLines, { it.toString() }) { change(lab.copy(coverLines = it)) }
    LabChoice("While swiping the cover", CoverSwipe.entries, lab.coverSwipe, ::coverSwipeLabel) { change(lab.copy(coverSwipe = it)) }
    val opened = lab.opened
    Text("Open lyrics", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
    LabChoice("Look", LyricsLook.entries, opened.look, ::lyricsLookLabel) { change(lab.copy(opened = openLyrics(it))) }
    dial("Open active size", "${opened.textSp.roundToInt()} sp", opened.textSp, OPEN_TEXT_SP) { lab.copy(opened = opened.copy(textSp = it)) }
    dial("Open inactive size", percent(opened.restScale), opened.restScale, OPEN_REST_SCALE) { lab.copy(opened = opened.copy(restScale = it)) }
    dial("Open inactive opacity", percent(opened.restAlpha), opened.restAlpha, REST_ALPHA) { lab.copy(opened = opened.copy(restAlpha = it)) }
    dial("Open inactive blur", "%.1f dp".format(opened.restBlurDp), opened.restBlurDp, OPEN_REST_BLUR_DP) { lab.copy(opened = opened.copy(restBlurDp = it)) }
    LabChoice("Lines kept clear each side", (0..OPEN_CLEAR_MAX).toList(), opened.clear, { it.toString() }) { change(lab.copy(opened = opened.copy(clear = it))) }
}

@Composable
private fun BackdropLab(appearance: AppearanceSettings, playing: Boolean) {
    val style = appearance.backdropStyle
    val shape = appearance.backdropShape
    val moving = style != BackdropStyle.Static
    val giant = style == BackdropStyle.Shapes && (shape == BackdropShape.Big || shape == BackdropShape.Tide)
    LabChoice("Theme", ThemeChoice.entries, appearance.theme, ::themeChoiceLabel) { appearance.chooseTheme(it) }
    LabChoice("Style", BackdropStyle.entries, style, ::backdropStyleLabel) { appearance.chooseBackdropStyle(it) }
    if (style == BackdropStyle.Shapes)
        LabChoice("Shape", BackdropShape.entries, shape, ::backdropShapeLabel) { appearance.chooseBackdropShape(it) }
    if (style == BackdropStyle.Hills) HillLab(appearance)
    if (moving)
        LabChoice("Ground", BackdropGround.entries, appearance.backdropGround, ::backdropGroundLabel) {
            appearance.chooseBackdropGround(it)
        }
    if (moving)
        LabSlider("Opacity", "${(appearance.backdropOpacity * 100).roundToInt()}%", appearance.backdropOpacity,
            BACKDROP_OPACITY_MIN..BACKDROP_OPACITY_MAX, { appearance.previewBackdropOpacity(it) },
            { appearance.saveBackdropTuning() })
    if (moving) {
        LabSlider("Pause taper", "%.1f s".format(appearance.backdropTaperSec), appearance.backdropTaperSec,
            BACKDROP_TAPER_MIN_SEC..BACKDROP_TAPER_MAX_SEC, { appearance.previewBackdropTaper(it) },
            { appearance.saveBackdropTuning() })
        LabSlider("Play ramp", "%.2f s".format(appearance.backdropPlayRiseSec), appearance.backdropPlayRiseSec,
            BACKDROP_PLAY_RISE_MIN_SEC..BACKDROP_PLAY_RISE_MAX_SEC, { appearance.previewBackdropPlayRise(it) },
            { appearance.saveBackdropTuning() })
    }
    if (moving)
        LabSwitch("Beat reactive", appearance.backdropBeatReactive,
            indicator = { if (appearance.backdropBeatReactive && playing) BeatMeter() }) {
            appearance.chooseBackdropBeatReactive(it)
        }
    if (moving && appearance.backdropBeatReactive) Column(Modifier.padding(start = 16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        LabSwitch("Beat pulse", appearance.backdropBeatPulse,
            supporting = if (style == BackdropStyle.Hills) "Kicks move the lines, loud parts raise the hills" else "Contour swell and ridge glow on kicks") { appearance.chooseBackdropBeatPulse(it) }
        LabSwitch("Tell drums apart", appearance.backdropTellDrums,
            supporting = "Kicks and snares count more than bass and voices") { appearance.chooseBackdropTellDrums(it) }
        LabSwitch("Beat speed", appearance.backdropBeatSpeed,
            supporting = "Pace tracks song energy, kicks add groove") { appearance.chooseBackdropBeatSpeed(it) }
    }
    if (moving) {
        LabChoice("On pause", BackdropPauseFade.entries, appearance.backdropPauseFade,
            ::backdropPauseFadeLabel) { appearance.chooseBackdropPauseFade(it) }
        // Compose blurs from Android 12.
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            LabSwitch("Blur on pause", appearance.backdropPauseBlur, enabled = Expressive.blur,
                supporting = if (Expressive.blur) null else "Needs Blur") { appearance.chooseBackdropPauseBlur(it) }
            if (appearance.backdropPauseBlur && Expressive.blur) Column(Modifier.padding(start = 16.dp)) {
                LabSlider("Pause blur", "%.1f dp".format(appearance.backdropPauseBlurDp),
                    appearance.backdropPauseBlurDp, BACKDROP_PAUSE_BLUR_MIN_DP..BACKDROP_PAUSE_BLUR_MAX_DP,
                    { appearance.previewBackdropPauseBlurDp(it) }, { appearance.saveBackdropTuning() })
            }
        }
    }
    val glassSupported = backdropOnThisPhone && Expressive.blur
    if (moving && !giant) {
        if (style != BackdropStyle.Hills) LabSwitch("Focus zone", appearance.backdropFocusZone,
            supporting = "Softens lines behind text and seekbar") { appearance.chooseBackdropFocusZone(it) }
        LabSwitch("Soft line ink", appearance.backdropSoftInk,
            supporting = "Shifts line color off primary controls") { appearance.chooseBackdropSoftInk(it) }
    }
    if (moving && !hasTide(style, shape))
        LabSwitch("Lower blur", appearance.backdropLowerBlur && glassSupported, enabled = glassSupported,
            supporting = when {
                !backdropOnThisPhone -> "Needs Android 17 QPR2"
                !Expressive.blur -> "Needs Blur"
                else -> "Progressive blur behind lower controls"
            }) { appearance.chooseBackdropLowerBlur(it) }
    LabSwitch("Vibrant mini player", appearance.vibrantMiniPlayer) { appearance.chooseVibrantMiniPlayer(it) }
    LabSwitch("Glass controls", appearance.backdropGlassControls && glassSupported, enabled = glassSupported,
        supporting = when {
            !backdropOnThisPhone -> "Needs Android 17 QPR2"
            !Expressive.blur -> "Needs Blur"
            else -> "Frosted backdrop blur behind player controls"
        }) { appearance.chooseBackdropGlassControls(it) }
}

@Composable
private fun HillLab(appearance: AppearanceSettings) {
    val look = appearance.hillLook
    val change = appearance::changeHillLook
    // Before Android 13 there are no lines to tune, only the shape.
    LabChoice("Hill", HillSpot.entries, look.spot, ::hillSpotLabel) { change(look.copy(spot = it)) }
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
    @Composable
    fun dial(headline: String, current: Float, range: ClosedFloatingPointRange<Float>, next: (Float) -> HillLook) =
        LabSlider(headline, "${(current * 100).roundToInt()}%", current, range, { appearance.previewHillLook(next(it)) }, { change(appearance.hillLook) })
    dial("Light on high ground", look.light, HILL_LIGHT) { look.copy(light = it) }
    LabSwitch("Map crosses", look.marks) { change(look.copy(marks = it)) }
    if (!appearance.backdropBeatReactive || !appearance.backdropBeatPulse) return
    LabChoice("Kicks", listOf(true, false), look.ripple, { if (it) "Ripple out" else "Swell" }) { change(look.copy(ripple = it)) }
    LabSwitch("Snares and hats", look.snaps, supporting = "Light up the thin lines") { change(look.copy(snaps = it)) }
    dial("Kick strength", look.kick, HILL_KICK) { look.copy(kick = it) }
}

@Composable
private fun <T> LabChoice(headline: String, options: List<T>, chosen: T, label: (T) -> String, choose: (T) -> Unit) {
    Column {
        Text(headline, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Row(Modifier.fillMaxWidth().padding(top = 6.dp).selectableGroup(),
            horizontalArrangement = Arrangement.spacedBy(ButtonGroupDefaults.ConnectedSpaceBetween)) {
            options.forEachIndexed { i, option ->
                ToggleButton(checked = option == chosen, onCheckedChange = { choose(option) },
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

// change follows the finger, so the backdrop can be watched changing; done stores the value on lift.
@Composable
private fun LabSlider(headline: String, value: String, current: Float, range: ClosedFloatingPointRange<Float>,
    change: (Float) -> Unit, done: () -> Unit) {
    Column {
        Row(Modifier.fillMaxWidth()) {
            Text(headline, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f))
            Text(value, style = MaterialTheme.typography.labelLarge)
        }
        Slider(value = current, onValueChange = change, valueRange = range, onValueChangeFinished = done,
            modifier = Modifier.semantics { contentDescription = headline })
    }
}

@Composable
private fun LabSwitch(headline: String, checked: Boolean, enabled: Boolean = true, supporting: String? = null,
    indicator: @Composable () -> Unit = {}, toggle: (Boolean) -> Unit) {
    // The row is the switch, so TalkBack reads it with its label.
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp)
        .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = toggle),
        verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(headline, style = MaterialTheme.typography.bodyLarge)
                indicator()
            }
            if (supporting != null) Text(supporting, style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Switch(checked = checked, onCheckedChange = null, enabled = enabled)
    }
}

// How loud the song is, then a dot for kicks and one for snares and hats, to check what is heard against the song by eye.
@Composable
private fun BeatMeter() {
    ObserveBeatWhileStarted()
    val colors = MaterialTheme.colorScheme
    val envelope = remember { BeatEnvelope() }
    val snaps = remember { snapEnvelope() }
    var punch by remember { mutableFloatStateOf(0f) }
    var snap by remember { mutableFloatStateOf(0f) }
    var macro by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val dt = (now - last) / 1_000_000_000f
            punch = envelope.step(PlaybackBeat.pulse(now), energy = 1f, dtSec = dt)
            snap = snaps.step(PlaybackBeat.snap(now, SNAP_AHEAD_US), energy = 1f, dtSec = dt)
            macro = PlaybackBeat.macro(now)
            last = now
        }
    }
    Row(Modifier.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Box(Modifier.size(width = 28.dp, height = 5.dp).background(colors.surfaceVariant, CircleShape)) {
            Box(Modifier.size(width = 28.dp, height = 5.dp).graphicsLayer {
                scaleX = 0.08f + 0.92f * macro
                transformOrigin = androidx.compose.ui.graphics.TransformOrigin(0f, 0.5f)
            }.background(colors.primary.copy(alpha = 0.75f), CircleShape))
        }
        BeatDot { punch }
        BeatDot { snap }
    }
}

@Composable
private fun BeatDot(level: () -> Float) = Box(Modifier.size(8.dp).graphicsLayer {
    val p = level()
    alpha = 0.2f + 0.8f * p
    scaleX = 0.6f + 0.6f * p
    scaleY = scaleX
}.background(MaterialTheme.colorScheme.primary, CircleShape))
