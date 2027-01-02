package dev.avery.muon

import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.os.Build
import androidx.annotation.RequiresApi
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.ShaderBrush
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.flow.first
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.ShortBuffer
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

/** The big shape as a hilltop, in dp: its centre and its radius at the crests. */
internal data class HillTop(val x: Float, val y: Float, val radius: Float)

/** Where the hilltop belongs on a [width] by [height] screen in dp. [reading] is with lyrics or Up next open. */
internal fun hillTop(width: Float, height: Float, reading: Boolean): HillTop {
    val side = min(width, height)
    return when {
        reading -> HillTop(width - 0.04f * side, 0.15f * side, 0.31f * side)
        width > height -> HillTop(width - 0.10f * side, 0.12f * side, 0.38f * side)
        else -> HillTop(width - 0.10f * side, 0.26f * side, 0.51f * side)
    }
}

private const val HILL_SPRING = 110f
private const val HILL_DAMPING = 13.5f
private const val HILL_MAX_STEP_SEC = 0.05f
private const val READING_GLIDE_SEC = 0.25f

/** The hilltop on its way to where [hillTop] puts it, on a spring, so opening a view never moves it in one frame. */
internal class HillMotion {
    private val at = FloatArray(3)
    private val speed = FloatArray(3)
    /** 0 with the cover on show to 1 with lyrics or Up next open. */
    var reading = 0f
        private set
    var placed = false
        private set

    val top get() = HillTop(at[0], at[1], at[2])

    private fun rest(on: HillTop) {
        at[0] = on.x; at[1] = on.y; at[2] = on.radius
        speed.fill(0f)
    }

    fun settle(to: HillTop, reading: Boolean) {
        rest(to)
        this.reading = if (reading) 1f else 0f
        placed = true
    }

    fun settled(to: HillTop, reading: Boolean): Boolean =
        placed && this.reading == (if (reading) 1f else 0f) && top == to && speed.all { it == 0f }

    fun step(to: HillTop, reading: Boolean, dtSec: Float) {
        if (!placed) return settle(to, reading)
        val dt = dtSec.coerceIn(0f, HILL_MAX_STEP_SEC)
        val target = if (reading) 1f else 0f
        this.reading += (target - this.reading) * (1f - exp(-dt / READING_GLIDE_SEC))
        if (abs(this.reading - target) < 0.002f) this.reading = target
        val goal = floatArrayOf(to.x, to.y, to.radius)
        repeat(HILL_SUBSTEPS) {
            val h = dt / HILL_SUBSTEPS
            for (k in 0..2) {
                speed[k] += (HILL_SPRING * (goal[k] - at[k]) - HILL_DAMPING * speed[k]) * h
                at[k] += speed[k] * h
            }
        }
        if ((0..2).all { abs(goal[it] - at[it]) < 0.05f && abs(speed[it]) < 0.5f }) rest(to)
    }

    private companion object { const val HILL_SUBSTEPS = 4 }
}

// How far a kick moves the lines.
private const val HILL_KICK = 0.95f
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

/** How high the land is: [macro] raises it with the song's loudness. */
internal fun hillRise(macro: Float): Float = RISE_QUIET + RISE_LOUD * macro.coerceIn(0f, 1f)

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

