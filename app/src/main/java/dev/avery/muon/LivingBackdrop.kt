package dev.avery.muon

import android.content.Context
import android.graphics.Matrix
import android.graphics.RuntimeShader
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
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.graphics.shapes.Morph
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.PI
import kotlin.math.acos
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

// A resume or a long stall counts as this long, so the phase never leaps.
private const val BACKDROP_MAX_FRAME_SEC = 0.1f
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
    beatPulse: Boolean, beatSpeed: Boolean): BackdropClock {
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
    // One loop runs from Play until a pause comes to rest; Play and Pause in between only steer it, since
    // relaunching it holds the backdrop still for the frames a new effect takes to start.
    val running by remember { derivedStateOf { isPlaying || clock.energy > 0f } }
    LaunchedEffect(running, animate) {
        if (!running || !animate) return@LaunchedEffect
        var last = withFrameNanos { it }
        var heardFor = 0f
        while (isPlaying || clock.energy > 0f) {
            val now = withFrameNanos { it }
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
    lowerBlur: Boolean = appearance.backdropLowerBlur, readingView: Boolean = false, coverPlace: () -> Rect?,
    coverHole: () -> Rect? = { null }) =
    NowPlayingBackdrop(url, style, appearance.backdropGround, appearance.backdropOpacity, appearance.backdropTaperSec, appearance.backdropPlayRiseSec,
        appearance.backdropBeatReactive, appearance.backdropBeatPulse, appearance.backdropBeatSpeed, appearance.backdropPauseFade,
        appearance.backdropPauseBlur, appearance.backdropPauseBlurDp, playing, modifier, focusZone = appearance.backdropFocusZone,
        softInk = appearance.backdropSoftInk, lowerBlur = lowerBlur, readingView = readingView, shape = appearance.backdropShape,
        hills = appearance.hillLook, coverPlace = coverPlace, coverHole = coverHole)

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
    hills: HillLook = HillLook(), coverPlace: () -> Rect? = { null }, coverHole: () -> Rect? = { null }) {
    val colors = MaterialTheme.colorScheme
    if (colors.background == Color.Black) return
    val cover = showCoverBackdrop(Expressive.blur, colors.background)
    if (style == BackdropStyle.Static) {
        if (cover) CoverBackdrop(url, modifier)
        return
    }
    val dark = colors.background.luminance() < 0.5f
    val clock = rememberBackdropClock(playing, taperSec, playRiseSec, beatReactive, beatPulse, beatSpeed)
    val washed = cover && resolveBackdropGround(ground, dark) == BackdropGround.VibrantCover
    val lineInk = backdropLineInk(colors, softInk)
    val lowerBlurActive = lowerBlur && !hasTide(style, shape) && backdropOnThisPhone && Expressive.blur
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
                    pulsing = beatReactive && beatPulse, reading = readingView, cover = coverPlace,
                    coverHole = {
                        // A PauseLayer blur samples across the cover's border, so only skip while unblurred.
                        val pauseSoft = pauseBlur && Expressive.blur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            pauseBlurDp(clock.energy, true, pauseBlurDp) >= 0.5f
                        if (pauseSoft) null else coverHole()
                    },
                    lowerBlur = lowerBlurActive)
                BackdropStyle.Static -> Unit
            }
        }
        if (lowerBlurActive) {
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
    Spacer(Modifier.fillMaxSize().drawWithCache {
        shader.setFloatUniform("uResolution", size.width, size.height)
        shader.setFloatUniform("uDensity", density)
        onDrawBehind {
            val punch = clock.beat
            val macro = clock.macro
            shader.setFloatUniform("uTime", clock.phase)
            shader.setFloatUniform("uOpacity", beatContourOpacity(opacity, punch, macro))
            shader.setFloatUniform("uPunch", punch)
            shader.setFloatUniform("uMacro", macro)
            shader.setFloatUniform("uFocus", if (focusZone) 1f else 0f)
            shader.setFloatUniform("uReading", if (readingView) 1f else 0f)
            shader.setFloatUniform("uLineColor", line.red, line.green, line.blue, line.alpha)
            drawRect(brush)
        }
    })
}

