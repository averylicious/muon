package dev.avery.muon

import android.content.Context
import android.graphics.Canvas as AndroidCanvas
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint as AndroidPaint
import android.graphics.RuntimeShader
import android.graphics.Shader as AndroidShader
import android.os.Build
import android.provider.Settings
import androidx.annotation.RequiresApi
import androidx.compose.animation.Crossfade
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.graphics.shapes.Cubic
import androidx.graphics.shapes.Morph
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.acos
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// A resume or a long stall counts as this long, so the phase never leaps.
private const val BACKDROP_MAX_FRAME_SEC = 0.1f
// Two frames of a 120 Hz screen are longer than this and one is not, with room for uneven frame times.
internal const val HELD_FRAME_NANOS = 13_000_000L
internal const val BACKDROP_REST_ENERGY = 0.001f

/**
 * Energy is how fast the backdrop moves, 0 at rest to 1 while playing. Play reaches 1 in [playRiseSec]
 * regardless of [taperSec]; a pause reaches 0 in [taperSec], both along a half-cosine. [dtSec] is
 * clamped to 0..0.1 s.
 */
internal fun stepBackdropEnergy(energy: Float, playing: Boolean, dtSec: Float, taperSec: Float,
    playRiseSec: Float = BACKDROP_PLAY_RISE_DEFAULT_SEC): Float {
    val dt = dtSec.coerceIn(0f, BACKDROP_MAX_FRAME_SEC)
    if (dt == 0f) return energy
    val along = acos(1.0 - 2.0 * energy.coerceIn(0f, 1f)) / PI
    val next = if (playing) along + dt / playRiseSec.coerceAtLeast(BACKDROP_PLAY_RISE_MIN_SEC)
        else along - dt / taperSec.coerceAtLeast(BACKDROP_TAPER_MIN_SEC)
    val e = ((1.0 - cos(PI * next.coerceIn(0.0, 1.0))) / 2.0).toFloat()
    // Snapping only towards the destination: near the start the curve moves too little per frame to leave it.
    return when {
        playing && 1f - e < BACKDROP_REST_ENERGY -> 1f
        !playing && e < BACKDROP_REST_ENERGY -> 0f
        else -> e
    }
}

// Macro and tempo levels glide this long, so a pause, a resume or a jump in the song never moves the map in one frame.
private const val BACKDROP_LEVEL_GLIDE_SEC = 0.3f
// Until audio after a resume reaches the speaker the tap reads 0; the last levels hold that long at most.
private const val BACKDROP_HEARD_WARMUP_SEC = 0.8f

internal fun glideBackdropLevel(current: Float, target: Float, dtSec: Float): Float =
    current + (target - current) * (1f - exp(-dtSec.coerceIn(0f, BACKDROP_MAX_FRAME_SEC) / BACKDROP_LEVEL_GLIDE_SEC))

/** Target pace under beat speed: calm on whisper/slow songs, driving on fast/bassy ramps and drops. */
internal fun targetBackdropPace(macro: Float, punch: Float, speedReactive: Boolean, activity: Float = 1f): Float {
    if (!speedReactive) return 1f
    val m = macro.coerceIn(0f, 1f)
    val p = punch.coerceIn(0f, 1f)
    val a = activity.coerceIn(0f, 1f)
    val drive = m.pow(1.4f) * (0.45f + 0.75f * a) + 0.35f * a * a
    return BACKDROP_SPEED_CRUISE + BACKDROP_SPEED_MACRO * drive + BACKDROP_SPEED_PUNCH * p
}

/** Limits pace jumps to [BACKDROP_PACE_SLEW_PER_SEC] so transitions stay fluid rather than lurching. */
internal fun stepBackdropPace(current: Float, target: Float, dtSec: Float): Float {
    val maxStep = BACKDROP_PACE_SLEW_PER_SEC * dtSec.coerceIn(0f, BACKDROP_MAX_FRAME_SEC)
    return (target - current).coerceIn(-maxStep, maxStep) + current
}

/**
 * Seconds at full energy: accumulated in Double so long sessions never lose cruise step precision.
 */
internal fun advanceBackdropPhase(phase: Double, energy: Float, dtSec: Float, pace: Float = 1f): Double =
    phase + dtSec.coerceIn(0f, BACKDROP_MAX_FRAME_SEC).toDouble() * energy.coerceIn(0f, 1f) * pace.coerceAtLeast(0f)

internal const val BACKDROP_SPEED_CRUISE = 0.28f
internal const val BACKDROP_SPEED_MACRO = 1.55f
internal const val BACKDROP_SPEED_PUNCH = 0.75f
internal const val BACKDROP_PACE_SLEW_PER_SEC = 4.0f
internal const val BEAT_ATTACK_SEC = 0.025f
internal const val BEAT_DECAY_SEC = 0.18f
internal const val BEAT_GLIDE_SEC = 0.03f
private const val BACKDROP_BEAT_LIFT = 2.2f
private const val BACKDROP_BEAT_LIFT_MAX = 0.07f
private const val BACKDROP_PAUSE_DIM = 0.35f

/**
 * Proportional display smoother for kick punches: preserves the full 0..1 dynamic range (no binary floor),
 * rises over [BEAT_ATTACK_SEC] then [BEAT_GLIDE_SEC] so 120 Hz frames never pop, and glides back to rest
 * in [BEAT_DECAY_SEC] so each kick reads as a distinct breath.
 */
internal class BeatEnvelope(private val decaySec: Float = BEAT_DECAY_SEC, private val peak: Float = 1f) {
    private var rawValue = 0f
    private var shown = 0f

    fun step(pulse: Float, energy: Float, dtSec: Float): Float {
        val dt = dtSec.coerceIn(0f, BACKDROP_MAX_FRAME_SEC)
        val e = energy.coerceIn(0f, 1f)
        val p = pulse.coerceIn(0f, 1f)
        rawValue = if (e > 0f && p > rawValue) {
            rawValue + (p - rawValue) * (1f - exp(-dt / BEAT_ATTACK_SEC))
        } else if (rawValue > 0f) {
            val next = rawValue * exp(-dt / decaySec)
            if (next < BACKDROP_REST_ENERGY) 0f else next
        } else 0f
        val next = shown + (rawValue - shown) * (1f - exp(-dt / BEAT_GLIDE_SEC))
        shown = if (rawValue == 0f && next < BACKDROP_REST_ENERGY) 0f else next
        return (shown / peak).coerceAtMost(1f) * e
    }

    fun reset() {
        rawValue = 0f
        shown = 0f
    }
}

/**
 * [BeatEnvelope] for the hills, which answer the song's accents: only the start of a hit counts, sized against the
 * strongest of the last few seconds, so a kick stands out from the notes between, which still show, and settles
 * before the next one. Its soft run-up takes about [ACCENT_AHEAD_US], so it has to be fed that much early to peak
 * on the hit.
 */
internal class AccentEnvelope {
    private var heard = 0f
    private var target = 0f
    private var rising = 0f
    private var shown = 0f
    private var strongest = ACCENT_FLOOR

    fun step(pulse: Float, energy: Float, dtSec: Float): Float {
        val dt = dtSec.coerceIn(0f, BACKDROP_MAX_FRAME_SEC)
        val p = pulse.coerceIn(0f, 1f)
        strongest = maxOf(ACCENT_FLOOR, strongest * exp(-dt / ACCENT_MEMORY_SEC), p)
        // The detector's own release is too slow: a weaker note would ride on what is left of the kick before it.
        if (p > heard) {
            // A quiet passage's strongest hit still moves less than a loud one's.
            val loud = sqrt((strongest / ACCENT_FULL).coerceAtMost(1f))
            val size = ACCENT_LEAST + (1f - ACCENT_LEAST) * (p / strongest).pow(1.8f)
            // Squared below, for a quick fall that keeps the size.
            target = maxOf(target, sqrt(size * loud))
        } else target *= exp(-dt / ACCENT_DECAY_SEC)
        heard = p
        val glide = 1f - exp(-dt / ACCENT_GLIDE_SEC)
        rising += (target - rising) * glide
        shown += (rising - shown) * glide
        if (target < BACKDROP_REST_ENERGY && shown < BACKDROP_REST_ENERGY) { target = 0f; rising = 0f; shown = 0f }
        return (shown / ACCENT_PEAK).coerceAtMost(1f).pow(2) * energy.coerceIn(0f, 1f)
    }

    fun reset() {
        heard = 0f
        target = 0f
        rising = 0f
        shown = 0f
        strongest = ACCENT_FLOOR
    }
}

internal const val ACCENT_AHEAD_US = 100_000L
private const val ACCENT_DECAY_SEC = 0.05f
private const val ACCENT_GLIDE_SEC = 0.045f
private const val ACCENT_MEMORY_SEC = 3f
private const val ACCENT_FLOOR = 0.2f
private const val ACCENT_FULL = 0.5f
// The faintest hit's share of a full kick.
private const val ACCENT_LEAST = 0.15f
// The most the two glides leave of a full hit. Any lower, and steady kicks would flatten at the top and peak early.
private const val ACCENT_PEAK = 0.35f
/** As [ACCENT_AHEAD_US], for the shorter run-up of [BackdropClock.snap]. */
internal const val SNAP_AHEAD_US = 40_000L