/** Contours of open land with the big shape as a hilltop, ground and all. Needs [RuntimeShader]; before Android 13 the big shape shows alone. */
@Composable
internal fun HillBackdrop(clock: BackdropClock, colors: ColorScheme, overWash: Boolean, reading: Boolean) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) Hills(clock, colors, overWash, reading)
    else BigShape(clock, colors, overWash)
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
@Composable
private fun Hills(clock: BackdropClock, colors: ColorScheme, overWash: Boolean, reading: Boolean) {
    // A shader the device's compiler rejects leaves the ground bare rather than crashing the player.
    val shader = remember { runCatching { RuntimeShader(HILL_SHADER) }.getOrNull() } ?: return
    val brush = remember(shader) { ShaderBrush(shader) }
    val context = LocalContext.current
    val animate = remember(context) { systemAnimationsOn(context) }
    val motion = remember { HillMotion() }
    val trail = remember { KickTrail() }
    val kicks = remember { FloatArray(RIPPLE_SLOTS) }
    val landField = remember { LandFieldBuffer() }
    DisposableEffect(landField) { onDispose { landField.release() } }
    var screen by remember { mutableStateOf(Size.Zero) }
    val density = LocalDensity.current.density
    var moved by remember { mutableLongStateOf(0L) }
    val open by rememberUpdatedState(reading)
    fun place() = hillTop(screen.width, screen.height, open)
    LaunchedEffect(animate, density) {
        if (!animate) return@LaunchedEffect
        // Apart from the song's clock, as lyrics open and close while paused too.
        while (true) {
            snapshotFlow { screen != Size.Zero && !motion.settled(place(), open) }.first { it }
            var last = withFrameNanos { it }
            while (!motion.settled(place(), open)) {
                val now = withFrameNanos { it }
                motion.step(place(), open, (now - last) / 1e9f)
                last = now
                moved = now
            }
        }
    }
    val dark = colors.background.luminance() < 0.5f
    val ink = colors.primary
    // A light wash is stronger than the theme's own pale colours, which look grey on it, so there the song's
    // colour tints the wash instead.
    val tint = overWash && !dark
    val pale = if (tint) colors.primary else colors.primaryContainer
    val shape = if (tint) colors.primary.copy(alpha = 0.22f)
        else androidx.compose.ui.graphics.lerp(pale, colors.primary, if (dark) 0.20f else 0.16f)
    val shade = if (tint) 0.20f else (if (dark) 0.95f else 0.92f) * (if (overWash) 0.8f else 1f)
    Spacer(Modifier.fillMaxSize().drawWithCache {
        val dp = Size(size.width / density, size.height / density)
        shader.setFloatUniform("uDensity", density)
        shader.setFloatUniform("uInk", ink.red, ink.green, ink.blue)
        shader.setFloatUniform("uPale", pale.red, pale.green, pale.blue)
        shader.setFloatUniform("uShape", shape.red, shape.green, shape.blue, shape.alpha)
        shader.setFloatUniform("uLight", shade, if (dark) 0.14f else 0.10f)
        // Sideways the controls are beside the cover, not below it.
        val low = if (dp.width > dp.height) 10f else 0.59f
        shader.setFloatUniform("uDim", low * dp.height, (low + 0.11f) * dp.height)
        onDrawBehind {
            moved
            screen = dp
            if (dp.width <= 0f || dp.height <= 0f) return@onDrawBehind
            if (!animate || !motion.placed) motion.settle(place(), open)
            val t = clock.phase
            val kick = clock.accent * HILL_KICK
            trail.add(clock.frameNanos, kick)
            trail.read(clock.frameNanos, kicks)
            val driftX = t * LAND_DP_PER_SEC
            val driftY = -0.4f * t * LAND_DP_PER_SEC
            val turn1 = t.toDouble() * LAND_TURN_PER_SEC
            val turn2 = 1.3 * turn1
            landField.bind(shader, dp.width, dp.height, driftX, driftY,
                cos(turn1).toFloat(), sin(turn1).toFloat(), cos(turn2).toFloat(), sin(turn2).toFloat())
            shader.setFloatUniform("uDrift", driftX, driftY)
            shader.setFloatUniform("uRise", LAND_LEVELS * hillRise(clock.macro) * (1f - 0.35f * motion.reading))
            shader.setFloatUniform("uLines", 1f - 0.3f * motion.reading)
            shader.setFloatUniform("uKicks0", kicks[0], kicks[1], kicks[2], kicks[3])
            shader.setFloatUniform("uKicks1", kicks[4], kicks[5], kicks[6], kicks[7])
            shader.setFloatUniform("uKicks2", kicks[8], kicks[9], kicks[10], kicks[11])
            shader.setFloatUniform("uSnap", (clock.snap * HILL_KICK).coerceAtMost(1f))
            shader.setFloatUniform("uKickLevels", KICK_LEVELS)
            val hill = motion.top
            val turned = 0.07f * t
            shader.setFloatUniform("uHill", hill.x, hill.y, hill.radius * (1f + HILL_SWELL * kick) / HILL_CREST_SCALE)
            shader.setFloatUniform("uHillRot", cos(turned), sin(turned))
            shader.setFloatUniform("uFrom", hill.x, hill.y, hill.radius)
            shader.setFloatUniform("uRipple", (RIPPLE_SLOTS - 1) / rippleReach(hill, dp.width, dp.height))
            drawRect(brush)
        }
    })
}

