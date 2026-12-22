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
import androidx.compose.material3.ButtonGroupDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledTonalIconButton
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

private enum class LabPage(val label: String) { Layout("Layout"), Backdrop("Backdrop") }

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
                FilledTonalIconButton(onClick = togglePlay,
                    modifier = Modifier.semantics { contentDescription = if (playing) "Pause" else "Play" }) {
                    MuonIcon(if (playing) "pause" else "play", Modifier.size(20.dp))
                }
                TextButton(onClick = { if (page == LabPage.Layout) appearance.changePlayerLab(PlayerLab()) else appearance.resetBackdrop() }) { Text("Reset") }
            }
            LabChoice("Tune", LabPage.entries, page, { it.label }) { page = it }
            if (page == LabPage.Layout) LayoutLab(appearance)
            else BackdropLab(appearance, playing)
        }
    }
}

@Composable
private fun LayoutLab(appearance: AppearanceSettings) {
    val lab = appearance.playerLab
    val preview = appearance::previewPlayerLab
    val change = appearance::changePlayerLab
    val done = { change(appearance.playerLab) }
    LabChoice("Layout", PlayerLayout.entries, lab.layout, ::playerLayoutLabel) { change(lab.copy(layout = it)) }
    if (!lab.new) return
    LabChoice("Lyrics while closed", ClosedLyrics.entries, lab.closed, ::closedLyricsLabel) { change(lab.copy(closed = it)) }
    if (lab.closed == ClosedLyrics.Tap || lab.closed == ClosedLyrics.Cover) {
        LabSlider("Cover text", "${lab.coverTextSp.roundToInt()} sp", lab.coverTextSp, COVER_TEXT_SP, { preview(lab.copy(coverTextSp = it)) }, done)
        LabSlider("Next line size", "${(lab.coverNextScale * 100).roundToInt()}%", lab.coverNextScale, COVER_NEXT_SCALE,
            { preview(lab.copy(coverNextScale = it)) }, done)
        LabSlider("Gap at the bottom", "${lab.coverGapDp.roundToInt()} dp", lab.coverGapDp, COVER_GAP_DP, { preview(lab.copy(coverGapDp = it)) }, done)
        LabSlider("Shadow", "${(lab.coverShadow * 100).roundToInt()}%", lab.coverShadow, 0f..1f, { preview(lab.copy(coverShadow = it)) }, done)
        LabChoice("Cover lines", (1..COVER_LINES_MAX).toList(), lab.coverLines, { it.toString() }) { change(lab.copy(coverLines = it)) }
        LabChoice("While swiping the cover", CoverSwipe.entries, lab.coverSwipe, ::coverSwipeLabel) { change(lab.copy(coverSwipe = it)) }
    }
    LabChoice("Under open lyrics", OpenLayout.entries, lab.lyricsOpen, ::openLayoutLabel) { change(lab.copy(lyricsOpen = it)) }
    LabChoice("Under Up next", OpenLayout.entries, lab.queueOpen, ::openLayoutLabel) { change(lab.copy(queueOpen = it)) }
    LabSwitch("Swipe to play next", lab.swipePlaysNext, supporting = "In Up next, swipe a song right") { change(lab.copy(swipePlaysNext = it)) }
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
            supporting = "Contour swell and ridge glow on kicks") { appearance.chooseBackdropBeatPulse(it) }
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
        LabSwitch("Focus zone", appearance.backdropFocusZone,
            supporting = "Softens lines behind text and seekbar") { appearance.chooseBackdropFocusZone(it) }
        LabSwitch("Soft line ink", appearance.backdropSoftInk,
            supporting = "Shifts line colour off primary controls") { appearance.chooseBackdropSoftInk(it) }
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

// Live macro intensity bar + kick punch dot so both beat layers can be checked against the song by eye.
@Composable
private fun BeatMeter() {
    ObserveBeatWhileStarted()
    val colors = MaterialTheme.colorScheme
    val envelope = remember { BeatEnvelope() }
    var punch by remember { mutableFloatStateOf(0f) }
    var macro by remember { mutableFloatStateOf(0f) }
    LaunchedEffect(Unit) {
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            val dt = (now - last) / 1_000_000_000f
            punch = envelope.step(PlaybackBeat.pulse(now), energy = 1f, dtSec = dt)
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
        Box(Modifier.size(8.dp).graphicsLayer {
            val p = punch
            alpha = 0.2f + 0.8f * p
            scaleX = 0.6f + 0.6f * p
            scaleY = scaleX
        }.background(colors.primary, CircleShape))
    }
}