/** Peaks at 1 for a full snap, which its two stages would leave at under a half. */
internal fun snapEnvelope() = BeatEnvelope(SNAP_RELEASE_SEC, peak = 0.45f)

/** Opacity of the lines and shapes: [energy] 1 while playing, easing to 0 over the pause taper. */
internal fun pauseVisibilityAlpha(energy: Float, fade: BackdropPauseFade): Float {
    val e = energy.coerceIn(0f, 1f)
    return when (fade) {
        BackdropPauseFade.Keep -> 1f
        BackdropPauseFade.Dim -> BACKDROP_PAUSE_DIM + (1f - BACKDROP_PAUSE_DIM) * e
        BackdropPauseFade.Hide -> e
    }
}

/** Blur radius over the lines and shapes: none while playing, growing to [maxDp] as a pause tapers [energy] to 0. */
internal fun pauseBlurDp(energy: Float, enabled: Boolean, maxDp: Float = BACKDROP_PAUSE_BLUR_DEFAULT_DP): Float =
    if (enabled) (1f - energy.coerceIn(0f, 1f)) * maxDp.coerceAtLeast(0f) else 0f

/** Contour opacity lifted proportionally by kick [punch] and song [macro] intensity without running away. */
internal fun beatContourOpacity(opacity: Float, punch: Float, macro: Float = 0f): Float {
    val lift = (0.6f * punch.coerceIn(0f, 1f) + 0.25f * macro.coerceIn(0f, 1f)).coerceIn(0f, 1f)
    return opacity + lift * min(opacity * BACKDROP_BEAT_LIFT, BACKDROP_BEAT_LIFT_MAX)
}

/** Saturating alpha for M3E shapes: scales across 3-30% without clipping beats flat. */
internal fun shapeLineAlpha(opacity: Float, overWash: Boolean, beat: Float, glow: Float, macro: Float = 0.5f): Float {
    val k = if (overWash) 7.8f else 6.8f
    val x = opacity.coerceAtLeast(0f) * (1f + 0.5f * beat.coerceIn(0f, 1f) + 0.35f * glow.coerceIn(0f, 1f) +
        0.2f * (macro.coerceIn(0f, 1f) - 0.5f))
    return (1f - exp(-k * x.coerceAtLeast(0f))).coerceIn(0f, 1f)
}

/** The tide is already a calm ground for the lower controls, and the lower blur would smear its edge. */
internal fun hasTide(style: BackdropStyle, shape: BackdropShape): Boolean =
    style == BackdropStyle.Shapes && shape == BackdropShape.Tide

/** Never [BackdropGround.Auto]: a clean tonal ground in dark mode, the cover's wash in light mode. */
internal fun resolveBackdropGround(ground: BackdropGround, dark: Boolean): BackdropGround = when (ground) {
    BackdropGround.Auto -> if (dark) BackdropGround.CleanTonal else BackdropGround.VibrantCover
    else -> ground
}

/** The mini player's container, so the player grows out of something already in Now Playing's colours. */
internal fun miniPlayerTint(colors: ColorScheme, vibrant: Boolean): Color =
    if (vibrant) lerp(lerp(colors.surfaceVariant, colors.secondaryContainer, 0.5f), colors.primaryContainer, 0.35f)
    else colors.surfaceVariant

/** Contour ink colour: [softInk] shifts lines off primary so seekbar, title and buttons stay distinct. */
internal fun backdropLineInk(colors: ColorScheme, softInk: Boolean): Color =
    if (softInk) lerp(colors.outline, colors.primary, 0.40f) else colors.primary

@Stable
internal class BackdropClock(energy: Float) {
    internal var phaseDouble = 0.0
    var phase by mutableFloatStateOf(0f)
    var energy by mutableFloatStateOf(energy)
    /** 0..1, kick punch scaled by [energy]. */
    var beat by mutableFloatStateOf(0f)
    /** 0..1, the hills' own kicks ([AccentEnvelope]). */
    var accent by mutableFloatStateOf(0f)
    /** 0..1, snares, claps and hats. */
    var snap by mutableFloatStateOf(0f)
    /** 0..1, slow musical intensity scaled by [energy] when beat reactive is on. */
    var macro by mutableFloatStateOf(0f)
    /** 0..1, punch component fed into speed/physics when [speedReactive] is on. */
    var beatSpeed = 0f
    /** 0..1, macro component fed into speed/physics when [speedReactive] is on. */
    var macroSpeed = 0f
    /** 0..1, onset-rate activity fed into speed/physics when [speedReactive] is on. */
    var activitySpeed = 0f
    var speedReactive = false
    /** Frame time of the latest [phase], for drawing that steps its own simulation. */
    var frameNanos = 0L
    // Kept across play and pause, so neither restarts the drift speed or drops the song's levels.
    internal var pace = 1f
    internal var heardMacro = 0f
    internal var heardActivity = 0f
    internal var glidedMacro = 0f
    internal var glidedActivity = 0f
}

// "Remove animations" sets the animator scale to 0.
internal fun systemAnimationsOn(context: Context): Boolean =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f

// The frame loop ends once paused and at rest, or at once with animations off, so a still backdrop
// costs no frames until Play.
@Composable
private fun rememberBackdropClock(playing: Boolean, taperSec: Float, playRiseSec: Float, beatReactive: Boolean,
    beatPulse: Boolean, beatSpeed: Boolean, smoother: Boolean): BackdropClock {
    val context = LocalContext.current
    val clock = remember { BackdropClock(if (playing) 1f else 0f) }
    val taper by rememberUpdatedState(taperSec)
    val rise by rememberUpdatedState(playRiseSec)
    val animate = remember(context) { systemAnimationsOn(context) }
    val listen = beatReactive && (beatPulse || beatSpeed) && playing && animate
    if (listen) ObserveBeatWhileStarted()
    val listening by rememberUpdatedState(listen)
    val pulsing by rememberUpdatedState(beatReactive && beatPulse)
    val surging by rememberUpdatedState(beatReactive && beatSpeed)
    val envelope = remember { BeatEnvelope() }
    val accents = remember { AccentEnvelope() }
    val snaps = remember { snapEnvelope() }
    val isPlaying by rememberUpdatedState(playing)
    val held by rememberUpdatedState(!smoothsBackdrop(smoother, rememberPowerSaveMode()))
    // One loop runs from Play until a pause comes to rest; Play and Pause in between only steer it, since
    // relaunching it holds the backdrop still for the frames a new effect takes to start.
    val running by remember { derivedStateOf { isPlaying || clock.energy > 0f } }
    LaunchedEffect(running, animate) {
        if (!running || !animate) return@LaunchedEffect
        var last = withFrameNanos { it }
        var heardFor = 0f
        while (isPlaying || clock.energy > 0f) {
            val now = withFrameNanos { it }
            if (held && now - last < HELD_FRAME_NANOS) continue
            val dt = (now - last) / 1_000_000_000f
            last = now
            clock.energy = stepBackdropEnergy(clock.energy, isPlaying, dt, taper, rise)
            val rawPunch = if (listening) PlaybackBeat.pulse(now) else 0f
            if (listening) {
                heardFor += dt
                val macro = PlaybackBeat.macro(now)
                if (macro > 0f || heardFor > BACKDROP_HEARD_WARMUP_SEC) {
                    clock.heardMacro = macro
                    clock.heardActivity = PlaybackBeat.activity(now)
                }
            } else heardFor = 0f
            // While paused the last heard levels hold and fade with energy instead of dropping to 0.
            clock.glidedMacro = glideBackdropLevel(clock.glidedMacro, clock.heardMacro, dt)
            clock.glidedActivity = glideBackdropLevel(clock.glidedActivity, clock.heardActivity, dt)
            val punchLevel = envelope.step(rawPunch, clock.energy, dt)
            val accentLevel = accents.step(if (listening) PlaybackBeat.pulse(now, ACCENT_AHEAD_US) else 0f, clock.energy, dt)
            val snapLevel = snaps.step(if (listening) PlaybackBeat.snap(now, SNAP_AHEAD_US) else 0f, clock.energy, dt)
            val macroLevel = clock.glidedMacro * clock.energy
            val activityLevel = clock.glidedActivity * clock.energy
            clock.beat = if (pulsing) punchLevel else 0f
            clock.accent = if (pulsing) accentLevel else 0f
            clock.snap = if (pulsing) snapLevel else 0f
            clock.macro = if (pulsing) macroLevel else 0f
            clock.beatSpeed = if (surging) punchLevel else 0f
            clock.macroSpeed = if (surging) macroLevel else 0f
            clock.activitySpeed = if (surging) activityLevel else 0f
            clock.speedReactive = surging
            clock.frameNanos = now
            val targetPace = targetBackdropPace(clock.macroSpeed, clock.beatSpeed, surging, clock.activitySpeed)
            clock.pace = stepBackdropPace(clock.pace, targetPace, dt)
            clock.phaseDouble = advanceBackdropPhase(clock.phaseDouble, clock.energy, dt, clock.pace)
            clock.phase = clock.phaseDouble.toFloat()
        }
        envelope.reset()
        accents.reset()
        snaps.reset()
        clock.beat = 0f
        clock.accent = 0f
        clock.snap = 0f
        clock.macro = 0f
        clock.beatSpeed = 0f
        clock.macroSpeed = 0f
        clock.activitySpeed = 0f
    }
    return clock
}