private const val LAND_DP_PER_SEC = 3.2f
private const val LAND_TURN_PER_SEC = 0.045f
private const val LAND_LEVELS = 6.6f
private const val HILL_CREST_SCALE = 1.062f
internal const val LAND_GRID_STEP_DP = 12f
internal const val LAND_RING_SIZE = 4
private const val BASIS_STRIDE = 12

internal fun nextLandSlot(slot: Int): Int = (slot + 1) % LAND_RING_SIZE

private val GRAD_COS = FloatArray(289) { cos(it * (2.0 * PI / 289.0)).toFloat() }
private val GRAD_SIN = FloatArray(289) { sin(it * (2.0 * PI / 289.0)).toFloat() }

private fun mod289(x: Float): Float = x - floor(x * (1f / 289f)) * 289f
private fun permute(x: Float): Float = mod289(((x * 34f) + 10f) * x)

/**
 * Evaluates the time-independent (cos, sin) basis for one simplex octave at ([px], [py]):
 * `land(p, turn) = C * cos(turn) + S * sin(turn)` for value and both partial derivatives.
 * Writes `[vc, dxc, dyc, vs, dxs, dys]` at [out]..[out+5].
 */
internal fun evalLandOctaveBasis(px: Float, py: Float, out: FloatArray) {
    val sk = (px + py) * 0.3660254f
    val ix0 = floor(px + sk)
    val iy0 = floor(py + sk)
    val un = (ix0 + iy0) * 0.21132487f
    val ax = px - ix0 + un
    val ay = py - iy0 + un
    val sx = if (ax > ay) 1f else 0f
    val sy = 1f - sx
    val bx = ax - sx + 0.21132487f
    val by = ay - sy + 0.21132487f
    val cx = ax - 0.57735026f
    val cy = ay - 0.57735026f
    val ix = mod289(ix0)
    val iy = mod289(iy0)
    var vc = 0f
    var dxc = 0f
    var dyc = 0f
    var vs = 0f
    var dxs = 0f
    var dys = 0f
    for (k in 0..2) {
        val x = when (k) { 0 -> ax; 1 -> bx; else -> cx }
        val y = when (k) { 0 -> ay; 1 -> by; else -> cy }
        val w = 0.5f - x * x - y * y
        if (w <= 0f) continue
        val ox = when (k) { 0 -> 0f; 1 -> sx; else -> 1f }
        val oy = when (k) { 0 -> 0f; 1 -> sy; else -> 1f }
        val h = permute(permute(iy + oy) + ix + ox).toInt().let { if (it < 0) it + 289 else if (it >= 289) it - 289 else it }
        val ch = GRAD_COS[h]
        val sh = GRAD_SIN[h]
        val sgn = if ((h and 1) == 0) 1f else -1f
        val w3 = w * w * w
        val w4 = w3 * w
        val dc = ch * x + sh * y
        val ds = sgn * (-sh * x + ch * y)
        vc += w4 * dc
        dxc += w4 * ch - 8f * w3 * dc * x
        dyc += w4 * sh - 8f * w3 * dc * y
        vs += w4 * ds
        dxs += w4 * (-sgn * sh) - 8f * w3 * ds * x
        dys += w4 * (sgn * ch) - 8f * w3 * ds * y
    }
    out[0] = 130f * vc
    out[1] = 130f * dxc
    out[2] = 130f * dyc
    out[3] = 130f * vs
    out[4] = 130f * dxs
    out[5] = 130f * dys
}

internal fun shiftFloatGrid(data: FloatArray, gw: Int, gh: Int, stride: Int, dx: Int, dy: Int) {
    val copyCols = gw - abs(dx)
    val srcX = max(0, dx)
    val dstX = max(0, -dx)
    val count = copyCols * stride
    val rowStride = gw * stride
    if (dy >= 0) {
        for (y in 0 until gh - dy) {
            System.arraycopy(data, (y + dy) * rowStride + srcX * stride, data, y * rowStride + dstX * stride, count)
        }
    } else {
        for (y in gh - 1 downTo -dy) {
            System.arraycopy(data, (y + dy) * rowStride + srcX * stride, data, y * rowStride + dstX * stride, count)
        }
    }
}

