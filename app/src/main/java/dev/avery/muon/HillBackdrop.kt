package dev.avery.muon

import android.content.SharedPreferences
import android.graphics.RuntimeShader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.flow.first
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/** Under [BackdropStyle.Hills]: what stands on the land. */
enum class HillSpot { None, Cover, Corner, Two }

internal fun hillSpotLabel(spot: HillSpot): String = when (spot) {
    HillSpot.None -> "None"
    HillSpot.Cover -> "Cover"
    HillSpot.Corner -> "Corner"
    HillSpot.Two -> "Two"
}

/** [light] is how much high ground glows and [kick] how far a kick moves the lines, both 1 as designed. */
data class HillLook(
    val spot: HillSpot = HillSpot.Corner,
    /** A kick travels out from the cover; otherwise all the land swells with it at once. */
    val ripple: Boolean = true,
    val light: Float = 1f,
    val kick: Float = 1f,
    val marks: Boolean = true,
    /** Snares, claps and hats light up the thin lines; kicks alone move the land. */
    val snaps: Boolean = true,
) {
    internal fun bounded() = copy(light = light.within(HILL_LIGHT, 1f), kick = kick.within(HILL_KICK, 1f))
}

internal val HILL_LIGHT = 0f..1f
internal val HILL_KICK = 0f..2f

private fun Float.within(range: ClosedFloatingPointRange<Float>, fallback: Float) = if (isNaN()) fallback else coerceIn(range)

internal fun SharedPreferences.hillLook(): HillLook = HillLook().let { d ->
    HillLook(HillSpot.entries.firstOrNull { it.name == getString("backdrop_hill_spot", null) } ?: d.spot,
        getBoolean("backdrop_hill_ripple", d.ripple), getFloat("backdrop_hill_light", d.light),
        getFloat("backdrop_hill_kick", d.kick), getBoolean("backdrop_hill_marks", d.marks),
        getBoolean("backdrop_hill_snaps", d.snaps)).bounded()
}

internal fun SharedPreferences.saveHillLook(look: HillLook) = edit().putString("backdrop_hill_spot", look.spot.name)
    .putBoolean("backdrop_hill_ripple", look.ripple).putFloat("backdrop_hill_light", look.light)
    .putFloat("backdrop_hill_kick", look.kick).putBoolean("backdrop_hill_marks", look.marks)
    .putBoolean("backdrop_hill_snaps", look.snaps).apply()

/** A hilltop in dp: its centre and its radius at the crests. A radius of 0 is no hill. */
internal data class HillTop(val x: Float, val y: Float, val radius: Float)

internal const val HILL_TOPS = 2
private val NO_HILL = HillTop(0f, 0f, 0f)

/**
 * Where the hilltops belong. [cover] is the cover on show, [width] and [height] the screen, all in dp;
 * [reading] is with lyrics or Up next open. Null while [HillSpot.Cover] has no cover to stand under.
 */
internal fun hillTops(spot: HillSpot, width: Float, height: Float, cover: Rect?, reading: Boolean): List<HillTop>? {
    val side = min(width, height)
    val wide = width > height
    val corner = when {
        reading -> HillTop(width - 0.04f * side, 0.15f * side, 0.31f * side)
        wide -> HillTop(width - 0.10f * side, 0.12f * side, 0.38f * side)
        else -> HillTop(width - 0.10f * side, 0.26f * side, 0.51f * side)
    }
    return when (spot) {
        HillSpot.None -> emptyList()
        // Wide enough for the bumps to show all round the cover, the small one of an open view included.
        HillSpot.Cover -> cover?.let { listOf(HillTop(it.center.x, it.center.y, 0.55f * max(it.width, it.height) + 17f)) }
        HillSpot.Corner -> listOf(corner)
        HillSpot.Two -> listOf(corner, when {
            reading -> HillTop(0.015f * side, height - 0.14f * side, 0.23f * side)
            wide -> HillTop(0.05f * side, 0.95f * height, 0.25f * side)
            else -> HillTop(0.05f * side, 0.755f * height, 0.27f * side)
        })
    }
}