// The audio tap reads samples only while someone observes, so it lets go whenever the app is stopped.
@Composable
internal fun ObserveBeatWhileStarted() {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle) {
        var observing = false
        fun observe(on: Boolean) {
            if (on == observing) return
            observing = on
            if (on) PlaybackBeat.observe() else PlaybackBeat.release()
        }
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_START -> observe(true)
                Lifecycle.Event.ON_STOP -> observe(false)
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        observe(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))
        onDispose {
            lifecycle.removeObserver(observer)
            observe(false)
        }
    }
}

/** [NowPlayingBackdrop] as it is set up in [appearance]. */
@Composable
internal fun PlayerBackdrop(appearance: AppearanceSettings, url: String?, playing: Boolean, modifier: Modifier = Modifier, style: BackdropStyle = appearance.backdropStyle,
    lowerBlur: Boolean = appearance.backdropLowerBlur, readingView: Boolean = false, coverPlace: () -> Rect?) =
    NowPlayingBackdrop(url, style, appearance.backdropGround, appearance.backdropOpacity, appearance.backdropTaperSec, appearance.backdropPlayRiseSec,
        appearance.backdropBeatReactive, appearance.backdropBeatPulse, appearance.backdropBeatSpeed, appearance.backdropPauseFade,
        appearance.backdropPauseBlur, appearance.backdropPauseBlurDp, playing, modifier, focusZone = appearance.backdropFocusZone,
        softInk = appearance.backdropSoftInk, lowerBlur = lowerBlur, readingView = readingView, shape = appearance.backdropShape,
        hills = appearance.hillLook, smoother = appearance.smootherBackdrop, coverPlace = coverPlace)

/**
 * Full-screen Now Playing's ground. Pure black stays still and bare; with Blur off no cover is drawn,
 * so Static shows nothing and the other styles the tonal ground.
 */
@Composable
internal fun NowPlayingBackdrop(url: String?, style: BackdropStyle, ground: BackdropGround, opacity: Float,
    taperSec: Float, playRiseSec: Float, beatReactive: Boolean, beatPulse: Boolean,
    beatSpeed: Boolean, pauseFade: BackdropPauseFade, pauseBlur: Boolean, pauseBlurDp: Float, playing: Boolean,
    modifier: Modifier = Modifier, focusZone: Boolean = false, softInk: Boolean = false,
    lowerBlur: Boolean = false, readingView: Boolean = false, shape: BackdropShape = BackdropShape.Outline,
    hills: HillLook = HillLook(), smoother: Boolean = false, coverPlace: () -> Rect? = { null }) {
    val colors = MaterialTheme.colorScheme
    if (colors.background == Color.Black) return
    val cover = showCoverBackdrop(Expressive.blur, colors.background)
    if (style == BackdropStyle.Static) {
        if (cover) CoverBackdrop(url, modifier)
        return
    }
    val dark = colors.background.luminance() < 0.5f
    val clock = rememberBackdropClock(playing, taperSec, playRiseSec, beatReactive, beatPulse, beatSpeed, smoother)
    val washed = cover && resolveBackdropGround(ground, dark) == BackdropGround.VibrantCover
    val lineInk = backdropLineInk(colors, softInk)
    Box(modifier.fillMaxSize().clearAndSetSemantics {}) {
        if (washed) CoverWash(url, dark, clock)
        // The hills light their own ground.
        else if (style != BackdropStyle.Hills) TonalGround(colors)
        PauseLayer(clock, pauseFade, pauseBlur, pauseBlurDp) {
            when (style) {
                BackdropStyle.Topographic -> Contours(clock, lineInk, opacity, focusZone, readingView)
                BackdropStyle.Shapes -> when (shape) {
                    BackdropShape.Filled, BackdropShape.Outline -> LivingShapes(clock, colors, opacity, overWash = washed,
                        focusZone = focusZone, softInk = softInk, readingView = readingView,
                        filled = shape == BackdropShape.Filled)
                    BackdropShape.Big, BackdropShape.Tide -> BigShape(clock, colors, opacity, overWash = washed,
                        tide = shape == BackdropShape.Tide)
                }
                BackdropStyle.Hills -> HillBackdrop(clock, colors, hills, opacity, overWash = washed, softInk = softInk,
                    pulsing = beatReactive && beatPulse, reading = readingView, cover = coverPlace)
                BackdropStyle.Static -> Unit
            }
        }
        if (lowerBlur && !hasTide(style, shape) && backdropOnThisPhone && Expressive.blur) {
            Spacer(Modifier.align(Alignment.BottomCenter).fillMaxWidth().fillMaxHeight(0.46f)
                .fadedBackdropBlur(8.dp, holdUntil = 0.55f, enabled = true, fromBottom = true))
        }
    }
}

// Read in the layer block, so a pause fades and softens the lines without recomposing; while playing
// there is no blur pass at all. The ground under them stays solid.
@Composable
private fun PauseLayer(clock: BackdropClock, fade: BackdropPauseFade, blur: Boolean, blurDp: Float,
    content: @Composable () -> Unit) {
    Box(Modifier.fillMaxSize().graphicsLayer {
        val energy = clock.energy
        alpha = pauseVisibilityAlpha(energy, fade)
        val soften = blur && Expressive.blur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
        val radius = pauseBlurDp(energy, soften, blurDp).dp.toPx()
        renderEffect = if (radius < 0.5f) null else BlurEffect(radius, radius, TileMode.Clamp)
    }) { content() }
}

@Composable
private fun TonalGround(colors: ColorScheme) {
    val glow = colors.primaryContainer.copy(alpha = 0.28f)
    Spacer(Modifier.fillMaxSize().drawBehind {
        drawRect(Brush.verticalGradient(0f to glow, 0.65f to Color.Transparent))
    })
}

// Moved by layer properties alone, so nothing is blurred again and nothing recomposes as it moves.
@Composable
private fun CoverWash(url: String?, dark: Boolean, clock: BackdropClock) {
    val image = rememberCoverWash(url, vibrant = true, dark = dark)
    val scrim = MaterialTheme.colorScheme.background.copy(alpha = vibrantScrimAlpha(dark))
    Crossfade(image, animationSpec = motionAmbient(), label = "cover wash") { shown ->
        if (shown != null) BoxWithConstraints(Modifier.fillMaxSize()) {
            // Past the screen's diagonal, so turning never brings a corner into view.
            val side = (hypot(maxWidth.value, maxHeight.value) * 1.15f).dp
            WashLayer(shown, side) {
                val t = clock.phase
                val drift = size.width * 0.04f
                rotationZ = t * 1.2f
                translationX = cos(t * 0.21f) * drift
                translationY = sin(t * 0.17f) * drift
                val breathe = 1f + (0.025f + 0.03f * clock.macro) * sin(t * 0.3f) + 0.012f * clock.beat
                scaleX = breathe
                scaleY = breathe
            }
        }
    }
    Box(Modifier.fillMaxSize().background(scrim))
}

@Composable
private fun WashLayer(image: ImageBitmap, side: Dp, motion: GraphicsLayerScope.() -> Unit) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Image(image, contentDescription = null, contentScale = ContentScale.FillBounds,
            filterQuality = FilterQuality.High, modifier = Modifier.requiredSize(side).graphicsLayer(motion))
    }
}

// Contour lines need RuntimeShader; before Android 13 the ground shows alone.
@Composable
private fun Contours(clock: BackdropClock, line: Color, opacity: Float, focusZone: Boolean, readingView: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) TopoContours(clock, line, opacity, focusZone, readingView)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun TopoContours(clock: BackdropClock, line: Color, opacity: Float, focusZone: Boolean, readingView: Boolean) {
    // A shader the device's compiler rejects leaves the ground bare rather than crashing the player.
    val shader = remember { runCatching { RuntimeShader(TOPO_SHADER) }.getOrNull() } ?: return
    val brush = remember(shader) { ShaderBrush(shader) }
    val field = remember { TopoFieldBuffer() }
    DisposableEffect(field) { onDispose { field.release() } }
    Spacer(Modifier.fillMaxSize().drawWithCache {
        shader.setFloatUniform("uHalfRes", 0.5f * size.width, 0.5f * size.height)
        shader.setFloatUniform("uDensity", density)
        shader.setFloatUniform("uInvHeight", 1f / max(size.height, 1f))
        shader.setFloatUniform("uInvStep", 1f / TOPO_GRID_STEP)
        onDrawBehind {
            if (size.width <= 0f || size.height <= 0f) return@onDrawBehind
            val phase = clock.phase
            val punch = clock.beat.coerceIn(0f, 1f)
            val macro = clock.macro.coerceIn(0f, 1f)
            val t = phase * 0.08f
            val unit = 3.2f * (1f - 0.04f * macro) / min(size.width, size.height)
            val q2Scale = TOPO_Q2_FREQ * unit
            field.bind(shader, size.width, size.height, t)
            shader.setFloatUniform("uQ2Scale", q2Scale)
            shader.setFloatUniform("uSlopeScale", 6f * q2Scale)
            shader.setFloatUniform("uVOffset", 0.22f * punch + 0.25f * macro)
            shader.setFloatUniform("uWidth", (0.55f + 0.45f * macro) * density, (0.95f + 1.00f * macro + 0.70f * punch) * density)
            shader.setFloatUniform("uAlpha", 1.6f + 0.5f * macro, 3.0f + 0.6f * macro + 2.2f * punch)
            shader.setFloatUniform("uFocus", if (focusZone) 1f else 0f)
            if (readingView) shader.setFloatUniform("uQuiet", 0.11f, 0.18f, 0.84f, 0.94f)
            else shader.setFloatUniform("uQuiet", 0.50f, 0.61f, 0.84f, 0.96f)
            val mStep = TOPO_MARK_SCALE * unit
            shader.setFloatUniform("uMarkXform", mStep, 0.35f * t * TOPO_MARK_SCALE, -0.2f * t * TOPO_MARK_SCALE, 1f / mStep)
            shader.setFloatUniform("uMarkMargin", 0.28f + 5.0f * density * mStep)
            shader.setFloatUniform("uMarkGain", 0.55f + 0.45f * punch)
            shader.setFloatUniform("uOpacity", beatContourOpacity(opacity, punch, macro) * line.alpha)
            shader.setFloatUniform("uLineColor", line.red, line.green, line.blue)
            drawRect(brush)
        }
    })
}