internal fun packHermiteShorts(out: ShortArray, index: Int, vNorm: Float, gxEnc: Float, gyEnc: Float) {
    val rHalf = (vNorm.toRawBits() - 0x37FFF000) ushr 13
    val rVal = Float.fromBits((rHalf shl 13) + 0x38000000)
    val aEnc = 0.5f + (vNorm - rVal) * 1024f
    out[index] = rHalf.toShort()
    out[index + 1] = ((gxEnc.toRawBits() - 0x37FFF000) ushr 13).toShort()
    out[index + 2] = ((gyEnc.toRawBits() - 0x37FFF000) ushr 13).toShort()
    out[index + 3] = ((aEnc.toRawBits() - 0x37FFF000) ushr 13).toShort()
}

// HWUI wraps mutable bitmaps into SkImage without copying pixels; rotating avoids mutating an in-flight frame.
@RequiresApi(Build.VERSION_CODES.TIRAMISU)
internal class FieldBitmapRing {
    private var bytes: ByteBuffer? = null
    private var shortBuf: ShortBuffer? = null
    private val bitmaps = arrayOfNulls<Bitmap>(LAND_RING_SIZE)
    private var slot = 0
    private var width = 0
    private var height = 0

    val ready: Boolean get() = bitmaps[0] != null

    fun upload(shader: RuntimeShader, uniform: String, gw: Int, gh: Int, shorts: ShortArray) {
        if (bitmaps[0] == null || gw != width || gh != height) {
            // Drop references without recycle() so SkPixelRef keeps any in-flight RenderThread frame intact.
            bitmaps.fill(null)
            val buf = ByteBuffer.allocateDirect(gw * gh * 8).order(ByteOrder.nativeOrder())
            bytes = buf
            shortBuf = buf.asShortBuffer()
            for (i in 0 until LAND_RING_SIZE) {
                bitmaps[i] = Bitmap.createBitmap(gw, gh, Bitmap.Config.RGBA_F16).apply { isPremultiplied = false }
            }
            width = gw
            height = gh
            slot = 0
        }
        val sb = shortBuf!!
        val bb = bytes!!
        sb.clear()
        sb.put(shorts)
        bb.rewind()
        val bmp = bitmaps[slot]!!
        slot = nextLandSlot(slot)
        bmp.copyPixelsFromBuffer(bb)
        // Fresh BitmapShader forces Skia to see the updated pixels instead of a cached SkImage snapshot.
        val fieldShader = BitmapShader(bmp, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP).apply {
            filterMode = BitmapShader.FILTER_MODE_NEAREST
        }
        shader.setInputBuffer(uniform, fieldShader)
    }

    fun release() {
        // Leave pixel storage to SkPixelRef refcounting so a queued RenderThread frame cannot hit a recycled bitmap.
        bitmaps.fill(null)
        bytes = null
        shortBuf = null
        slot = 0
        width = 0
        height = 0
    }
}