// Exact-integer mod289 2D Simplex noise (0.59x freq, 0.376x amp) plus drifting + crosshairs and dots.
// uMacro scales line weight, uPunch ripples contours out and back, and uFocus softens behind text.
private const val TOPO_SHADER = """
uniform float2 uResolution;
uniform float uDensity;
uniform float uTime;
uniform float uOpacity;
uniform float uPunch;
uniform float uMacro;
uniform float uFocus;
uniform float uReading;
uniform float4 uLineColor;

float3 mod289_3(float3 x) { return x - floor(x * (1.0 / 289.0)) * 289.0; }
float2 mod289_2(float2 x) { return x - floor(x * (1.0 / 289.0)) * 289.0; }
float3 permute(float3 x) { return mod289_3(((x * 34.0) + 10.0) * x); }

float snoise(float2 v) {
    const float4 C = float4(0.211324865405187, 0.366025403784439, -0.577350269189626, 0.024390243902439);
    float2 i = floor(v + dot(v, C.yy));
    float2 x0 = v - i + dot(i, C.xx);
    float2 i1 = (x0.x > x0.y) ? float2(1.0, 0.0) : float2(0.0, 1.0);
    float4 x12 = x0.xyxy + C.xxzz;
    x12.xy -= i1;
    i = mod289_2(i);
    float3 p = permute(permute(i.y + float3(0.0, i1.y, 1.0)) + i.x + float3(0.0, i1.x, 1.0));
    float3 m = max(0.5 - float3(dot(x0, x0), dot(x12.xy, x12.xy), dot(x12.zw, x12.zw)), 0.0);
    m = m * m;
    m = m * m;
    float3 x = 2.0 * fract(p * C.www) - 1.0;
    float3 h = abs(x) - 0.5;
    float3 ox = floor(x + 0.5);
    float3 a0 = x - ox;
    m *= 1.79284291400159 - 0.85373472095314 * (a0 * a0 + h * h);
    float3 g;
    g.x = a0.x * x0.x + h.x * x0.y;
    g.yz = a0.yz * x12.xz + h.yz * x12.yw;
    return 130.0 * dot(m, g);
}

float height(float2 p, float t) {
    return 0.376 * (
        snoise(0.59 * (p + float2(0.35 * t, -0.2 * t)))
        + 0.5 * snoise(0.59 * (p * 2.03 + float2(7.3 - 0.25 * t, 1.7 + 0.3 * t)))
    );
}

half4 main(float2 fragCoord) {
    float unit = 3.2 * (1.0 - 0.04 * uMacro) / min(uResolution.x, uResolution.y);
    float2 p = (fragCoord - 0.5 * uResolution) * unit;
    float t = uTime * 0.08;
    float h = height(p, t);
    float dx = height(p + float2(unit, 0.0), t) - h;
    float dy = height(p + float2(0.0, unit), t) - h;
    float v = h * 6.0 + (0.22 * uPunch + 0.25 * uMacro);
    float slope = max(length(float2(dx, dy)) * 6.0, 0.0001);
    float gap = (0.5 - abs(fract(v) - 0.5)) / slope;
    float major = step(mod(floor(v + 0.5), 4.0), 0.5);
    float yn = fragCoord.y / max(uResolution.y, 1.0);
    float coverQuiet = smoothstep(0.50, 0.61, yn) * (1.0 - smoothstep(0.84, 0.96, yn));
    float readQuiet = smoothstep(0.11, 0.18, yn) * (1.0 - smoothstep(0.84, 0.94, yn));
    float quiet = uFocus * mix(coverQuiet, readQuiet, uReading);
    float width = mix(0.55 + 0.45 * uMacro, 0.95 + 1.00 * uMacro + 0.70 * uPunch, major) * uDensity;
    float feather = mix(0.5, 3.2 * uDensity, quiet);
    float ink = 1.0 - smoothstep(0.5 * width - feather, 0.5 * width + feather, gap);
    float contourAlpha = ink * mix(1.6 + 0.5 * uMacro, 3.0 + 0.6 * uMacro + 2.2 * uPunch, major);
    // Drifting cartographic + crosshairs and micro-squares anchored to octave 1 terrain cells.
    float gridScale = 0.59 * 1.45;
    float2 g = (p + float2(0.35 * t, -0.2 * t)) * gridScale;
    float2 cell = floor(g);
    float2 local = g - cell;
    float3 ch = permute(permute(mod289_3(float3(cell.y, cell.y + 13.0, cell.y + 29.0)))
        + mod289_3(float3(cell.x, cell.x + 7.0, cell.x + 19.0)));
    float3 rnd = fract(ch * 0.024390243902439);
    float2 dPx = abs(local - (0.22 + 0.56 * rnd.xy)) / (unit * gridScale);
    float arm = max(dPx.x, dPx.y);
    float bar = min(dPx.x, dPx.y);
    float cross = step(rnd.z, 0.20) * (1.0 - smoothstep(0.55 * uDensity, 1.05 * uDensity, bar))
        * (1.0 - smoothstep(4.2 * uDensity, 4.9 * uDensity, arm));
    float sq = step(0.20, rnd.z) * step(rnd.z, 0.36) * (1.0 - smoothstep(1.1 * uDensity, 1.6 * uDensity, arm));
    float markAlpha = max(cross * 1.85, sq * 1.35) * (0.55 + 0.45 * uPunch);
    float focusGain = mix(1.0, 0.34, quiet);
    float alpha = clamp(max(contourAlpha, markAlpha) * uOpacity * focusGain * uLineColor.a, 0.0, 1.0);
    return half4(half3(uLineColor.rgb * alpha), half(alpha));
}
"""