private const val HILL_SPRING = 110f
private const val HILL_DAMPING = 13.5f
private const val HILL_MAX_STEP_SEC = 0.05f
private const val READING_GLIDE_SEC = 0.25f

/** The hilltops on their way to where [hillTops] puts them, each on a spring, so a new view or song never moves them in one frame. */
internal class HillMotion {
    private val at = Array(HILL_TOPS) { FloatArray(3) }
    private val speed = Array(HILL_TOPS) { FloatArray(3) }
    /** 0 with the cover on show to 1 with lyrics or Up next open. */
    var reading = 0f
        private set
    private var placed = false

    operator fun get(n: Int) = HillTop(at[n][0], at[n][1], at[n][2])

    fun settle(to: List<HillTop>, reading: Boolean) {
        for (n in 0 until HILL_TOPS) {
            val top = to.getOrNull(n)
            if (top != null) { at[n][0] = top.x; at[n][1] = top.y }
            at[n][2] = top?.radius ?: 0f
            speed[n].fill(0f)
        }
        this.reading = if (reading) 1f else 0f
        placed = true
    }

    fun settled(to: List<HillTop>, reading: Boolean): Boolean = placed && this.reading == (if (reading) 1f else 0f) &&
        (0 until HILL_TOPS).all { n ->
            val top = to.getOrNull(n)
            speed[n].all { it == 0f } && at[n][2] == (top?.radius ?: 0f) && (top == null || at[n][0] == top.x && at[n][1] == top.y)
        }

    fun step(to: List<HillTop>, reading: Boolean, dtSec: Float) {
        if (!placed) return settle(to, reading)
        val dt = dtSec.coerceIn(0f, HILL_MAX_STEP_SEC)
        val target = if (reading) 1f else 0f
        this.reading += (target - this.reading) * (1f - exp(-dt / READING_GLIDE_SEC))
        if (abs(this.reading - target) < 0.002f) this.reading = target
        for (n in 0 until HILL_TOPS) {
            val top = to.getOrNull(n)
            // A new hill grows where it belongs, rather than flying in from where the last one was.
            if (top != null && at[n][2] < 1f) { at[n][0] = top.x; at[n][1] = top.y }
            val goal = floatArrayOf(top?.x ?: at[n][0], top?.y ?: at[n][1], top?.radius ?: 0f)
            repeat(HILL_SUBSTEPS) {
                val h = dt / HILL_SUBSTEPS
                for (k in 0..2) {
                    speed[n][k] += (HILL_SPRING * (goal[k] - at[n][k]) - HILL_DAMPING * speed[n][k]) * h
                    at[n][k] += speed[n][k] * h
                }
            }
            if ((0..2).all { abs(goal[it] - at[n][it]) < 0.05f && abs(speed[n][it]) < 0.5f }) {
                goal.copyInto(at[n])
                speed[n].fill(0f)
            }
            at[n][2] = max(0f, at[n][2])
        }
    }

    private companion object { const val HILL_SUBSTEPS = 4 }
}

// In contour levels, about 17 dp apart on a slope.
private const val KICK_LEVELS = 0.23f
private const val HILL_SWELL = 0.012f
internal const val RIPPLE_SLOTS = 12
/**
 * A ripple crosses the whole screen in this time. Much slower, and far from the hill each kick arrives during the
 * next one, which reads as late rather than as a wave.
 */
internal const val RIPPLE_SEC = 0.08f
internal const val RIPPLE_SLOT_SEC = RIPPLE_SEC / (RIPPLE_SLOTS - 1)

/** From the edge of [hill] to the furthest corner of a [width] by [height] screen. */
internal fun rippleReach(hill: HillTop, width: Float, height: Float): Float =
    max(1f, hypot(max(hill.x, width - hill.x), max(hill.y, height - hill.y)) - hill.radius)

private const val RISE_QUIET = 0.74f
private const val RISE_LOUD = 0.34f
private const val RISE_STEADY = 0.95f

