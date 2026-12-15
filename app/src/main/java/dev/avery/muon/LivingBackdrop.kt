package dev.avery.muon

import android.content.Context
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
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.blur
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.graphics.shapes.Morph
import androidx.graphics.shapes.RoundedPolygon
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.sin

// A resume or a long stall counts as this long, so the phase never leaps.
private const val BACKDROP_MAX_FRAME_SEC = 0.1f
// Ramp-up's time constant as a share of the taper: quick enough to feel like it answers Play.
private const val BACKDROP_RISE_SHARE = 0.35f
// A little over ln(1000), so a pause falls below BACKDROP_REST_ENERGY just before the taper ends.
private const val BACKDROP_FALL_RATE = 7.5f
internal const val BACKDROP_REST_ENERGY = 0.001f

/**
 * Energy is how fast the backdrop moves, 0 at rest to 1 while playing. It eases up toward 1 while
 * [playing] and decays toward 0 otherwise, landing on 0 about [taperSec] after a pause; [dtSec] is
 * clamped to 0..0.1 s.
 */
internal fun stepBackdropEnergy(energy: Float, playing: Boolean, dtSec: Float, taperSec: Float): Float {
    val dt = dtSec.coerceIn(0f, BACKDROP_MAX_FRAME_SEC)
    val taper = taperSec.coerceAtLeast(BACKDROP_TAPER_MIN_SEC)
    return if (playing) {
        val next = 1f - (1f - energy) * exp(-dt / (taper * BACKDROP_RISE_SHARE))
        if (1f - next < BACKDROP_REST_ENERGY) 1f else next
    } else {
        val next = energy * exp(-dt * BACKDROP_FALL_RATE / taper)
        if (next < BACKDROP_REST_ENERGY) 0f else next
    }
}

/** Seconds at full energy: everything that moves reads this, so a pause coasts down rather than freezing. */
internal fun advanceBackdropPhase(phase: Float, energy: Float, dtSec: Float): Float =
    phase + dtSec.coerceIn(0f, BACKDROP_MAX_FRAME_SEC) * energy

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
}

// "Remove animations" sets the animator scale to 0.
private fun systemAnimationsOn(context: Context): Boolean =
    Settings.Global.getFloat(context.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) != 0f

// The frame loop ends once paused and at rest, or at once with animations off, so a still backdrop
// costs no frames until Play.
@Composable
private fun rememberBackdropClock(playing: Boolean, taperSec: Float): BackdropClock {
    val context = LocalContext.current
    val clock = remember { BackdropClock(if (playing) 1f else 0f) }
    val taper by rememberUpdatedState(taperSec)
    val animate = remember(context) { systemAnimationsOn(context) }
    LaunchedEffect(playing, animate) {
        if (!animate) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (playing || clock.energy > 0f) {
            val now = withFrameNanos { it }
            val dt = (now - last) / 1_000_000_000f
            last = now
            clock.energy = stepBackdropEnergy(clock.energy, playing, dt, taper)
            clock.phase = advanceBackdropPhase(clock.phase, clock.energy, dt)
        }
    }
    return clock
}

/**
 * Full-screen Now Playing's ground. Pure black stays still and bare; with Blur off no cover is drawn,
 * so Static shows nothing, Breathing only its contour veil, and the other styles the tonal ground.
 */
@Composable
internal fun NowPlayingBackdrop(url: String?, style: BackdropStyle, ground: BackdropGround, opacity: Float,
    taperSec: Float, topoVeil: Boolean, playing: Boolean, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    if (colors.background == Color.Black) return
    val cover = showCoverBackdrop(Expressive.blur, colors.background)
    if (style == BackdropStyle.Static) {
        if (cover) CoverBackdrop(url, modifier)
        return
    }
    if (style == BackdropStyle.Breathing && !cover && !topoVeil) return
    val dark = colors.background.luminance() < 0.5f
    val clock = rememberBackdropClock(playing, taperSec)
    val washed = cover && when (style) {
        BackdropStyle.Breathing -> true
        else -> resolveBackdropGround(ground, dark) == BackdropGround.VibrantCover
    }
    Box(modifier.fillMaxSize().clearAndSetSemantics {}) {
        if (washed) CoverWash(url, dark, clock, layers = if (style == BackdropStyle.Breathing) 2 else 1)
        else TonalGround(colors)
        when (style) {
            BackdropStyle.Breathing -> if (topoVeil) Contours(clock, colors.primary, opacity)
            BackdropStyle.Topographic -> Contours(clock, colors.primary, opacity)
            BackdropStyle.M3eShapes -> LivingShapes(clock, colors, opacity, overWash = washed, dark = dark)
            BackdropStyle.Static -> Unit
        }
    }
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
    Crossfade(image, animationSpec = motionMedium(), label = "cover wash") { shown ->
        if (shown != null) BoxWithConstraints(Modifier.fillMaxSize()) {
            // Past the screen's diagonal, so turning never brings a corner into view.
            val side = (hypot(maxWidth.value, maxHeight.value) * 1.15f).dp
            WashLayer(shown, side) {
                val t = clock.phase
                val drift = size.width * 0.04f
                rotationZ = t * if (layers > 1) 2.4f else 1.2f
                translationX = cos(t * 0.21f) * drift
                translationY = sin(t * 0.17f) * drift
                val breathe = 1f + 0.04f * sin(t * 0.3f)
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
                val breathe = 1.05f + 0.05f * sin(t * 0.26f + 2f)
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
            shader.setFloatUniform("uTime", clock.phase)
            shader.setFloatUniform("uOpacity", opacity)
            shader.setFloatUniform("uLineColor", line.red, line.green, line.blue, line.alpha)
            drawRect(brush)
        }
    })
}