// Pairs for welcomeBodies(), in its order: each outline morphs to its partner on a bump and back on the
// next. The great circle stays a circle.
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun welcomeMorphs(): Array<Morph> = arrayOf(
    Morph(MaterialShapes.Cookie12Sided, MaterialShapes.Cookie9Sided),
    Morph(MaterialShapes.Circle, MaterialShapes.Circle),
    Morph(MaterialShapes.Clover8Leaf, MaterialShapes.Clover4Leaf),
    Morph(MaterialShapes.SoftBurst, MaterialShapes.Flower),
)

// A bump squeezes the outline inward and it springs back: never past the bound the field keeps clear.
private const val SHAPE_BUMP_SQUEEZE = 0.02f

private val ShapeStrokeThin = 1.5.dp
private val ShapeStrokeBold = 2.2.dp

// Each outline is built in the shapes' unit box and only rebuilt while it morphs; every frame it is
// mapped into pixels before stroking, so the line stays its width in dp however large the shape.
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
    val outlines = remember { Array(morphs.size) { Path() } }
    val built = remember { FloatArray(morphs.size) { -1f } }
    val placed = remember { Path() }
    val matrix = remember { Matrix() }
    val stepped = remember { LongArray(1) }
    val drawnPhase = remember { FloatArray(1) }
    val primaryTint = if (softInk) lerp(colors.outline, colors.primary, 0.50f) else colors.primary
    // Primary and secondary only: tertiary is hue-shifted away from the cover. Filled takes their containers, as
    // solid shapes in the line colours would compete with the controls.
    val first = if (filled) colors.primaryContainer else primaryTint
    val second = if (filled) colors.secondaryContainer else colors.secondary
    val tints = arrayOf(first, second, first, second)
    val weight = ((opacity - BACKDROP_OPACITY_MIN) / (BACKDROP_OPACITY_MAX - BACKDROP_OPACITY_MIN)).coerceIn(0f, 1f)
    Spacer(Modifier.fillMaxSize().drawWithCache {
        field.resize(size.width, size.height)
        val baseStrokePx = lerp(ShapeStrokeThin, ShapeStrokeBold, weight).toPx()
        val punchStrokePx = 0.5.dp.toPx()
        val unit = min(size.width, size.height)
        val focusBrushes = if (focusZone) Array(tints.size) { idx ->
            val c = tints[idx]
            val muted = c.copy(alpha = 0.34f)
            if (readingView) Brush.verticalGradient(0f to c, 0.12f to c, 0.18f to muted, 0.84f to muted, 0.94f to c, 1f to c)
            else Brush.verticalGradient(0f to c, 0.50f to c, 0.61f to muted, 0.84f to muted, 0.96f to c, 1f to c)
        } else null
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
            val drawStyle = if (filled) Fill
                else Stroke(width = baseStrokePx + punchStrokePx * punch, cap = StrokeCap.Round, join = StrokeJoin.Round)
            for (i in field.bodies.indices) {
                val body = field.bodies[i]
                // Flexes toward the morph partner on kicks and settles back cleanly without expanding past clearance.
                val flexDir = if (body.progress < 0.5f) 1f else -1f
                val progress = (body.progress + flexDir * 0.08f * punch).coerceIn(0f, 1f)
                if (progress != built[i]) {
                    morphs[i].toPath(progress, outlines[i])
                    built[i] = progress
                }
                val side = 2f * body.radius * unit * (1f - SHAPE_BUMP_SQUEEZE * body.bumpGlow)
                matrix.setTranslate(-0.5f, -0.5f)
                matrix.postScale(side, side)
                matrix.postRotate(body.angle)
                matrix.postTranslate(body.x * unit, body.y * unit)
                outlines[i].asAndroidPath().transform(matrix, placed.asAndroidPath())
                val alpha = shapeLineAlpha(opacity, overWash, punch, body.bumpGlow, macro)
                if (focusBrushes != null) drawPath(placed, focusBrushes[i], alpha = alpha, style = drawStyle)
                else drawPath(placed, tints[i], alpha = alpha, style = drawStyle)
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
private const val TIDE_STEPS = 48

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
    val outline = remember { Path() }
    val placed = remember { Path() }
    val matrix = remember { Matrix() }
    val built = remember { FloatArray(1) { -1f } }
    val swell = remember { Path() }
    val fill = colors.primaryContainer
    Spacer(Modifier.fillMaxSize().drawBehind {
        val phase = clock.phase
        val punch = clock.beat
        val drift = 0.5f - 0.5f * cos(2f * PI.toFloat() * phase / BIG_SHAPE_MORPH_CYCLE_SEC)
        val progress = (drift + BIG_SHAPE_KICK_MORPH * punch * (if (drift < 0.5f) 1f else -1f)).coerceIn(0f, 1f)
        if (progress != built[0]) {
            shape.toPath(progress, outline)
            built[0] = progress
        }
        val side = size.width * 1.3f * (1f + BIG_SHAPE_KICK_SWELL * punch)
        matrix.setTranslate(-0.5f, -0.5f)
        matrix.postScale(side, side)
        matrix.postRotate(phase * BIG_SHAPE_TURN_DEG_PER_SEC)
        matrix.postTranslate(size.width * 0.92f, size.height * 0.12f)
        outline.asAndroidPath().transform(matrix, placed.asAndroidPath())
        val alpha = shapeLineAlpha(opacity, overWash, punch, 0f, clock.macro)
        drawPath(placed, fill, alpha = alpha)
        if (tide) for (edge in Swell.entries) {
            swell.rewind()
            swell.moveTo(0f, size.height)
            for (step in 0..TIDE_STEPS) {
                val x = step.toFloat() / TIDE_STEPS
                swell.lineTo(x * size.width, tideEdge(edge, x, phase, clock.macro, punch) * size.height)
            }
            swell.lineTo(size.width, size.height)
            swell.close()
            // Fainter than the buttons that sit on it.
            drawPath(swell, fill, alpha = alpha * TIDE_ALPHA)
        }
    })
}
