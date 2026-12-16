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
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.requiredSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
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
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

// A resume or a long stall counts as this long, so the phase never leaps.
private const val BACKDROP_MAX_FRAME_SEC = 0.1f
// 3 time constants lands at 95% clear right at playRiseSec.
private const val BACKDROP_RISE_RATE = 3f
// A little over ln(1000), so a pause falls below BACKDROP_REST_ENERGY just before the taper ends.
private const val BACKDROP_FALL_RATE = 7.5f
internal const val BACKDROP_REST_ENERGY = 0.001f

/**
 * Energy is how fast the backdrop moves, 0 at rest to 1 while playing. Play eases smoothly to 95%
 * clear in [playRiseSec] regardless of [taperSec]; pausing decays slowly to 0 over [taperSec]. [dtSec]
 * is clamped to 0..0.1 s.
 */
internal fun stepBackdropEnergy(energy: Float, playing: Boolean, dtSec: Float, taperSec: Float,
    playRiseSec: Float = BACKDROP_PLAY_RISE_DEFAULT_SEC): Float {
    val dt = dtSec.coerceIn(0f, BACKDROP_MAX_FRAME_SEC)
    return if (playing) {
        val rise = playRiseSec.coerceAtLeast(BACKDROP_PLAY_RISE_MIN_SEC)
        val next = 1f - (1f - energy) * exp(-dt * BACKDROP_RISE_RATE / rise)
        if (1f - next < BACKDROP_REST_ENERGY) 1f else next
    } else {
        val taper = taperSec.coerceAtLeast(BACKDROP_TAPER_MIN_SEC)
        val next = energy * exp(-dt * BACKDROP_FALL_RATE / taper)
        if (next < BACKDROP_REST_ENERGY) 0f else next
    }
}

/**
 * Seconds at full energy: everything that moves reads this, so a pause coasts down rather than freezing.
 * [beatSpeed] surges it from a slow cruise if [speedReactive]; never backwards.
 */
internal fun advanceBackdropPhase(phase: Float, energy: Float, dtSec: Float, beatSpeed: Float = 0f,
    speedReactive: Boolean = false): Float {
    val pace = if (speedReactive) BACKDROP_SPEED_CRUISE + beatSpeed.coerceIn(0f, 1f) * BACKDROP_SPEED_SURGE else 1f
    return phase + dtSec.coerceIn(0f, BACKDROP_MAX_FRAME_SEC) * energy * pace
}

internal const val BACKDROP_SPEED_CRUISE = 0.30f
internal const val BACKDROP_SPEED_SURGE = 14.0f
internal const val BEAT_TRIGGER_THRESHOLD = 0.42f
internal const val BEAT_TRIGGER_COOLDOWN_SEC = 0.105f
internal const val BEAT_ATTACK_DURATION_SEC = 0.055f
internal const val BEAT_DECAY_SEC = 0.55f
private const val BACKDROP_BEAT_LIFT = 2.2f
private const val BACKDROP_BEAT_LIFT_MAX = 0.07f
private const val BACKDROP_PAUSE_DIM = 0.35f

/**
 * Two-phase animation state machine for beat reactions: a rising beat crossing [BEAT_TRIGGER_THRESHOLD]
 * (after [BEAT_TRIGGER_COOLDOWN_SEC]) starts a smooth 75 ms ease-out climb to peak, then hands off to a
 * noise-immune 550 ms exponential decay until the next beat immediately catches it again.
 */
internal class BeatEnvelope {
    private var rawValue = 0f
    private var rising = false
    private var startValue = 0f
    private var targetPeak = 0f
    private var riseElapsed = 0f
    private var cooldown = 0f
    private var armed = true