/** Shared AGSL bicubic Hermite sampler over an RGBA_F16 `uField` grid (21-bit R+A value, G/B slopes). */
internal const val FIELD_HERMITE_AGSL = """
float3 fieldHermite(float2 g, float invStep) {
    float2 gi = floor(g);
    float2 f = g - gi;
    float2 tc = gi + 0.5;
    float4 c00 = float4(uField.eval(tc));
    float4 c10 = float4(uField.eval(tc + float2(1.0, 0.0)));
    float4 c01 = float4(uField.eval(tc + float2(0.0, 1.0)));
    float4 c11 = float4(uField.eval(tc + float2(1.0, 1.0)));

    float f00 = ((c00.r - 0.5) + (c00.a - 0.5) * (1.0 / 1024.0)) * 4.0;
    float f10 = ((c10.r - 0.5) + (c10.a - 0.5) * (1.0 / 1024.0)) * 4.0;
    float f01 = ((c01.r - 0.5) + (c01.a - 0.5) * (1.0 / 1024.0)) * 4.0;
    float f11 = ((c11.r - 0.5) + (c11.a - 0.5) * (1.0 / 1024.0)) * 4.0;
    float fx00 = (c00.g - 0.5) * 2.0;
    float fx10 = (c10.g - 0.5) * 2.0;
    float fx01 = (c01.g - 0.5) * 2.0;
    float fx11 = (c11.g - 0.5) * 2.0;
    float fy00 = (c00.b - 0.5) * 2.0;
    float fy10 = (c10.b - 0.5) * 2.0;
    float fy01 = (c01.b - 0.5) * 2.0;
    float fy11 = (c11.b - 0.5) * 2.0;

    float fu = f.x;
    float fv = f.y;
    float fu2 = fu * fu;
    float fv2 = fv * fv;
    float bu0 = (2.0 * fu - 3.0) * fu2 + 1.0;
    float bu1 = (3.0 - 2.0 * fu) * fu2;
    float bu2 = ((fu - 2.0) * fu + 1.0) * fu;
    float bu3 = (fu - 1.0) * fu2;
    float bv0 = (2.0 * fv - 3.0) * fv2 + 1.0;
    float bv1 = (3.0 - 2.0 * fv) * fv2;
    float bv2 = ((fv - 2.0) * fv + 1.0) * fv;
    float bv3 = (fv - 1.0) * fv2;

    float r0 = bu0 * f00 + bu1 * f10 + bu2 * fx00 + bu3 * fx10;
    float r1 = bu0 * f01 + bu1 * f11 + bu2 * fx01 + bu3 * fx11;
    float dy0 = bu0 * fy00 + bu1 * fy10;
    float dy1 = bu0 * fy01 + bu1 * fy11;
    float val = bv0 * r0 + bv1 * r1 + bv2 * dy0 + bv3 * dy1;

    float dbu0 = 6.0 * fu * (fu - 1.0);
    float dbu1 = -dbu0;
    float dbu2 = (3.0 * fu - 4.0) * fu + 1.0;
    float dbu3 = (3.0 * fu - 2.0) * fu;
    float dbv0 = 6.0 * fv * (fv - 1.0);
    float dbv1 = -dbv0;
    float dbv2 = (3.0 * fv - 4.0) * fv + 1.0;
    float dbv3 = (3.0 * fv - 2.0) * fv;

    float dr0 = dbu0 * f00 + dbu1 * f10 + dbu2 * fx00 + dbu3 * fx10;
    float dr1 = dbu0 * f01 + dbu1 * f11 + dbu2 * fx01 + dbu3 * fx11;
    float ddy0 = dbu0 * fy00 + dbu1 * fy10;
    float ddy1 = dbu0 * fy01 + dbu1 * fy11;
    float gx = (bv0 * dr0 + bv1 * dr1 + bv2 * ddy0 + bv3 * ddy1) * invStep;
    float gy = (dbv0 * r0 + dbv1 * r1 + dbv2 * dy0 + dbv3 * dy1) * invStep;
    return float3(val, gx, gy);
}
"""

/** World-anchored `(cos, sin)` land basis cache; packs RGBA_F16 shorts into [0.15, 0.85] (21-bit R+A, G/B slopes). */
internal class LandFieldGrid(val stepDp: Float = LAND_GRID_STEP_DP) {
    var gw = 0
        private set
    var gh = 0
        private set
    var originCellX = 0
        private set
    var originCellY = 0
        private set
    var shorts = ShortArray(0)
        private set
    /** Cells whose simplex basis was computed on the latest [update] call (for tests). */
    var lastEvaluatedCells = 0
        private set
    private var basis = FloatArray(0)
    private val tmp1 = FloatArray(6)
    private val tmp2 = FloatArray(6)
    private var initialized = false

    val originX: Float get() = originCellX * stepDp
    val originY: Float get() = originCellY * stepDp