internal const val TOPO_GRID_STEP = 0.12f
internal const val TOPO_OCT1_STEP = 0.06f
private const val TOPO_FREQ = 0.59f
private const val TOPO_OCT2_MULT = 2.03f
private const val TOPO_Q2_FREQ = TOPO_FREQ * TOPO_OCT2_MULT
private const val TOPO_INV_OCT2 = 1f / TOPO_OCT2_MULT
private const val TOPO_AMP = 0.376f
private const val TOPO_MARK_SCALE = TOPO_FREQ * 1.45f
private const val TOPO_OCTAVE_STRIDE = 3

private fun topoMod289(x: Float): Float = x - floor(x * (1f / 289f)) * 289f
private fun topoPermute(x: Float): Float = topoMod289(((x * 34f) + 10f) * x)

/** Evaluates Ashima 2D simplex noise value and exact partial derivatives `(v, dv/dx, dv/dy)` into [out]. */
internal fun evalTopoSimplexGrad(vx: Float, vy: Float, out: FloatArray) {
    val sk = (vx + vy) * 0.366025403784439f
    val ix0 = floor(vx + sk)
    val iy0 = floor(vy + sk)
    val un = (ix0 + iy0) * 0.211324865405187f
    val x0x = vx - ix0 + un
    val x0y = vy - iy0 + un
    val i1x = if (x0x > x0y) 1f else 0f
    val i1y = 1f - i1x
    val x1x = x0x + 0.211324865405187f - i1x
    val x1y = x0y + 0.211324865405187f - i1y
    val x2x = x0x - 0.577350269189626f
    val x2y = x0y - 0.577350269189626f
    val ix = topoMod289(ix0)
    val iy = topoMod289(iy0)
    var valSum = 0f
    var dxSum = 0f
    var dySum = 0f
    for (k in 0..2) {
        val x = when (k) { 0 -> x0x; 1 -> x1x; else -> x2x }
        val y = when (k) { 0 -> x0y; 1 -> x1y; else -> x2y }
        val m = 0.5f - (x * x + y * y)
        if (m <= 0f) continue
        val ox = when (k) { 0 -> 0f; 1 -> i1x; else -> 1f }
        val oy = when (k) { 0 -> 0f; 1 -> i1y; else -> 1f }
        val p = topoPermute(topoPermute(iy + oy) + ix + ox)
        val frac = p * 0.024390243902439f
        val xx = 2f * (frac - floor(frac)) - 1f
        val h = abs(xx) - 0.5f
        val a = xx - floor(xx + 0.5f)
        val norm = 1.79284291400159f - 0.85373472095314f * (a * a + h * h)
        val m2 = m * m
        val m3 = m2 * m
        val m4 = m2 * m2
        val g = a * x + h * y
        val nm4 = norm * m4
        val n8m3g = -8f * norm * m3 * g
        valSum += nm4 * g
        dxSum += nm4 * a + n8m3g * x
        dySum += nm4 * h + n8m3g * y
    }
    out[0] = 130f * valSum
    out[1] = 130f * dxSum
    out[2] = 130f * dySum
}

// World-anchored cache of one static simplex octave `(amp * v, amp * step * dv/dx, amp * step * dv/dy)`.
private class TopoOctaveCache(val step: Float, private val amp: Float) {
    var gw = 0
        private set
    var gh = 0
        private set
    var originCellX = 0
        private set
    var originCellY = 0
        private set
    var data = FloatArray(0)
        private set
    var lastEvaluatedCells = 0
        private set
    private val tmp = FloatArray(3)
    private var initialized = false

    val originX: Float get() = originCellX * step
    val originY: Float get() = originCellY * step

    fun update(needW: Int, needH: Int, cellX: Int, cellY: Int): Boolean {
        val resized = !initialized || needW != gw || needH != gh
        lastEvaluatedCells = 0
        if (resized) {
            gw = needW
            gh = needH
            data = FloatArray(gw * gh * TOPO_OCTAVE_STRIDE)
            originCellX = cellX
            originCellY = cellY
            initialized = true
            fill(0, gw, 0, gh)
        } else {
            val dx = cellX - originCellX
            val dy = cellY - originCellY
            if (dx != 0 || dy != 0) {
                originCellX = cellX
                originCellY = cellY
                if (abs(dx) >= gw || abs(dy) >= gh) {
                    fill(0, gw, 0, gh)
                } else {
                    shiftFloatGrid(data, gw, gh, TOPO_OCTAVE_STRIDE, dx, dy)
                    if (dy > 0) fill(0, gw, gh - dy, gh)
                    else if (dy < 0) fill(0, gw, 0, -dy)
                    val yStart = max(0, -dy)
                    val yEnd = gh - max(0, dy)
                    if (dx > 0) fill(gw - dx, gw, yStart, yEnd)
                    else if (dx < 0) fill(0, -dx, yStart, yEnd)
                }
            }
        }
        return resized
    }

    private fun fill(xStart: Int, xEnd: Int, yStart: Int, yEnd: Int) {
        val d = data
        val t = tmp
        val dScale = amp * step
        for (gy in yStart until yEnd) {
            // From the cell's own number, so it comes out the same whichever origin it is worked out from.
            val qy = (originCellY + gy) * step
            var p = (gy * gw + xStart) * TOPO_OCTAVE_STRIDE
            for (gx in xStart until xEnd) {
                evalTopoSimplexGrad((originCellX + gx) * step, qy, t)
                d[p] = amp * t[0]
                d[p + 1] = dScale * t[1]
                d[p + 2] = dScale * t[2]
                p += TOPO_OCTAVE_STRIDE
            }
        }
        lastEvaluatedCells += (xEnd - xStart) * (yEnd - yStart)
    }
}

/**
 * Dual-octave world-anchored Hermite grid for Topo: caches both static simplex octaves across cell
 * shifts so steady frames do zero noise evaluations, then combines them into one RGBA_F16 Hermite grid.
 */
internal class TopoFieldGrid(val step: Float = TOPO_GRID_STEP, val oct1Step: Float = TOPO_OCT1_STEP) {
    private val oct1 = TopoOctaveCache(oct1Step, TOPO_AMP)
    private val oct2 = TopoOctaveCache(step, TOPO_AMP * 0.5f)
    var shorts = ShortArray(0)
        private set
    private var colIx = IntArray(0)
    private var colBu0 = FloatArray(0)
    private var colBu1 = FloatArray(0)
    private var colBu2 = FloatArray(0)
    private var colBu3 = FloatArray(0)
    private var colDbu0 = FloatArray(0)
    private var colDbu1 = FloatArray(0)
    private var colDbu2 = FloatArray(0)
    private var colDbu3 = FloatArray(0)

    val gw: Int get() = oct2.gw
    val gh: Int get() = oct2.gh
    val originCellX: Int get() = oct2.originCellX
    val originCellY: Int get() = oct2.originCellY
    val originX: Float get() = oct2.originX
    val originY: Float get() = oct2.originY
    /** Cells whose simplex noise was computed on the latest [update] call across both octaves (for tests). */
    val lastEvaluatedCells: Int get() = oct1.lastEvaluatedCells + oct2.lastEvaluatedCells