// Two octaves of gradient noise drifting apart make the terrain. AGSL has no fwidth, so two extra
// height taps one pixel over give the slope that turns band distance into pixels for anti-aliasing.
// Every 4th band is an index contour. uOpacity is the user's setting, scaled up in the shader because
// a hairline at that alpha would not show.
private const val TOPO_SHADER = """
uniform float2 uResolution;
uniform float uDensity;
uniform float uTime;
uniform float uOpacity;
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
    float width = mix(0.75, 1.4, major) * uDensity;
    float ink = 1.0 - smoothstep(0.5 * width - 0.5, 0.5 * width + 0.5, gap);
    float alpha = clamp(ink * uOpacity * mix(1.8, 3.2, major) * uLineColor.a, 0.0, 1.0);
    return half4(half3(uLineColor.rgb * alpha), half(alpha));
}
"""

// Positions and orbit sizes are shares of the screen, radius of its mean side; orbit is turns and spin
// degrees per second of phase. Shapes index livingShapeSet() and are visited in turn.
private class Blob(val shapes: IntArray, val cx: Float, val cy: Float, val rx: Float, val ry: Float,
    val radius: Float, val orbit: Float, val spin: Float, val hueShift: Float, val offset: Float)

private val Blobs = listOf(
    Blob(intArrayOf(0, 1, 2), 0.12f, 0.16f, 0.07f, 0.05f, 0.34f, 0.020f, 5f, 0f, 0f),
    Blob(intArrayOf(3, 4, 0), 0.98f, 0.40f, 0.06f, 0.07f, 0.30f, -0.016f, -4f, 24f, 1.7f),
    Blob(intArrayOf(2, 5, 6), 0.06f, 0.74f, 0.07f, 0.04f, 0.28f, 0.018f, -6f, -20f, 3.1f),
    Blob(intArrayOf(1, 7, 3), 0.86f, 0.96f, 0.05f, 0.05f, 0.36f, -0.014f, 3.5f, 38f, 4.4f),
    Blob(intArrayOf(6, 2, 5), 0.55f, 0.52f, 0.12f, 0.09f, 0.17f, 0.024f, 7f, -34f, 2.2f),
)

private val DarkBlobLightness = floatArrayOf(0.17f, 0.21f, 0.14f, 0.24f, 0.19f)
private val LightBlobLightness = floatArrayOf(0.87f, 0.83f, 0.90f, 0.81f, 0.86f)

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private fun livingShapeSet(): List<RoundedPolygon> = listOf(MaterialShapes.SoftBurst, MaterialShapes.Cookie7Sided,
    MaterialShapes.Clover4Leaf, MaterialShapes.Puffy, MaterialShapes.Arch, MaterialShapes.Cookie9Sided,
    MaterialShapes.Flower, MaterialShapes.Oval)

private val ShapeSoftness = 12.dp

// Each shape morphs into the next of its set over the last stretch of every cycle.
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
private fun LivingShapes(clock: BackdropClock, colors: ColorScheme, opacity: Float, overWash: Boolean, dark: Boolean) {
    val morphs = remember {
        val set = livingShapeSet()
        Blobs.map { blob -> List(blob.shapes.size) { i -> Morph(set[blob.shapes[i]], set[blob.shapes[(i + 1) % blob.shapes.size]]) } }
    }
    val paths = remember { List(Blobs.size) { Path() } }
    val (hue, saturation) = hueAndSaturation(colors.primary.toArgb())
    val lightness = if (dark) DarkBlobLightness else LightBlobLightness
    val tints = Blobs.mapIndexed { i, blob ->
        Color(hsl(hue + blob.hueShift, saturation.coerceIn(0.2f, if (dark) 0.5f else 0.55f), lightness[i]))
    }
    // Tuned so the 8% default reads as a whisper; a wash is busier, so shapes over it stay fainter.
    val alpha = (opacity * if (overWash) 2.6f else 5f).coerceIn(0f, 0.9f)
    val soft = Expressive.blur && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
    Spacer(Modifier.fillMaxSize().then(if (soft) Modifier.blur(ShapeSoftness) else Modifier).drawBehind {
        val t = clock.phase
        val base = (size.width + size.height) / 2f
        Blobs.forEachIndexed { i, blob ->
            val orbit = blob.offset + t * blob.orbit * 2f * PI.toFloat()
            val cx = blob.cx * size.width + cos(orbit) * blob.rx * size.width
            val cy = blob.cy * size.height + sin(orbit) * blob.ry * size.height
            val cycle = t * 0.11f + blob.offset
            val turn = floor(cycle)
            val progress = smoothstep(((cycle - turn - 0.55f) / 0.45f).coerceIn(0f, 1f))
            val morph = morphs[i][turn.toInt().mod(blob.shapes.size)]
            val r = blob.radius * base * (1f + 0.03f * sin(t * 0.5f + i))
            val path = morph.toPath(progress, paths[i])
            withTransform({
                translate(cx - r, cy - r)
                rotate(blob.spin * t + blob.offset * 40f, pivot = Offset(r, r))
                scale(2f * r, 2f * r, pivot = Offset.Zero)
            }) { drawPath(path, tints[i], alpha = alpha) }
        }
    })
}

private fun smoothstep(x: Float): Float = x * x * (3f - 2f * x)