    /** Updates cached basis for ([widthDp], [heightDp]) at ([driftX], [driftY]) and packs [shorts]. Returns true on size change. */
    fun update(widthDp: Float, heightDp: Float, driftX: Float, driftY: Float,
        cos1: Float, sin1: Float, cos2: Float, sin2: Float): Boolean {
        val needW = ceil(widthDp / stepDp).toInt() + 3
        val needH = ceil(heightDp / stepDp).toInt() + 3
        val cellX = floor(driftX / stepDp).toInt()
        val cellY = floor(driftY / stepDp).toInt()
        val resized = !initialized || needW != gw || needH != gh
        lastEvaluatedCells = 0
        if (resized) {
            gw = needW
            gh = needH
            basis = FloatArray(gw * gh * BASIS_STRIDE)
            shorts = ShortArray(gw * gh * 4)
            originCellX = cellX
            originCellY = cellY
            initialized = true
            fillCells(0, gw, 0, gh)
        } else {
            val dx = cellX - originCellX
            val dy = cellY - originCellY
            if (dx != 0 || dy != 0) {
                originCellX = cellX
                originCellY = cellY
                if (abs(dx) >= gw || abs(dy) >= gh) {
                    fillCells(0, gw, 0, gh)
                } else {
                    shiftFloatGrid(basis, gw, gh, BASIS_STRIDE, dx, dy)
                    if (dy > 0) fillCells(0, gw, gh - dy, gh)
                    else if (dy < 0) fillCells(0, gw, 0, -dy)
                    val yStart = max(0, -dy)
                    val yEnd = gh - max(0, dy)
                    if (dx > 0) fillCells(gw - dx, gw, yStart, yEnd)
                    else if (dx < 0) fillCells(0, -dx, yStart, yEnd)
                }
            }
        }
        pack(cos1, sin1, cos2, sin2)
        return resized
    }

    private fun fillCells(xStart: Int, xEnd: Int, yStart: Int, yEnd: Int) {
        val s1x = 0.75f * (1f / 390f) * stepDp * 0.5f
        val s1y = 0.75f * (1.1f / 390f) * stepDp * 0.5f
        val s2 = 0.25f * (1f / 190f) * stepDp * 0.5f
        val b = basis
        val o1 = tmp1
        val o2 = tmp2
        val ox = originCellX * stepDp
        val oy = originCellY * stepDp
        for (gy in yStart until yEnd) {
            val qy = oy + gy * stepDp
            val p1y = qy * (1.1f / 390f)
            val p2y = qy * (1f / 190f) - 1.7f
            var p = (gy * gw + xStart) * BASIS_STRIDE
            for (gx in xStart until xEnd) {
                val qx = ox + gx * stepDp
                evalLandOctaveBasis(qx * (1f / 390f), p1y, o1)
                evalLandOctaveBasis(qx * (1f / 190f) + 3.3f, p2y, o2)
                b[p] = 0.1875f * o1[0]
                b[p + 1] = 0.1875f * o1[3]
                b[p + 2] = 0.0625f * o2[0]
                b[p + 3] = 0.0625f * o2[3]
                b[p + 4] = s1x * o1[1]
                b[p + 5] = s1x * o1[4]
                b[p + 6] = s2 * o2[1]
                b[p + 7] = s2 * o2[4]
                b[p + 8] = s1y * o1[2]
                b[p + 9] = s1y * o1[5]
                b[p + 10] = s2 * o2[2]
                b[p + 11] = s2 * o2[5]
                p += BASIS_STRIDE
            }
        }
        lastEvaluatedCells += (xEnd - xStart) * (yEnd - yStart)
    }

    private fun pack(cos1: Float, sin1: Float, cos2: Float, sin2: Float) {
        val b = basis
        val out = shorts
        var p = 0
        var sIdx = 0
        val total = gw * gh
        for (i in 0 until total) {
            val vNorm = 0.5f + b[p] * cos1 + b[p + 1] * sin1 + b[p + 2] * cos2 + b[p + 3] * sin2
            val gxEnc = 0.5f + b[p + 4] * cos1 + b[p + 5] * sin1 + b[p + 6] * cos2 + b[p + 7] * sin2
            val gyEnc = 0.5f + b[p + 8] * cos1 + b[p + 9] * sin1 + b[p + 10] * cos2 + b[p + 11] * sin2
            packHermiteShorts(out, sIdx, vNorm, gxEnc, gyEnc)
            p += BASIS_STRIDE
            sIdx += 4
        }
    }
}

@RequiresApi(Build.VERSION_CODES.TIRAMISU)
private class LandFieldBuffer {
    private val grid = LandFieldGrid()
    private val ring = FieldBitmapRing()
    private var lastOriginCellX = Int.MIN_VALUE
    private var lastOriginCellY = Int.MIN_VALUE
    private var lastCos1 = Float.NaN
    private var lastSin1 = Float.NaN
    private var lastCos2 = Float.NaN
    private var lastSin2 = Float.NaN