    fun update(widthPx: Float, heightPx: Float, t: Float): Boolean {
        val minDim = min(widthPx, heightPx)
        if (minDim <= 0f) return false
        val rx2 = TOPO_Q2_FREQ * 1.6f * (widthPx / minDim)
        val ry2 = TOPO_Q2_FREQ * 1.6f * (heightPx / minDim)
        val c2x = TOPO_FREQ * (7.3f - 0.25f * t)
        val c2y = TOPO_FREQ * (1.7f + 0.3f * t)
        val needW2 = ceil(2f * rx2 / step).toInt() + 4
        val needH2 = ceil(2f * ry2 / step).toInt() + 4
        val cellX2 = floor((c2x - rx2) / step).toInt() - 1
        val cellY2 = floor((c2y - ry2) / step).toInt() - 1
        val resized = oct2.update(needW2, needH2, cellX2, cellY2)
        if (resized) {
            shorts = ShortArray(gw * gh * 4)
            colIx = IntArray(gw)
            colBu0 = FloatArray(gw)
            colBu1 = FloatArray(gw)
            colBu2 = FloatArray(gw)
            colBu3 = FloatArray(gw)
            colDbu0 = FloatArray(gw)
            colDbu1 = FloatArray(gw)
            colDbu2 = FloatArray(gw)
            colDbu3 = FloatArray(gw)
        }
        val d12x = TOPO_FREQ * 0.35f * t - c2x * TOPO_INV_OCT2
        val d12y = -TOPO_FREQ * 0.2f * t - c2y * TOPO_INV_OCT2
        val minQ1x = oct2.originX * TOPO_INV_OCT2 + d12x
        val minQ1y = oct2.originY * TOPO_INV_OCT2 + d12y
        val spanQ1x = (gw - 1) * step * TOPO_INV_OCT2
        val spanQ1y = (gh - 1) * step * TOPO_INV_OCT2
        val needW1 = ceil(spanQ1x / oct1Step).toInt() + 4
        val needH1 = ceil(spanQ1y / oct1Step).toInt() + 4
        val cellX1 = floor(minQ1x / oct1Step).toInt() - 1
        val cellY1 = floor(minQ1y / oct1Step).toInt() - 1
        oct1.update(needW1, needH1, cellX1, cellY1)
        pack(minQ1x, minQ1y)
        return resized
    }