/** How high the land is: [macro] raises it with the song's loudness. Without [pulsing] it keeps one height. */
internal fun hillRise(macro: Float, pulsing: Boolean): Float =
    if (pulsing) RISE_QUIET + RISE_LOUD * macro.coerceIn(0f, 1f) else RISE_STEADY

/** The last kicks as they were shown, so a ripple can pass a point after it has left the hilltop. */
internal class KickTrail {
    private val times = LongArray(SLOTS)
    private val values = FloatArray(SLOTS)
    private var n = 0L

    fun add(nanos: Long, value: Float) {
        val last = if (n > 0) times[((n - 1) % SLOTS).toInt()] else Long.MIN_VALUE
        if (nanos <= last) return
        times[(n % SLOTS).toInt()] = nanos
        values[(n % SLOTS).toInt()] = value
        n++
    }

    /** Fills [into] with what was shown [RIPPLE_SLOT_SEC] times its index before [nanos]. */
    fun read(nanos: Long, into: FloatArray) {
        var k = n - 1
        val oldest = max(0L, n - SLOTS)
        for (i in into.indices) {
            val at = nanos - (i * RIPPLE_SLOT_SEC * 1e9f).toLong()
            while (k >= oldest && times[(k % SLOTS).toInt()] > at) k--
            if (k < oldest) { into[i] = 0f; continue }
            val a = (k % SLOTS).toInt()
            into[i] = if (k == n - 1) values[a] else {
                val b = ((k + 1) % SLOTS).toInt()
                lerp(values[a], values[b], ((at - times[a]).toDouble() / (times[b] - times[a])).toFloat())
            }
        }
    }

    // A whole ripple at 120 frames a second, with room to spare.
    private companion object { const val SLOTS = 32 }
}

private const val CORNER_INSET_FACTOR = 0.29289322f
private const val COVER_HOLE_MARGIN_DP = 2f
private const val COVER_HOLE_MIN_DP = 64f
private const val LOWER_BLUR_TOP_FRACTION = 0.54f
private const val LOWER_BLUR_MARGIN_DP = 12f

/**
 * Largest integer-pixel rectangle safely inside a rounded [cover] rect (in pixels), kept above any
 * [lowerBlur] blur zone. Returns null when too small to be worth splitting the draw into four strips.
 */
internal fun opaqueCoverHole(cover: Rect, screen: Size, density: Float, lowerBlur: Boolean): Rect? {
    if (cover.width <= 0f || cover.height <= 0f || screen.width <= 0f || screen.height <= 0f || density <= 0f) return null
    val cornerPx = coverCorner(cover.width, NOW_PLAYING_COVER_CORNER.value * density)
    val inset = cornerPx * CORNER_INSET_FACTOR + COVER_HOLE_MARGIN_DP * density
    val left = ceil(max(0f, cover.left + inset))
    val top = ceil(max(0f, cover.top + inset))
    val right = floor(min(screen.width, cover.right - inset))
    val maxBottom = if (lowerBlur) min(screen.height, screen.height * LOWER_BLUR_TOP_FRACTION - LOWER_BLUR_MARGIN_DP * density)
        else screen.height
    val bottom = floor(min(maxBottom, cover.bottom - inset))
    val minPx = COVER_HOLE_MIN_DP * density
    if (right - left < minPx || bottom - top < minPx) return null
    return Rect(left, top, right, bottom)
}

/** Non-overlapping strips covering [screen] outside [hole]. */
internal fun surroundRects(screen: Size, hole: Rect): List<Rect> = buildList(4) {
    if (hole.top > 0f) add(Rect(0f, 0f, screen.width, hole.top))
    if (hole.bottom < screen.height) add(Rect(0f, hole.bottom, screen.width, screen.height))
    if (hole.left > 0f) add(Rect(0f, hole.top, hole.left, hole.bottom))
    if (hole.right < screen.width) add(Rect(hole.right, hole.top, screen.width, hole.bottom))
}

/**
 * Contours of open land with the big shape as a hilltop, ground and all. [cover] is the cover on show in
 * pixels, read as it moves. Needs [RuntimeShader]; before Android 13 the big shape shows alone.
 */