    fun bind(shader: RuntimeShader, widthDp: Float, heightDp: Float, driftX: Float, driftY: Float,
        cos1: Float, sin1: Float, cos2: Float, sin2: Float) {
        val step = grid.stepDp
        val cellX = floor(driftX / step).toInt()
        val cellY = floor(driftY / step).toInt()
        val needW = ceil(widthDp / step).toInt() + 3
        val needH = ceil(heightDp / step).toInt() + 3
        val dirty = !ring.ready || needW != grid.gw || needH != grid.gh ||
            cellX != lastOriginCellX || cellY != lastOriginCellY ||
            cos1 != lastCos1 || sin1 != lastSin1 || cos2 != lastCos2 || sin2 != lastSin2
        if (dirty) {
            grid.update(widthDp, heightDp, driftX, driftY, cos1, sin1, cos2, sin2)
            ring.upload(shader, "uField", grid.gw, grid.gh, grid.shorts)
            lastOriginCellX = grid.originCellX
            lastOriginCellY = grid.originCellY
            lastCos1 = cos1
            lastSin1 = sin1
            lastCos2 = cos2
            lastSin2 = sin2
        }
        shader.setFloatUniform("uLandOrigin", grid.originX, grid.originY)
        shader.setFloatUniform("uLandStep", step)
    }

    fun release() = ring.release()
}

/**
 * Heights are in contour levels: a line runs wherever one is whole. The smooth two-octave land field is
 * reconstructed via bicubic Hermite from a low-resolution world-anchored RGBA_F16 grid, while hilltops and
 * contour lines are evaluated analytically at full resolution.
 */
internal const val HILL_SHADER = """
uniform float uDensity;
uniform float2 uDrift;
uniform float2 uLandOrigin;
uniform float uLandStep;
uniform shader uField;
uniform float uRise;
uniform half uLines;
uniform half2 uLight;
uniform float2 uDim;
uniform half4 uKicks0;
uniform half4 uKicks1;
uniform half4 uKicks2;
uniform half uKickLevels;
uniform half uSnap;
uniform float uRipple;
uniform float3 uFrom;
uniform float3 uHill;
uniform float2 uHillRot;
uniform half3 uInk;
uniform half3 uPale;
uniform half4 uShape;
$FIELD_HERMITE_AGSL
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
    float3 hill = outsideGrad(uHill, uHillRot, p);
    float near = hill.x;
    if (near < -px) return half4(uShape.rgb * uShape.a, uShape.a);

    float2 q = p + uDrift;
    float base;
    float2 grad;
    if (near <= 0.0) {
        base = 6.55;
        grad = float2(0.0);
    } else if (near <= 8.0) {
        base = 6.55 - near * (1.0 / 18.0);
        grad = hill.yz * (-px / 18.0);
    } else {
        float invStep = 1.0 / uLandStep;
        float3 fld = fieldHermite((q - uLandOrigin) * invStep, invStep);
        float level = uRise * fld.x;
        float2 climb = (uRise * px) * fld.yz;
        float e = exp(-near * (1.0 / 108.0));
        float t = clamp((near - 8.0) * (1.0 / 222.0), 0.0, 1.0);
        float w = t * t * (3.0 - 2.0 * t);
        float dw = (6.0 / 222.0) * t * (1.0 - t);
        float free = level + 7.55 * e;
        float side = 6.55 - near * (1.0 / 18.0);
        base = free * w + (1.0 - w) * side;
        grad = w * climb + px * (w * (-7.55 / 108.0) * e + (free - side) * dw - (1.0 - w) * (1.0 / 18.0)) * hill.yz;
    }
    float slope = max(length(grad), 1e-5);

    // A kick lifts the ground, so its lines move away from the tops and come back.
    float away = max(0.0, length(p - uFrom.xy) - uFrom.z);
    half kick = kickAt(half(min(away * uRipple, 11.0)));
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
    if (max(tick.x, tick.y) < 6.0) {
        float2 mid = (floor(m) + 0.5) * 96.0 - uDrift;
        float room = outsideDist(uHill, uHillRot, mid);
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