    private fun pack(minQ1x: Float, minQ1y: Float) {
        val invStep1 = 1f / oct1Step
        val du = step * TOPO_INV_OCT2 * invStep1
        val startU = (minQ1x - oct1.originX) * invStep1
        val startV = (minQ1y - oct1.originY) * invStep1
        val w = gw
        val h = gh
        val ixArr = colIx
        val bu0Arr = colBu0; val bu1Arr = colBu1; val bu2Arr = colBu2; val bu3Arr = colBu3
        val dbu0Arr = colDbu0; val dbu1Arr = colDbu1; val dbu2Arr = colDbu2; val dbu3Arr = colDbu3
        for (gx in 0 until w) {
            val ug = startU + gx * du
            val ix = floor(ug).toInt()
            val fu = ug - ix
            val fu2 = fu * fu
            ixArr[gx] = ix * TOPO_OCTAVE_STRIDE
            bu0Arr[gx] = (2f * fu - 3f) * fu2 + 1f
            bu1Arr[gx] = (3f - 2f * fu) * fu2
            bu2Arr[gx] = ((fu - 2f) * fu + 1f) * fu
            bu3Arr[gx] = (fu - 1f) * fu2
            val d0 = 6f * fu * (fu - 1f)
            dbu0Arr[gx] = d0
            dbu1Arr[gx] = -d0
            dbu2Arr[gx] = (3f * fu - 4f) * fu + 1f
            dbu3Arr[gx] = (3f * fu - 2f) * fu
        }
        val o1 = oct1.data
        val o2 = oct2.data
        val out = shorts
        val o1RowStride = oct1.gw * TOPO_OCTAVE_STRIDE
        var p2 = 0
        var sIdx = 0
        for (gy in 0 until h) {
            val vg = startV + gy * du
            val iy = floor(vg).toInt()
            val fv = vg - iy
            val fv2 = fv * fv
            val bv0 = (2f * fv - 3f) * fv2 + 1f
            val bv1 = (3f - 2f * fv) * fv2
            val bv2 = ((fv - 2f) * fv + 1f) * fv
            val bv3 = (fv - 1f) * fv2
            val dbv0 = 6f * fv * (fv - 1f)
            val dbv1 = -dbv0
            val dbv2 = (3f * fv - 4f) * fv + 1f
            val dbv3 = (3f * fv - 2f) * fv
            val row0 = iy * o1RowStride
            val row1 = row0 + o1RowStride
            for (gx in 0 until w) {
                val col = ixArr[gx]
                val i00 = row0 + col
                val i10 = i00 + TOPO_OCTAVE_STRIDE
                val i01 = row1 + col
                val i11 = i01 + TOPO_OCTAVE_STRIDE
                val bu0 = bu0Arr[gx]; val bu1 = bu1Arr[gx]; val bu2 = bu2Arr[gx]; val bu3 = bu3Arr[gx]
                val dbu0 = dbu0Arr[gx]; val dbu1 = dbu1Arr[gx]; val dbu2 = dbu2Arr[gx]; val dbu3 = dbu3Arr[gx]
                val f00 = o1[i00]; val fx00 = o1[i00 + 1]; val fy00 = o1[i00 + 2]
                val f10 = o1[i10]; val fx10 = o1[i10 + 1]; val fy10 = o1[i10 + 2]
                val f01 = o1[i01]; val fx01 = o1[i01 + 1]; val fy01 = o1[i01 + 2]
                val f11 = o1[i11]; val fx11 = o1[i11 + 1]; val fy11 = o1[i11 + 2]
                val r0 = bu0 * f00 + bu1 * f10 + bu2 * fx00 + bu3 * fx10
                val r1 = bu0 * f01 + bu1 * f11 + bu2 * fx01 + bu3 * fx11
                val dy0 = bu0 * fy00 + bu1 * fy10
                val dy1 = bu0 * fy01 + bu1 * fy11
                val v1 = bv0 * r0 + bv1 * r1 + bv2 * dy0 + bv3 * dy1
                val dr0 = dbu0 * f00 + dbu1 * f10 + dbu2 * fx00 + dbu3 * fx10
                val dr1 = dbu0 * f01 + dbu1 * f11 + dbu2 * fx01 + dbu3 * fx11
                val ddy0 = dbu0 * fy00 + dbu1 * fy10
                val ddy1 = dbu0 * fy01 + dbu1 * fy11
                val dx1 = (bv0 * dr0 + bv1 * dr1 + bv2 * ddy0 + bv3 * ddy1) * du
                val dy1v = (dbv0 * r0 + dbv1 * r1 + dbv2 * dy0 + dbv3 * dy1) * du
                val hv = v1 + o2[p2]
                val hx = dx1 + o2[p2 + 1]
                val hy = dy1v + o2[p2 + 2]
                packHermiteShorts(out, sIdx, 0.5f + 0.25f * hv, 0.5f + 0.5f * hx, 0.5f + 0.5f * hy)
                p2 += TOPO_OCTAVE_STRIDE
                sIdx += 4
            }
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class TopoFieldBuffer {
    private val grid = TopoFieldGrid()
    private val ring = FieldBitmapRing()
    private var lastWidth = Float.NaN
    private var lastHeight = Float.NaN
    private var lastT = Float.NaN

    fun bind(shader: RuntimeShader, widthPx: Float, heightPx: Float, t: Float) {
        if (!ring.ready || widthPx != lastWidth || heightPx != lastHeight || t != lastT) {
            grid.update(widthPx, heightPx, t)
            ring.upload(shader, "uField", grid.gw, grid.gh, grid.shorts)
            lastWidth = widthPx
            lastHeight = heightPx
            lastT = t
        }
        val c2x = TOPO_FREQ * (7.3f - 0.25f * t)
        val c2y = TOPO_FREQ * (1.7f + 0.3f * t)
        shader.setFloatUniform("uQ2Offset", c2x - grid.originX, c2y - grid.originY)
    }

    fun release() = ring.release()
}

// Reconstructs the two-octave simplex field via bicubic Hermite from uField, plus guarded cartographic marks.
internal const val TOPO_SHADER = """
uniform float2 uHalfRes;
uniform half uDensity;
uniform float uInvHeight;
uniform float uInvStep;
uniform float uQ2Scale;
uniform float2 uQ2Offset;
uniform float uSlopeScale;
uniform float uVOffset;
uniform half2 uWidth;
uniform half2 uAlpha;
uniform half uFocus;
uniform half4 uQuiet;
uniform float4 uMarkXform;
uniform float uMarkMargin;
uniform half uMarkGain;
uniform half uOpacity;
uniform half3 uLineColor;
uniform shader uField;
$FIELD_HERMITE_AGSL
float mod289(float x) { return x - floor(x * (1.0 / 289.0)) * 289.0; }
float permute(float x) { return mod289(((x * 34.0) + 10.0) * x); }

half4 main(float2 fragCoord) {
    float2 rel = fragCoord - uHalfRes;
    float3 fld = fieldHermite((rel * uQ2Scale + uQ2Offset) * uInvStep, uInvStep);
    float v = fld.x * 6.0 + uVOffset;
    float slope = max(length(fld.yz) * uSlopeScale, 0.0001);
    half gap = half(min((0.5 - abs(fract(v) - 0.5)) / slope, 64.0));
    float k = floor(v + 0.5);
    half major = half(step(k - 4.0 * floor(k * 0.25), 0.5));
    half yn = half(fragCoord.y * uInvHeight);
    half quiet = uFocus * smoothstep(uQuiet.x, uQuiet.y, yn) * (half(1.0) - smoothstep(uQuiet.z, uQuiet.w, yn));
    half width = mix(uWidth.x, uWidth.y, major);
    half feather = mix(half(0.5), half(3.2) * uDensity, quiet);
    half ink = half(1.0) - smoothstep(half(0.5) * width - feather, half(0.5) * width + feather, gap);
    half contourAlpha = ink * mix(uAlpha.x, uAlpha.y, major);
    // Drifting cartographic + crosshairs and micro-squares anchored to octave 1 terrain cells.
    float2 g = rel * uMarkXform.x + uMarkXform.yz;
    float2 cell = floor(g);
    float2 local = g - cell;
    half markAlpha = half(0.0);
    if (max(abs(local.x - 0.5), abs(local.y - 0.5)) < uMarkMargin) {
        float ch2 = permute(permute(mod289(cell.y + 29.0)) + mod289(cell.x + 19.0));
        float rz = fract(ch2 * 0.024390243902439);
        if (rz <= 0.36) {
            float ch0 = permute(permute(mod289(cell.y)) + mod289(cell.x));
            float ch1 = permute(permute(mod289(cell.y + 13.0)) + mod289(cell.x + 7.0));
            float2 rxy = fract(float2(ch0, ch1) * 0.024390243902439);
            half2 dPx = half2(abs(local - (0.22 + 0.56 * rxy)) * uMarkXform.w);
            half arm = max(dPx.x, dPx.y);
            half bar = min(dPx.x, dPx.y);
            half cross = half(step(rz, 0.20)) * (half(1.0) - smoothstep(half(0.55) * uDensity, half(1.05) * uDensity, bar))
                * (half(1.0) - smoothstep(half(4.2) * uDensity, half(4.9) * uDensity, arm));
            half sq = half(step(0.20, rz)) * (half(1.0) - smoothstep(half(1.1) * uDensity, half(1.6) * uDensity, arm));
            markAlpha = max(cross * half(1.85), sq * half(1.35)) * uMarkGain;
        }
    }
    half focusGain = mix(half(1.0), half(0.34), quiet);
    half alpha = clamp(max(contourAlpha, markAlpha) * uOpacity * focusGain, half(0.0), half(1.0));
    return half4(uLineColor * alpha, alpha);
}
"""

// Pairs for welcomeBodies(), in its order: each outline morphs to its partner on a bump and back on the
// next. The great circle stays a circle.
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
internal fun welcomeMorphs(): Array<Morph> = arrayOf(
    Morph(MaterialShapes.Cookie12Sided, MaterialShapes.Cookie9Sided),
    Morph(MaterialShapes.Circle, MaterialShapes.Circle),
    Morph(MaterialShapes.Clover8Leaf, MaterialShapes.Clover4Leaf),
    Morph(MaterialShapes.SoftBurst, MaterialShapes.Flower),
)

// A bump squeezes the outline inward and it springs back: never past the bound the field keeps clear.
private const val SHAPE_BUMP_SQUEEZE = 0.02f
private const val SHAPE_CIRCLE_BODY = 1
private const val SHAPE_AA_FEATHER_PX = 0.55f
private const val SHAPE_CURVE_TOLERANCE_PX = 0.1f
// Stroke builds 4 vertices per contour point and drawVertices indices are signed 16-bit shorts.
private const val SHAPE_MAX_POINTS = Short.MAX_VALUE / 4

private val ShapeStrokeThin = 1.5.dp
private val ShapeStrokeBold = 2.2.dp

/**
 * Closed unit-box contour sampled from a [Morph] with preallocated AA triangle buffers for GPU
 * `Canvas.drawVertices`, avoiding per-frame CPU path mask rasterization and texture uploads.
 */
internal class ShapeContourMesh {
    var count = 0
        private set
    var starShaped = false
        private set
    var vertFloatCount = 0
        private set
    var indexCount = 0
        private set
    var px = FloatArray(0)
        private set
    var py = FloatArray(0)
        private set
    var nx = FloatArray(0)
        private set
    var ny = FloatArray(0)
        private set
    var verts = FloatArray(0)
        private set
    var colors = IntArray(0)
        private set
    var indices = ShortArray(0)
        private set

    private var indexCountFor = -1
    private var indexForFill = false

    private fun cubicSegments(c: Cubic, invTol: Float): Int {
        // Wang's bound: uniform t-steps stay within 3 / (4 * k^2) * max(|P0 - 2P1 + P2|, |P1 - 2P2 + P3|).
        val ax = c.anchor0X - 2f * c.control0X + c.control1X
        val ay = c.anchor0Y - 2f * c.control0Y + c.control1Y
        val bx = c.control0X - 2f * c.control1X + c.anchor1X
        val by = c.control0Y - 2f * c.control1Y + c.anchor1Y
        val bound = max(hypot(ax, ay), hypot(bx, by))
        return ceil(sqrt(0.75f * bound * invTol)).toInt().coerceAtLeast(1)
    }

    fun sample(cubics: List<Cubic>, sidePx: Float, maxErrorPx: Float = SHAPE_CURVE_TOLERANCE_PX) {
        if (cubics.isEmpty()) {
            count = 0
            starShaped = false
            return
        }
        var invTol = sidePx.coerceAtLeast(1f) / maxErrorPx.coerceAtLeast(1e-3f)
        var total = 0
        for (i in cubics.indices) total += cubicSegments(cubics[i], invTol)
        if (total > SHAPE_MAX_POINTS) {
            // Raise tolerance uniformly so the whole closed loop stays inside 16-bit stroke indices.
            val shrink = SHAPE_MAX_POINTS.toFloat() / total
            invTol *= shrink * shrink * 0.9f
            total = 0
            for (i in cubics.indices) total += cubicSegments(cubics[i], invTol)
        }
        val cap = minOf(total, SHAPE_MAX_POINTS)
        if (px.size < cap) {
            px = FloatArray(cap)
            py = FloatArray(cap)
            nx = FloatArray(cap)
            ny = FloatArray(cap)
        }
        var n = 0
        for (i in cubics.indices) {
            val c = cubics[i]
            val segs = cubicSegments(c, invTol)
            val invSegs = 1f / segs
            for (s in 0 until segs) {
                val t = s * invSegs
                val u = 1f - t
                val a = u * u * u
                val b = 3f * u * u * t
                val d = 3f * u * t * t
                val e = t * t * t
                val x = a * c.anchor0X + b * c.control0X + d * c.control1X + e * c.anchor1X - 0.5f
                val y = a * c.anchor0Y + b * c.control0Y + d * c.control1Y + e * c.anchor1Y - 0.5f
                if (n > 0 && abs(x - px[n - 1]) < 1e-5f && abs(y - py[n - 1]) < 1e-5f) continue
                if (n < cap) {
                    px[n] = x
                    py[n] = y
                    n++
                }
            }
        }
        while (n > 2 && abs(px[n - 1] - px[0]) < 1e-5f && abs(py[n - 1] - py[0]) < 1e-5f) n--
        count = n
        if (n < 3) {
            starShaped = false
            return
        }
        var area2 = 0f
        for (i in 0 until n) {
            val j = if (i + 1 == n) 0 else i + 1
            area2 += px[i] * py[j] - px[j] * py[i]
        }
        val sign = if (area2 >= 0f) 1f else -1f
        var star = abs(area2) > 1e-4f
        for (i in 0 until n) {
            val prev = if (i == 0) n - 1 else i - 1
            val next = if (i + 1 == n) 0 else i + 1
            if (star && (px[i] * py[next] - py[i] * px[next]) * sign <= 1e-6f) star = false
            val dx0 = px[i] - px[prev]
            val dy0 = py[i] - py[prev]
            val len0 = hypot(dx0, dy0).coerceAtLeast(1e-6f)
            val n0x = sign * dy0 / len0
            val n0y = -sign * dx0 / len0
            val dx1 = px[next] - px[i]
            val dy1 = py[next] - py[i]
            val len1 = hypot(dx1, dy1).coerceAtLeast(1e-6f)
            val n1x = sign * dy1 / len1
            val n1y = -sign * dx1 / len1
            val mx = n0x + n1x
            val my = n0y + n1y
            val mLen = hypot(mx, my)
            if (mLen < 1e-5f) {
                nx[i] = n1x
                ny[i] = n1y
            } else {
                val bx = mx / mLen
                val by = my / mLen
                val miter = (1f / (bx * n1x + by * n1y).coerceAtLeast(0.5f)).coerceAtMost(2f)
                nx[i] = bx * miter
                ny[i] = by * miter
            }
        }
        starShaped = star
    }

    private fun ensureMeshBuffers(numVerts: Int, numIndices: Int, filled: Boolean) {
        val neededFloats = numVerts * 2
        if (verts.size < neededFloats) verts = FloatArray(neededFloats)
        // API 28 software canvas validates colors.size against vertexCount (2 * numVerts).
        if (colors.size < neededFloats) colors = IntArray(neededFloats)
        if (indexCountFor == count && indexForFill == filled && indices.size >= numIndices) return
        if (indices.size < numIndices) indices = ShortArray(numIndices)
        val idx = indices
        var o = 0
        val n = count
        if (filled) {
            for (i in 0 until n) {
                val j = if (i + 1 == n) 0 else i + 1
                val iIn = (1 + i * 2).toShort()
                val iOut = (2 + i * 2).toShort()
                val jIn = (1 + j * 2).toShort()
                val jOut = (2 + j * 2).toShort()
                idx[o++] = 0
                idx[o++] = iIn
                idx[o++] = jIn
                idx[o++] = iIn
                idx[o++] = iOut
                idx[o++] = jOut
                idx[o++] = iIn
                idx[o++] = jOut
                idx[o++] = jIn
            }
        } else {
            for (i in 0 until n) {
                val j = if (i + 1 == n) 0 else i + 1
                val bi = i * 4
                val bj = j * 4
                for (band in 0..2) {
                    val a0 = (bi + band).toShort()
                    val a1 = (bi + band + 1).toShort()
                    val b0 = (bj + band).toShort()
                    val b1 = (bj + band + 1).toShort()
                    idx[o++] = a0
                    idx[o++] = a1
                    idx[o++] = b1
                    idx[o++] = a0
                    idx[o++] = b1
                    idx[o++] = b0
                }
            }
        }
        indexCountFor = n
        indexForFill = filled
    }

    fun buildStroke(cx: Float, cy: Float, side: Float, angleDeg: Float, strokePx: Float, rgb24: Int, alpha: Float): Boolean {
        val n = count
        if (n < 3 || strokePx <= 0f || alpha <= 0f) {
            vertFloatCount = 0
            indexCount = 0
            return false
        }
        val numVerts = n * 4
        val numIndices = n * 18
        ensureMeshBuffers(numVerts, numIndices, filled = false)
        val rad = angleDeg * (PI / 180.0)
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        val sc = side * c
        val ss = side * s
        val hw = strokePx * 0.5f
        val aa = min(SHAPE_AA_FEATHER_PX, hw)
        val r0 = hw + aa
        val r1 = hw - aa
        val r2 = -r1
        val r3 = -r0
        val solid = ((alpha.coerceIn(0f, 1f) * 255f).roundToInt() shl 24) or rgb24
        val clear = rgb24
        val v = verts
        val col = colors
        val pxArr = px; val pyArr = py; val nxArr = nx; val nyArr = ny
        var vi = 0
        var ci = 0
        for (i in 0 until n) {
            val x = cx + pxArr[i] * sc - pyArr[i] * ss
            val y = cy + pxArr[i] * ss + pyArr[i] * sc
            val ox = nxArr[i] * c - nyArr[i] * s
            val oy = nxArr[i] * s + nyArr[i] * c
            v[vi++] = x + ox * r0; v[vi++] = y + oy * r0; col[ci++] = clear
            v[vi++] = x + ox * r1; v[vi++] = y + oy * r1; col[ci++] = solid
            v[vi++] = x + ox * r2; v[vi++] = y + oy * r2; col[ci++] = solid
            v[vi++] = x + ox * r3; v[vi++] = y + oy * r3; col[ci++] = clear
        }
        vertFloatCount = vi
        indexCount = numIndices
        return true
    }

    fun buildFill(cx: Float, cy: Float, side: Float, angleDeg: Float, rgb24: Int, alpha: Float): Boolean {
        val n = count
        if (!starShaped || n < 3 || alpha <= 0f) {
            vertFloatCount = 0
            indexCount = 0
            return false
        }
        val numVerts = 1 + n * 2
        val numIndices = n * 9
        ensureMeshBuffers(numVerts, numIndices, filled = true)
        val rad = angleDeg * (PI / 180.0)
        val c = cos(rad).toFloat()
        val s = sin(rad).toFloat()
        val sc = side * c
        val ss = side * s
        val solid = ((alpha.coerceIn(0f, 1f) * 255f).roundToInt() shl 24) or rgb24
        val clear = rgb24
        val v = verts
        val col = colors
        val pxArr = px; val pyArr = py; val nxArr = nx; val nyArr = ny
        v[0] = cx; v[1] = cy; col[0] = solid
        var vi = 2
        var ci = 1
        for (i in 0 until n) {
            val x = cx + pxArr[i] * sc - pyArr[i] * ss
            val y = cy + pxArr[i] * ss + pyArr[i] * sc
            val ox = nxArr[i] * c - nyArr[i] * s
            val oy = nxArr[i] * s + nyArr[i] * c
            v[vi++] = x - ox * SHAPE_AA_FEATHER_PX; v[vi++] = y - oy * SHAPE_AA_FEATHER_PX; col[ci++] = solid
            v[vi++] = x + ox * SHAPE_AA_FEATHER_PX; v[vi++] = y + oy * SHAPE_AA_FEATHER_PX; col[ci++] = clear
        }
        vertFloatCount = vi
        indexCount = numIndices
        return true
    }
}

/** Preallocated triangle strip mesh for Tide's two swells with a 1 px AA crest fringe. */
internal class TideSwellMesh(private val steps: Int = TIDE_STEPS) {
    val vertFloatCount = (steps + 1) * 3 * 2
    val indexCount = steps * 12
    val verts = FloatArray(vertFloatCount)
    val colors = IntArray(vertFloatCount)
    val indices = ShortArray(indexCount).also { idx ->
        var o = 0
        for (k in 0 until steps) {
            val a = k * 3
            val b = (k + 1) * 3
            for (row in 0..1) {
                val a0 = (a + row).toShort()
                val a1 = (a + row + 1).toShort()
                val b0 = (b + row).toShort()
                val b1 = (b + row + 1).toShort()
                idx[o++] = a0; idx[o++] = a1; idx[o++] = b1
                idx[o++] = a0; idx[o++] = b1; idx[o++] = b0
            }
        }
    }

    fun build(width: Float, height: Float, swell: Swell, phase: Float, macro: Float, punch: Float, rgb24: Int, alpha: Float) {
        val solid = ((alpha.coerceIn(0f, 1f) * 255f).roundToInt() shl 24) or rgb24
        val clear = rgb24
        var vi = 0
        var ci = 0
        val invSteps = 1f / steps
        for (step in 0..steps) {
            val u = step * invSteps
            val x = u * width
            val y = tideEdge(swell, u, phase, macro, punch) * height
            verts[vi++] = x; verts[vi++] = y - SHAPE_AA_FEATHER_PX; colors[ci++] = clear
            verts[vi++] = x; verts[vi++] = y + SHAPE_AA_FEATHER_PX; colors[ci++] = solid
            verts[vi++] = x; verts[vi++] = height; colors[ci++] = solid
        }
    }
}

private fun focusZoneShader(color: Color, height: Float, readingView: Boolean): LinearGradient {
    val c = color.toArgb()
    val muted = color.copy(alpha = color.alpha * 0.34f).toArgb()
    val colors = intArrayOf(c, c, muted, muted, c, c)
    val stops = if (readingView) floatArrayOf(0f, 0.12f, 0.18f, 0.84f, 0.94f, 1f)
        else floatArrayOf(0f, 0.50f, 0.61f, 0.84f, 0.96f, 1f)
    return LinearGradient(0f, 0f, 0f, max(height, 1f), colors, stops, AndroidShader.TileMode.CLAMP)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LivingShapes(clock: BackdropClock, colors: ColorScheme, opacity: Float, overWash: Boolean,
    focusZone: Boolean, softInk: Boolean, readingView: Boolean, filled: Boolean) {
    // Morphs and their collision profiles take tens of milliseconds to build, so they are built off the main
    // thread and the outlines appear once they are ready.
    val ready by produceState<Pair<Array<Morph>, ShapeField>?>(null) {
        value = withContext(Dispatchers.Default) {
            val morphs = welcomeMorphs()
            morphs to ShapeField(welcomeBodies(Array(morphs.size) { morphContour(morphs[it]) }))
        }
    }
    val (morphs, field) = ready ?: return
    val meshes = remember { Array(morphs.size) { ShapeContourMesh() } }
    val built = remember { FloatArray(morphs.size) { -1f } }
    val builtUnit = remember { FloatArray(1) { -1f } }
    val fallbackOutline = remember { Path() }
    val fallbackPlaced = remember { Path() }
    val fallbackMatrix = remember { Matrix() }
    val vertexPaint = remember { AndroidPaint() }
    val stepped = remember { LongArray(1) }
    val drawnPhase = remember { FloatArray(1) }
    val primaryTint = if (softInk) lerp(colors.outline, colors.primary, 0.50f) else colors.primary
    // Primary and secondary only: tertiary is hue-shifted away from the cover. Filled takes their containers, as
    // solid shapes in the line colours would compete with the controls.
    val first = if (filled) colors.primaryContainer else primaryTint
    val second = if (filled) colors.secondaryContainer else colors.secondary
    val tints = remember(first, second) { arrayOf(first, second, first, second) }
    val rgb = remember(first, second) { IntArray(4) { tints[it].toArgb() and 0x00FFFFFF } }
    val tintAlphas = remember(first, second) { FloatArray(4) { tints[it].alpha } }
    val weight = ((opacity - BACKDROP_OPACITY_MIN) / (BACKDROP_OPACITY_MAX - BACKDROP_OPACITY_MIN)).coerceIn(0f, 1f)
    Spacer(Modifier.fillMaxSize().drawWithCache {
        field.resize(size.width, size.height)
        val baseStrokePx = lerp(ShapeStrokeThin, ShapeStrokeBold, weight).toPx()
        val punchStrokePx = 0.5.dp.toPx()
        val unit = min(size.width, size.height)
        if (unit != builtUnit[0]) {
            builtUnit[0] = unit
            built.fill(-1f)
        }
        val focusCircleBrush = if (focusZone) {
            val c = tints[SHAPE_CIRCLE_BODY]
            val muted = c.copy(alpha = 0.34f)
            if (readingView) Brush.verticalGradient(0f to c, 0.12f to c, 0.18f to muted, 0.84f to muted, 0.94f to c, 1f to c)
            else Brush.verticalGradient(0f to c, 0.50f to c, 0.61f to muted, 0.84f to muted, 0.96f to c, 1f to c)
        } else null
        val focusShaders = if (focusZone) Array(tints.size) { focusZoneShader(tints[it], size.height, readingView) } else null
        var lastCircleStrokePx = -1f
        var cachedCircleStroke = Stroke(width = baseStrokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
        onDrawBehind {
            // Phase is state that moves every frame the backdrop does, so reading it redraws the shapes then.
            val phase = clock.phase
            if (phase != drawnPhase[0]) {
                drawnPhase[0] = phase
                val now = clock.frameNanos
                if (stepped[0] != 0L) field.step((now - stepped[0]) / 1_000_000_000f, clock.energy,
                    clock.macroSpeed, clock.beatSpeed, clock.speedReactive, clock.activitySpeed)
                stepped[0] = now
            }
            val punch = clock.beat
            val macro = clock.macro
            val strokePx = baseStrokePx + punchStrokePx * punch
            for (i in field.bodies.indices) {
                val body = field.bodies[i]
                val side = 2f * body.radius * unit * (1f - SHAPE_BUMP_SQUEEZE * body.bumpGlow)
                val cx = body.x * unit
                val cy = body.y * unit
                val alpha = shapeLineAlpha(opacity, overWash, punch, body.bumpGlow, macro)
                if (alpha <= 0f) continue
                if (i == SHAPE_CIRCLE_BODY) {
                    val style = if (filled) Fill else {
                        if (strokePx != lastCircleStrokePx) {
                            lastCircleStrokePx = strokePx
                            cachedCircleStroke = Stroke(width = strokePx, cap = StrokeCap.Round, join = StrokeJoin.Round)
                        }
                        cachedCircleStroke
                    }
                    if (focusCircleBrush != null) drawCircle(focusCircleBrush, radius = 0.5f * side, center = Offset(cx, cy), alpha = alpha, style = style)
                    else drawCircle(tints[i], radius = 0.5f * side, center = Offset(cx, cy), alpha = alpha, style = style)
                    continue
                }
                // Flexes toward the morph partner on kicks and settles back cleanly without expanding past clearance.
                val flexDir = if (body.progress < 0.5f) 1f else -1f
                val progress = (body.progress + flexDir * 0.08f * punch).coerceIn(0f, 1f)
                val mesh = meshes[i]
                if (progress != built[i]) {
                    mesh.sample(morphs[i].asCubics(progress), 2f * body.radius * unit)
                    built[i] = progress
                }
                // With a shader on Paint, Skia modulates shader color by vertex color, so white RGB preserves exact gradient stops.
                val vertexRgb = if (focusShaders != null) 0x00FFFFFF else rgb[i]
                val vertexAlpha = if (focusShaders != null) alpha else alpha * tintAlphas[i]
                val readyMesh = if (filled) mesh.buildFill(cx, cy, side, body.angle, vertexRgb, vertexAlpha)
                    else mesh.buildStroke(cx, cy, side, body.angle, strokePx, vertexRgb, vertexAlpha)
                if (readyMesh) {
                    vertexPaint.shader = focusShaders?.get(i)
                    drawIntoCanvas {
                        it.nativeCanvas.drawVertices(
                            AndroidCanvas.VertexMode.TRIANGLES, mesh.vertFloatCount,
                            mesh.verts, 0, null, 0, mesh.colors, 0, mesh.indices, 0, mesh.indexCount, vertexPaint,
                        )
                    }
                } else if (filled && !mesh.starShaped) {
                    morphs[i].toPath(progress, fallbackOutline)
                    fallbackMatrix.setTranslate(-0.5f, -0.5f)
                    fallbackMatrix.postScale(side, side)
                    fallbackMatrix.postRotate(body.angle)
                    fallbackMatrix.postTranslate(cx, cy)
                    fallbackOutline.asAndroidPath().transform(fallbackMatrix, fallbackPlaced.asAndroidPath())
                    drawPath(fallbackPlaced, tints[i], alpha = alpha, style = Fill)
                }
            }
        }
    })
}

// One solid shape, cropped by the top-right corner as on Pixel setup screens: it turns with the drift
// and leans toward its partner shape on kicks.
private const val BIG_SHAPE_TURN_DEG_PER_SEC = 4f
private const val BIG_SHAPE_MORPH_CYCLE_SEC = 18f
private const val BIG_SHAPE_KICK_MORPH = 0.22f
private const val BIG_SHAPE_KICK_SWELL = 0.03f

/** One of Tide's two edges: [rest] and [height] are shares of the screen's height, [driftSec] a crest's trip across. */
internal enum class Swell(val rest: Float, val height: Float, val driftSec: Float, val offset: Float) {
    Back(0.775f, 0.022f, 13f, 0f),
    Front(0.805f, 0.020f, -17f, 2.1f),
}

private const val TIDE_KICK_LIFT = 0.010f
private const val TIDE_ALPHA = 0.32f
// Keeps crest chord deviation <= 0.1 px on screens up to 3120 px tall.
private const val TIDE_STEPS = 72

/**
 * Where [swell]'s edge is at [x], 0..1 across, as a share of the screen's height from the top. Loud parts
 * make it taller and a kick lifts it, but it stays below the seek bar's times.
 */
internal fun tideEdge(swell: Swell, x: Float, phase: Float, macro: Float, punch: Float): Float {
    val turn = 2f * PI.toFloat()
    val wave = 0.65f * sin(turn * (0.8f * x + phase / swell.driftSec) + swell.offset) +
        0.35f * sin(turn * (1.5f * x - phase / (0.7f * swell.driftSec)) + 2f * swell.offset)
    return swell.rest - swell.height * (0.75f + 0.5f * macro.coerceIn(0f, 1f)) * wave - TIDE_KICK_LIFT * punch.coerceIn(0f, 1f)
}

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun BigShape(clock: BackdropClock, colors: ColorScheme, opacity: Float, overWash: Boolean, tide: Boolean) {
    val morph by produceState<Morph?>(null) {
        value = withContext(Dispatchers.Default) { Morph(MaterialShapes.Cookie9Sided, MaterialShapes.SoftBurst) }
    }
    val shape = morph ?: return
    val mesh = remember { ShapeContourMesh() }
    val tideMesh = remember { TideSwellMesh() }
    val vertexPaint = remember { AndroidPaint() }
    val fallbackOutline = remember { Path() }
    val fallbackPlaced = remember { Path() }
    val fallbackMatrix = remember { Matrix() }
    val built = remember { FloatArray(2) { -1f } }
    val fill = colors.primaryContainer
    val fillRgb = remember(fill) { fill.toArgb() and 0x00FFFFFF }
    Spacer(Modifier.fillMaxSize().drawBehind {
        val phase = clock.phase
        val punch = clock.beat
        val drift = 0.5f - 0.5f * cos(2f * PI.toFloat() * phase / BIG_SHAPE_MORPH_CYCLE_SEC)
        val progress = (drift + BIG_SHAPE_KICK_MORPH * punch * (if (drift < 0.5f) 1f else -1f)).coerceIn(0f, 1f)
        val maxSide = size.width * 1.3f * (1f + BIG_SHAPE_KICK_SWELL)
        if (progress != built[0] || maxSide != built[1]) {
            mesh.sample(shape.asCubics(progress), maxSide)
            built[0] = progress
            built[1] = maxSide
        }
        val side = size.width * 1.3f * (1f + BIG_SHAPE_KICK_SWELL * punch)
        val cx = size.width * 0.92f
        val cy = size.height * 0.12f
        val angle = phase * BIG_SHAPE_TURN_DEG_PER_SEC
        val alpha = shapeLineAlpha(opacity, overWash, punch, 0f, clock.macro)
        val fillAlpha = alpha * fill.alpha
        if (fillAlpha <= 0f) return@drawBehind
        if (mesh.buildFill(cx, cy, side, angle, fillRgb, fillAlpha)) {
            drawIntoCanvas {
                it.nativeCanvas.drawVertices(
                    AndroidCanvas.VertexMode.TRIANGLES, mesh.vertFloatCount,
                    mesh.verts, 0, null, 0, mesh.colors, 0, mesh.indices, 0, mesh.indexCount, vertexPaint,
                )
            }
        } else if (!mesh.starShaped) {
            shape.toPath(progress, fallbackOutline)
            fallbackMatrix.setTranslate(-0.5f, -0.5f)
            fallbackMatrix.postScale(side, side)
            fallbackMatrix.postRotate(angle)
            fallbackMatrix.postTranslate(cx, cy)
            fallbackOutline.asAndroidPath().transform(fallbackMatrix, fallbackPlaced.asAndroidPath())
            drawPath(fallbackPlaced, fill, alpha = alpha)
        }
        if (tide) for (edge in Swell.entries) {
            // Fainter than the buttons that sit on it.
            tideMesh.build(size.width, size.height, edge, phase, clock.macro, punch, fillRgb, fillAlpha * TIDE_ALPHA)
            drawIntoCanvas {
                it.nativeCanvas.drawVertices(
                    AndroidCanvas.VertexMode.TRIANGLES, tideMesh.vertFloatCount,
                    tideMesh.verts, 0, null, 0, tideMesh.colors, 0, tideMesh.indices, 0, tideMesh.indexCount, vertexPaint,
                )
            }
        }
    })
}