@Composable
internal fun HillBackdrop(clock: BackdropClock, colors: ColorScheme, look: HillLook, opacity: Float, overWash: Boolean,
    softInk: Boolean, pulsing: Boolean, reading: Boolean, cover: () -> Rect?,
    coverHole: () -> Rect? = { null }, lowerBlur: Boolean = false) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Hills(clock, colors, look, opacity, overWash, softInk, pulsing, reading, cover, coverHole, lowerBlur)
    else if (look.spot != HillSpot.None) BigShape(clock, colors, opacity, overWash, tide = false)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun Hills(clock: BackdropClock, colors: ColorScheme, look: HillLook, opacity: Float, overWash: Boolean,
    softInk: Boolean, pulsing: Boolean, reading: Boolean, cover: () -> Rect?, coverHole: () -> Rect?, lowerBlur: Boolean) {
    // A shader the device's compiler rejects leaves the ground bare rather than crashing the player.
    val shader = remember { runCatching { RuntimeShader(HILL_SHADER) }.getOrNull() } ?: return
    val brush = remember(shader) { ShaderBrush(shader) }
    val context = LocalContext.current
    val animate = remember(context) { systemAnimationsOn(context) }
    val motion = remember { HillMotion() }
    val trail = remember { KickTrail() }
    val kicks = remember { FloatArray(RIPPLE_SLOTS) }
    var screen by remember { mutableStateOf(Size.Zero) }
    val density = LocalDensity.current.density
    var moved by remember { mutableLongStateOf(0L) }
    val spot by rememberUpdatedState(look.spot)
    val open by rememberUpdatedState(reading)
    val coverPx by rememberUpdatedState(cover)
    val coverHolePx by rememberUpdatedState(coverHole)
    val lowerBlurOn by rememberUpdatedState(lowerBlur)
    fun coverDp(): Rect? = coverPx()?.let { Rect(it.left / density, it.top / density, it.right / density, it.bottom / density) }
    // Without a cover to stand under, a hill stays where it is.
    fun tops(): List<HillTop> = hillTops(spot, screen.width, screen.height, coverDp(), open) ?: listOf(motion[0])
    LaunchedEffect(animate, density) {
        if (!animate) return@LaunchedEffect
        // Apart from the song's clock, as lyrics open and close while paused too.
        while (true) {
            snapshotFlow { screen != Size.Zero && !motion.settled(tops(), open) }.first { it }
            var last = withFrameNanos { it }
            while (!motion.settled(tops(), open)) {
                val now = withFrameNanos { it }
                motion.step(tops(), open, (now - last) / 1e9f)
                last = now
                moved = now
            }
        }
    }
    val dark = colors.background.luminance() < 0.5f
    val ink = backdropLineInk(colors, softInk)
    // A light wash is stronger than the theme's own pale colours, which look grey on it, so there the song's
    // colour tints the wash instead.
    val tint = overWash && !dark
    val pale = if (tint) colors.primary else colors.primaryContainer
    val shape = if (tint) colors.primary.copy(alpha = 0.22f)
        else androidx.compose.ui.graphics.lerp(pale, colors.primary, if (dark) 0.20f else 0.16f)
    val shade = if (tint) 0.20f else (if (dark) 0.95f else 0.92f) * (if (overWash) 0.8f else 1f)
    val strength = opacity / BACKDROP_OPACITY_MAX
    Spacer(Modifier.fillMaxSize().drawWithCache {
        val dp = Size(size.width / density, size.height / density)
        shader.setFloatUniform("uDensity", density)
        shader.setFloatUniform("uInk", ink.red, ink.green, ink.blue)
        shader.setFloatUniform("uPale", pale.red, pale.green, pale.blue)
        shader.setFloatUniform("uShape", shape.red, shape.green, shape.blue, shape.alpha)
        shader.setFloatUniform("uLight", look.light * shade, if (dark) 0.14f else 0.10f)
        // Sideways the controls are beside the cover, not below it.
        val low = if (dp.width > dp.height) 10f else 0.59f
        shader.setFloatUniform("uDim", low * dp.height, (low + 0.11f) * dp.height)
        shader.setFloatUniform("uMarks", if (look.marks) 1f else 0f)
        onDrawBehind {
            moved
            screen = dp
            if (!animate) motion.settle(tops(), open)
            val t = clock.phase
            val kick = clock.accent * look.kick
            trail.add(clock.frameNanos, kick)
            if (look.ripple) trail.read(clock.frameNanos, kicks) else kicks.fill(kick)
            shader.setFloatUniform("uDrift", t * LAND_DP_PER_SEC, -0.4f * t * LAND_DP_PER_SEC)
            shader.setFloatUniform("uTurn", wrapTurns(t.toDouble() * LAND_TURN_PER_SEC),
                wrapTurns(1.3 * t.toDouble() * LAND_TURN_PER_SEC))
            shader.setFloatUniform("uRise", LAND_LEVELS * hillRise(clock.macro, pulsing) * (1f - 0.35f * motion.reading))
            shader.setFloatUniform("uLines", strength * (1f - 0.3f * motion.reading))
            shader.setFloatUniform("uKicks0", kicks[0], kicks[1], kicks[2], kicks[3])
            shader.setFloatUniform("uKicks1", kicks[4], kicks[5], kicks[6], kicks[7])
            shader.setFloatUniform("uKicks2", kicks[8], kicks[9], kicks[10], kicks[11])
            shader.setFloatUniform("uSnap", if (look.snaps) (clock.snap * look.kick).coerceAtMost(1f) else 0f)
            shader.setFloatUniform("uKickLevels", KICK_LEVELS)
            val a = motion[0]
            val b = motion[1]
            val swell = 1f + HILL_SWELL * kick
            val ra = a.radius * swell
            val rb = b.radius * swell
            val wa = 0.07f * t
            val wb = -0.09f * t
            shader.setFloatUniform("uHillA", a.x, a.y, if (ra > 1f) ra / HILL_CREST_SCALE else 0f)
            shader.setFloatUniform("uHillB", b.x, b.y, if (rb > 1f) rb / HILL_CREST_SCALE else 0f)
            shader.setFloatUniform("uHillRot", cos(wa), sin(wa), cos(wb), sin(wb))
            val from = if (a.radius > 0f) a else coverDp()?.let { HillTop(it.center.x, it.center.y, 0.5f * it.width) } ?: NO_HILL
            shader.setFloatUniform("uFrom", from.x, from.y, from.radius)
            shader.setFloatUniform("uRipple", if (look.ripple) (RIPPLE_SLOTS - 1) / rippleReach(from, dp.width, dp.height) else 0f)
            val hole = coverHolePx()?.let { opaqueCoverHole(it, size, density, lowerBlurOn) }
            if (hole == null) {
                drawRect(brush)
            } else {
                if (hole.top > 0f) drawRect(brush, Offset.Zero, Size(size.width, hole.top))
                if (hole.bottom < size.height) drawRect(brush, Offset(0f, hole.bottom), Size(size.width, size.height - hole.bottom))
                if (hole.left > 0f) drawRect(brush, Offset(0f, hole.top), Size(hole.left, hole.height))
                if (hole.right < size.width) drawRect(brush, Offset(hole.right, hole.top), Size(size.width - hole.right, hole.height))
            }
        }
    })
}