    fun step(pulse: Float, energy: Float, dtSec: Float): Float {
        val dt = dtSec.coerceIn(0f, BACKDROP_MAX_FRAME_SEC)
        val e = energy.coerceIn(0f, 1f)
        val p = pulse.coerceIn(0f, 1f)
        if (cooldown > 0f) cooldown = (cooldown - dt).coerceAtLeast(0f)
        if (p < BEAT_TRIGGER_THRESHOLD * 0.7f) armed = true
        if (e > 0f && p >= BEAT_TRIGGER_THRESHOLD && cooldown <= 0f && (armed || p > rawValue + 0.15f)) {
            rising = true
            startValue = rawValue
            targetPeak = p.coerceIn(0.8f, 1f)
            riseElapsed = 0f
            cooldown = BEAT_TRIGGER_COOLDOWN_SEC
            armed = false
        }
        if (rising) {
            riseElapsed += dt
            val t = (riseElapsed / BEAT_ATTACK_DURATION_SEC).coerceIn(0f, 1f)
            val inv = 1f - t
            rawValue = startValue + (targetPeak - startValue) * (1f - inv * inv * inv)
            if (t >= 1f) {
                rawValue = targetPeak
                rising = false
            }
        } else if (rawValue > 0f) {
            rawValue *= exp(-dt / BEAT_DECAY_SEC)
            if (rawValue < BACKDROP_REST_ENERGY) rawValue = 0f
        }
        return rawValue * e
    }

    fun reset() {
        rawValue = 0f
        rising = false
        startValue = 0f
        targetPeak = 0f
        riseElapsed = 0f
        cooldown = 0f
        armed = true
    }
}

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

/** Contour opacity lifted by a kick: 3% reaches 9.6% on a full hit. */
internal fun beatContourOpacity(opacity: Float, beat: Float): Float =
    opacity + beat.coerceIn(0f, 1f) * min(opacity * BACKDROP_BEAT_LIFT, BACKDROP_BEAT_LIFT_MAX)

/**
 * Outline alpha for the M3E shapes: 3% a whisper, the 8% default plain over either ground, 20% and up
 * solid line art. A wash is busier than the tonal ground, so lines over it are a little stronger.
 */
internal fun shapeLineAlpha(opacity: Float, overWash: Boolean, beat: Float, glow: Float): Float {
    val base = opacity * if (overWash) 6.5f else 5.5f
    return (base * (1f + 0.5f * beat.coerceIn(0f, 1f)) + 0.35f * base * glow.coerceIn(0f, 1f)).coerceIn(0f, 1f)
}

/** Never [BackdropGround.Auto]: a clean tonal ground in dark mode, the cover's wash in light mode. */
internal fun resolveBackdropGround(ground: BackdropGround, dark: Boolean): BackdropGround = when (ground) {
    BackdropGround.Auto -> if (dark) BackdropGround.CleanTonal else BackdropGround.VibrantCover
    else -> ground
}

/** The mini player's container, so the player grows out of something already in Now Playing's colours. */
internal fun miniPlayerTint(colors: ColorScheme, vibrant: Boolean): Color =
    if (vibrant) lerp(lerp(colors.surfaceVariant, colors.secondaryContainer, 0.5f), colors.primaryContainer, 0.35f)
    else colors.surfaceVariant

@Stable
internal class BackdropClock(energy: Float) {
    var phase by mutableFloatStateOf(0f)
    var energy by mutableFloatStateOf(energy)
    /** 0..1, the bass pulse already scaled by [energy]. */
    var beat by mutableFloatStateOf(0f)
    /** 0..1, [BeatEnvelope]'s level when [speedReactive] is on; set before each [phase]. */
    var beatSpeed = 0f
    var speedReactive = false
    /** Frame time of the latest [phase], for drawing that steps its own simulation. */
    var frameNanos = 0L
}

// "Remove animations" sets the animator scale to 0.
private fun systemAnimationsOn(context: Context): Boolean =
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
    LaunchedEffect(playing, animate) {
        if (!animate) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (playing || clock.energy > 0f) {
            val now = withFrameNanos { it }
            val dt = (now - last) / 1_000_000_000f
            last = now
            clock.energy = stepBackdropEnergy(clock.energy, playing, dt, taper, rise)
            val raw = if (listening) PlaybackBeat.pulse() else 0f
            val level = envelope.step(raw, clock.energy, dt)
            clock.beat = if (pulsing) level else 0f
            clock.beatSpeed = if (surging) level else 0f
            clock.speedReactive = surging
            clock.frameNanos = now
            clock.phase = advanceBackdropPhase(clock.phase, clock.energy, dt, clock.beatSpeed, surging)
        }
        envelope.reset()
        clock.beat = 0f
        clock.beatSpeed = 0f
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

/**
 * Full-screen Now Playing's ground. Pure black stays still and bare; with Blur off no cover is drawn,
 * so Static shows nothing, Breathing only its contour veil, and the other styles the tonal ground.
 */
@Composable
internal fun NowPlayingBackdrop(url: String?, style: BackdropStyle, ground: BackdropGround, opacity: Float,
    taperSec: Float, playRiseSec: Float, topoVeil: Boolean, beatReactive: Boolean, beatPulse: Boolean,
    beatSpeed: Boolean, pauseFade: BackdropPauseFade, pauseBlur: Boolean, pauseBlurDp: Float, playing: Boolean,
    modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    if (colors.background == Color.Black) return
    val cover = showCoverBackdrop(Expressive.blur, colors.background)
    if (style == BackdropStyle.Static) {
        if (cover) CoverBackdrop(url, modifier)
        return
    }
    if (style == BackdropStyle.Breathing && !cover && !topoVeil) return
    val dark = colors.background.luminance() < 0.5f
    val clock = rememberBackdropClock(playing, taperSec, playRiseSec, beatReactive, beatPulse, beatSpeed)
    val washed = cover && when (style) {
        BackdropStyle.Breathing -> true
        else -> resolveBackdropGround(ground, dark) == BackdropGround.VibrantCover
    }
    Box(modifier.fillMaxSize().clearAndSetSemantics {}) {
        if (washed) CoverWash(url, dark, clock, layers = if (style == BackdropStyle.Breathing) 2 else 1)
        else TonalGround(colors)
        PauseLayer(clock, pauseFade, pauseBlur, pauseBlurDp) {
            when (style) {
                BackdropStyle.Breathing -> if (topoVeil) Contours(clock, colors.primary, opacity)
                BackdropStyle.Topographic -> Contours(clock, colors.primary, opacity)
                BackdropStyle.M3eShapes -> LivingShapes(clock, colors, opacity, overWash = washed)
                BackdropStyle.Static -> Unit
            }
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
// Breathing adds a second, mirrored layer counter-rotating over the first.
@Composable
private fun CoverWash(url: String?, dark: Boolean, clock: BackdropClock, layers: Int) {
    val image = rememberCoverWash(url, vibrant = true, dark = dark)
    val scrim = MaterialTheme.colorScheme.background.copy(alpha = vibrantScrimAlpha(dark))
    Crossfade(image, animationSpec = motionAmbient(), label = "cover wash") { shown ->
        if (shown != null) BoxWithConstraints(Modifier.fillMaxSize()) {
            // Past the screen's diagonal, so turning never brings a corner into view.
            val side = (hypot(maxWidth.value, maxHeight.value) * 1.15f).dp
            WashLayer(shown, side) {
                val t = clock.phase
                val drift = size.width * 0.04f
                rotationZ = t * if (layers > 1) 2.4f else 1.2f
                translationX = cos(t * 0.21f) * drift
                translationY = sin(t * 0.17f) * drift
                val breathe = 1f + 0.04f * sin(t * 0.3f) + 0.025f * clock.beat
                scaleX = breathe
                scaleY = breathe
            }
            if (layers > 1) WashLayer(shown, side) {
                val t = clock.phase
                val drift = size.width * 0.05f
                alpha = 0.5f
                rotationZ = 40f - t * 3.1f
                translationX = sin(t * 0.19f + 1.3f) * drift
                translationY = cos(t * 0.23f + 0.6f) * drift
                val breathe = 1.05f + 0.05f * sin(t * 0.26f + 2f) + 0.02f * clock.beat
                scaleX = -breathe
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
private fun Contours(clock: BackdropClock, line: Color, opacity: Float) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) TopoContours(clock, line, opacity)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun TopoContours(clock: BackdropClock, line: Color, opacity: Float) {
    // A shader the device's compiler rejects leaves the ground bare rather than crashing the player.
    val shader = remember { runCatching { RuntimeShader(TOPO_SHADER) }.getOrNull() } ?: return
    val brush = remember(shader) { ShaderBrush(shader) }
    Spacer(Modifier.fillMaxSize().drawWithCache {
        shader.setFloatUniform("uResolution", size.width, size.height)
        shader.setFloatUniform("uDensity", density)
        onDrawBehind {
            val beat = clock.beat
            shader.setFloatUniform("uTime", clock.phase)
            shader.setFloatUniform("uOpacity", beatContourOpacity(opacity, beat))
            shader.setFloatUniform("uBeat", beat)
            shader.setFloatUniform("uLineColor", line.red, line.green, line.blue, line.alpha)
            drawRect(brush)
        }
    })
}

// Two octaves of gradient noise drifting apart make the terrain. AGSL has no fwidth, so two extra
// height taps one pixel over give the slope that turns band distance into pixels for anti-aliasing.
// Every 4th band is an index contour, and index contours swell most on uBeat. uOpacity is the
// user's setting, scaled up in the shader because a hairline at that alpha would not show.
private const val TOPO_SHADER = """
uniform float2 uResolution;
uniform float uDensity;
uniform float uTime;
uniform float uOpacity;
uniform float uBeat;
uniform float4 uLineColor;

float2 hash2(float2 p) {
    float3 q = fract(float3(p.x, p.y, p.x) * float3(0.1031, 0.1030, 0.0973));
    q += dot(q, q.yzx + 33.33);
    return fract((q.xx + q.yz) * q.zy) * 2.0 - 1.0;
}

float gradientNoise(float2 p) {
    float2 i = floor(p);
    float2 f = fract(p);
    float2 u = f * f * f * (f * (f * 6.0 - 15.0) + 10.0);
    float a = dot(hash2(i), f);
    float b = dot(hash2(i + float2(1.0, 0.0)), f - float2(1.0, 0.0));
    float c = dot(hash2(i + float2(0.0, 1.0)), f - float2(0.0, 1.0));
    float d = dot(hash2(i + float2(1.0, 1.0)), f - float2(1.0, 1.0));
    return mix(mix(a, b, u.x), mix(c, d, u.x), u.y);
}

float height(float2 p, float t) {
    return gradientNoise(p + float2(0.35 * t, -0.2 * t))
        + 0.5 * gradientNoise(p * 2.03 + float2(7.3 - 0.25 * t, 1.7 + 0.3 * t));
}

half4 main(float2 fragCoord) {
    float unit = 3.2 / min(uResolution.x, uResolution.y);
    float2 p = fragCoord * unit;
    float t = uTime * 0.08;
    float h = height(p, t);
    float dx = height(p + float2(unit, 0.0), t) - h;
    float dy = height(p + float2(0.0, unit), t) - h;
    float v = h * 6.0;
    float slope = max(length(float2(dx, dy)) * 6.0, 0.0001);
    float gap = (0.5 - abs(fract(v) - 0.5)) / slope;
    float major = step(mod(floor(v + 0.5), 4.0), 0.5);
    float width = mix(0.75 + 0.15 * uBeat, 1.4 + 0.65 * uBeat, major) * uDensity;
    float ink = 1.0 - smoothstep(0.5 * width - 0.5, 0.5 * width + 0.5, gap);
    float alpha = clamp(ink * uOpacity * mix(1.8 + 0.6 * uBeat, 3.2 + 2.6 * uBeat, major) * uLineColor.a, 0.0, 1.0);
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
private fun LivingShapes(clock: BackdropClock, colors: ColorScheme, opacity: Float, overWash: Boolean) {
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
    val tints = arrayOf(colors.primary, colors.tertiary, colors.secondary, colors.tertiary)
    val weight = ((opacity - BACKDROP_OPACITY_MIN) / (BACKDROP_OPACITY_MAX - BACKDROP_OPACITY_MIN)).coerceIn(0f, 1f)
    Spacer(Modifier.fillMaxSize().drawWithCache {
        field.resize(size.width, size.height)
        val stroke = Stroke(width = lerp(ShapeStrokeThin, ShapeStrokeBold, weight).toPx(), cap = StrokeCap.Round,
            join = StrokeJoin.Round)
        val unit = min(size.width, size.height)
        onDrawBehind {
            // Phase is state that moves every frame the backdrop does, so reading it redraws the shapes then.
            val phase = clock.phase
            if (phase != drawnPhase[0]) {
                drawnPhase[0] = phase
                val now = clock.frameNanos
                if (stepped[0] != 0L) field.step((now - stepped[0]) / 1_000_000_000f, clock.energy, clock.beatSpeed,
                    clock.speedReactive)
                stepped[0] = now
            }
            val beat = clock.beat
            for (i in field.bodies.indices) {
                val body = field.bodies[i]
                val progress = body.progress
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
                drawPath(placed, tints[i], alpha = shapeLineAlpha(opacity, overWash, beat, body.bumpGlow), style = stroke)
            }
        }
    })
}