private const val LAND_DP_PER_SEC = 3.2f
private const val LAND_TURN_PER_SEC = 0.045f
private const val LAND_LEVELS = 6.6f
private const val HILL_CREST_SCALE = 1.062f

/** Wraps [radians] to turns in [0, 1) so the shader's gradient phase stays bounded over long sessions. */
internal fun wrapTurns(radians: Double): Float {
    val turns = (radians / (2.0 * PI)) % 1.0
    val wrapped = (if (turns < 0.0) turns + 1.0 else turns).toFloat()
    return if (wrapped >= 1f) 0f else wrapped
}

/**
 * Heights are in contour levels: a line runs wherever one is whole. The land is two octaves of simplex noise
 * whose gradients turn in place, which gives its slope exactly, so a pixel needs no neighbours' noise. Beside a
 * hilltop only the distance from it counts, so no line can touch it.
 */
internal const val HILL_SHADER = """
uniform float uDensity;
uniform float2 uDrift;
uniform float2 uTurn;
uniform float uRise;
uniform half uLines;
uniform half2 uLight;
uniform float2 uDim;
uniform half uMarks;
uniform half4 uKicks0;
uniform half4 uKicks1;
uniform half4 uKicks2;
uniform half uKickLevels;
uniform half uSnap;
uniform float uRipple;
uniform float3 uFrom;
uniform float3 uHillA;
uniform float3 uHillB;
uniform float4 uHillRot;
uniform half3 uInk;
uniform half3 uPale;
uniform half4 uShape;

float3 permute(float3 x) {
    x = ((x * 34.0) + 10.0) * x;
    return x - floor(x * (1.0 / 289.0)) * 289.0;
}

// The noise at p and its slope. turnTurns is wrapped to [0, 1) turns; minimax degree-7 avoids SFU cos/sin.
float3 land(float2 p, float turnTurns) {
    float2 i = floor(p + dot(p, float2(0.366025403784439)));
    float2 a = p - i + dot(i, float2(0.211324865405187));
    float2 s = (a.x > a.y) ? float2(1.0, 0.0) : float2(0.0, 1.0);
    float2 b = a - s + 0.211324865405187;
    float2 c = a - 0.577350269189626;
    i = i - floor(i * (1.0 / 289.0)) * 289.0;
    float3 h = permute(permute(i.y + float3(0.0, s.y, 1.0)) + i.x + float3(0.0, s.x, 1.0));
    // Neighbouring gradients turn opposite ways, so the land rises and sinks instead of swirling.
    float3 sgn = 1.0 - 2.0 * (h - 2.0 * floor(h * 0.5));
    float3 uc = fract(h * (1.0 / 289.0) + turnTurns * sgn);
    float3 us = fract(uc + 0.75);
    float3 tc = 4.0 * abs(uc - 0.5) - 1.0;
    float3 ts = 4.0 * abs(us - 0.5) - 1.0;
    float3 tc2 = tc * tc;
    float3 ts2 = ts * ts;
    float3 gx = tc * (1.5707910 + tc2 * (-0.6458927 + tc2 * (0.0794340 - 0.0043329 * tc2)));
    float3 gy = ts * (1.5707910 + ts2 * (-0.6458927 + ts2 * (0.0794340 - 0.0043329 * ts2)));
    float3 x = float3(a.x, b.x, c.x);
    float3 y = float3(a.y, b.y, c.y);
    float3 w = max(0.5 - x * x - y * y, 0.0);
    float3 w3 = w * w * w;
    float3 w4 = w3 * w;
    float3 d = gx * x + gy * y;
    return 130.0 * float3(dot(w4, d), dot(w4, gx) - 8.0 * dot(w3 * d, x), dot(w4, gy) - 8.0 * dot(w3 * d, y));
}

// Distance in dp outside a hilltop and its gradient; its bumps fade as the lines leave it.
// hill.z is crest radius / 1.062; rot is (cos w, sin w). Triple-angle avoids atan/cos.
float3 outsideGrad(float3 hill, float2 rot, float2 p) {
    float2 d = p - hill.xy;
    float r2 = dot(d, d);
    float invR = inversesqrt(max(r2, 1e-6));
    float r = r2 * invR;
    float2 u = d * invR;
    float c1 = u.x * rot.x + u.y * rot.y;
    float c3 = c1 * (4.0 * c1 * c1 - 3.0);
    float c9 = c3 * (4.0 * c3 * c3 - 3.0);
    float R = hill.z;
    float bump = 0.062 * c9;
    float q = r - R * (1.0 + bump);
    if (q <= 0.0) return float3(q, 0.0, 0.0);
    float s1 = u.y * rot.x - u.x * rot.y;
    float s3 = s1 * (3.0 - 4.0 * s1 * s1);
    float s9 = s3 * (3.0 - 4.0 * s3 * s3);
    float2 tang = float2(-u.y, u.x);
    float db = 0.558 * R * s9 * invR;
    float e = exp(-q * (1.0 / 150.0));
    float f = r - R * (1.0 + bump * e);
    float m = min(q, 8.0);
    if (f >= m) {
        float k = (R * bump * e) * (1.0 / 150.0);
        return float3(f, (1.0 + k) * u + ((e + k) * db) * tang);
    }
    return (q < 8.0) ? float3(q, u + db * tang) : float3(8.0, 0.0, 0.0);
}

float outsideDist(float3 hill, float2 rot, float2 p) {
    float2 d = p - hill.xy;
    float r2 = dot(d, d);
    float invR = inversesqrt(max(r2, 1e-6));
    float r = r2 * invR;
    float c1 = (d.x * rot.x + d.y * rot.y) * invR;
    float c3 = c1 * (4.0 * c1 * c1 - 3.0);
    float c9 = c3 * (4.0 * c3 * c3 - 3.0);
    float bump = 0.062 * c9;
    float q = r - hill.z * (1.0 + bump);
    if (q <= 0.0) return q;
    return max(r - hill.z * (1.0 + bump * exp(-q * (1.0 / 150.0))), min(q, 8.0));
}

half kickAt(half lag) {
    return dot(uKicks0, max(half4(0.0), half4(1.0) - abs(lag - half4(0.0, 1.0, 2.0, 3.0))))
         + dot(uKicks1, max(half4(0.0), half4(1.0) - abs(lag - half4(4.0, 5.0, 6.0, 7.0))))
         + dot(uKicks2, max(half4(0.0), half4(1.0) - abs(lag - half4(8.0, 9.0, 10.0, 11.0))));
}

half4 main(float2 fragCoord) {
    float px = 1.0 / uDensity;
    float2 p = fragCoord * px;
    bool hasA = uHillA.z > 0.0;
    bool hasB = uHillB.z > 0.0;
    float3 oa = hasA ? outsideGrad(uHillA, uHillRot.xy, p) : float3(1e5, 0.0, 0.0);
    float3 ob = hasB ? outsideGrad(uHillB, uHillRot.zw, p) : float3(1e5, 0.0, 0.0);
    float qa = oa.x;
    float qb = ob.x;
    float near = min(qa, qb);
    if (near < -px) return half4(uShape.rgb * uShape.a, uShape.a);

    float2 q = p + uDrift;
    float base;
    float2 grad;
    if (near <= 0.0) {
        base = 6.55;
        grad = float2(0.0);
    } else if (near <= 8.0) {
        base = 6.55 - near * (1.0 / 18.0);
        grad = (qa <= qb ? oa.yz : ob.yz) * (-px / 18.0);
    } else {
        float3 n1 = land(q * float2(1.0 / 390.0, 1.1 / 390.0), uTurn.x);
        float3 n2 = land(q * (1.0 / 190.0) + float2(3.3, -1.7), uTurn.y);
        float level = uRise * (0.75 * n1.x + 0.25 * n2.x);
        float2 climb = uRise * px * (n1.yz * float2(0.75 / 390.0, 0.75 * 1.1 / 390.0) + n2.yz * (0.25 / 190.0));
        if (!hasA && !hasB) {
            base = level;
            grad = climb;
        } else {
            float ea = hasA ? exp(-qa * (1.0 / 108.0)) : 0.0;
            float eb = hasB ? exp(-qb * (1.0 / 108.0)) : 0.0;
            float ta = hasA ? clamp((qa - 8.0) * (1.0 / 222.0), 0.0, 1.0) : 1.0;
            float tb = hasB ? clamp((qb - 8.0) * (1.0 / 222.0), 0.0, 1.0) : 1.0;
            float wa = ta * ta * (3.0 - 2.0 * ta);
            float wb = tb * tb * (3.0 - 2.0 * tb);
            float dwa = (6.0 / 222.0) * ta * (1.0 - ta);
            float dwb = (6.0 / 222.0) * tb * (1.0 - tb);
            float free = level + 7.55 * (ea + eb);
            float ga = 6.55 - qa * (1.0 / 18.0);
            float gb = 6.55 - qb * (1.0 / 18.0);
            float wab = wa * wb;
            base = free * wab + (1.0 - wa) * ga + (1.0 - wb) * gb;
            float dha = hasA ? (wab * (-7.55 / 108.0) * ea + (free * wb - ga) * dwa - (1.0 - wa) * (1.0 / 18.0)) : 0.0;
            float dhb = hasB ? (wab * (-7.55 / 108.0) * eb + (free * wa - gb) * dwb - (1.0 - wb) * (1.0 / 18.0)) : 0.0;
            grad = wab * climb + px * (dha * oa.yz + dhb * ob.yz);
        }
    }
    float slope = max(length(grad), 1e-5);

    // A kick lifts the ground, so its lines move away from the tops and come back.
    half kick = uKicks0.x;
    if (uRipple > 0.0) {
        float away = max(0.0, length(p - uFrom.xy) - uFrom.z);
        kick = kickAt(half(min(away * uRipple, 11.0)));
    }
    float v = base + float(uKickLevels * kick) * clamp(near * (1.0 / 18.0), 0.0, 1.0);

    half up = half(clamp((v + 5.5) * (1.0 / 12.0), 0.0, 1.0));
    half nearGlow = half(smoothstep(0.0, 120.0, near));
    half dimGlow = half(smoothstep(uDim.x, uDim.y, p.y));
    half glow = up * (half(0.42) + half(0.58) * nearGlow) * (half(1.0) - half(0.6) * dimGlow);
    half shade = uLight.x * glow * (half(0.55) + half(0.45) * glow);
    half3 color = mix(uPale, uInk, uLight.y * glow * glow) * shade;
    // Under one step of 8-bit colour, against bands in the dark.
    float grain = fract(52.9829189 * fract(dot(fragCoord, float2(0.06711056, 0.00583715)))) - 0.5;
    half alpha = clamp(shade + half(grain) * step(half(0.001), shade) * half(1.0 / 255.0), half(0.0), half(1.0));

    float k = floor(v + 0.5);
    half bold = half(1.0 - step(0.5, k - 4.0 * floor(k * 0.25)));
    half hDens = half(uDensity);
    half width = mix(half(1.1) + half(0.3) * uSnap, half(1.9) + half(0.8) * kick, bold) * hDens;
    half distPx = half(min(abs(v - k) / slope, 64.0));
    half line = half(1.0) - smoothstep(half(0.5) * width - half(0.5), half(0.5) * width + half(0.5), distPx);
    line *= mix(half(0.26) + half(0.42) * uSnap, half(0.50) + half(0.20) * kick, bold) * (half(0.5) + half(0.7) * up);

    float2 m = q * (1.0 / 96.0);
    float2 tick = abs(fract(m) - 0.5) * 96.0;
    if (uMarks > half(0.5) && max(tick.x, tick.y) < 6.0) {
        float2 mid = (floor(m) + 0.5) * 96.0 - uDrift;
        float room = min(hasA ? outsideDist(uHillA, uHillRot.xy, mid) : 1e5, hasB ? outsideDist(uHillB, uHillRot.zw, mid) : 1e5);
        half2 r = half2(tick) * hDens;
        half arms = (half(1.0) - smoothstep(half(0.6) * hDens - half(0.5), half(0.6) * hDens + half(0.5), min(r.x, r.y)))
            * (half(1.0) - smoothstep(half(4.5) * hDens - half(0.5), half(4.5) * hDens + half(0.5), max(r.x, r.y)));
        line = max(line, (half(0.31) + half(0.45) * uSnap) * arms * half(smoothstep(12.0, 20.0, room)));
    }
    line = clamp(line * uLines, half(0.0), half(1.0));
    color = mix(color, uInk, line);
    alpha = mix(alpha, half(1.0), line);
    half top = half(clamp(0.5 - near * uDensity, 0.0, 1.0));
    color = mix(color, uShape.rgb * uShape.a, top);
    alpha = mix(alpha, uShape.a, top);
    return half4(min(color, half3(alpha)), alpha);
}
"""
