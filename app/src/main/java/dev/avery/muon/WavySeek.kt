package dev.avery.muon

import android.graphics.Canvas as AndroidCanvas
import android.graphics.Paint as AndroidPaint
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.collectLatest
import kotlin.math.PI
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

private val WAVE_LENGTH = 36.dp
/** Either side of the middle. */
private val WAVE_AMPLITUDE = 3.dp
private const val WAVE_PERIOD_MS = 1600f
private val TRACK_STROKE = 4.dp
private val THUMB_GAP = 6.dp
private const val WAVE_STEP_PX = 2f
private const val WAVE_AA_FEATHER_PX = 0.55f

/** Offset from the middle; [phase] is in wavelengths, 0 to 1. */
internal fun seekWaveY(x: Float, wavelength: Float, phase: Float, amplitude: Float): Float =
    amplitude * sin(2f * PI.toFloat() * (x / wavelength - phase))

/**
 * Preallocated AA triangle ribbon for the rolling sine wave so drawing uses GPU `Canvas.drawVertices`
 * instead of rebuilding and CPU-rasterizing a stroked `Path` on every frame.
 */
internal class WavyTrackMesh {
    var vertFloatCount = 0
        private set
    var indexCount = 0
        private set
    var startX = 0f
        private set
    var startY = 0f
        private set
    var endX = 0f
        private set
    var endY = 0f
        private set
    var verts = FloatArray(0)
        private set
    var colors = IntArray(0)
        private set
    var indices = ShortArray(0)
        private set

    private var builtSegments = 0

    private fun ensureCapacity(points: Int) {
        val numVerts = points * 4
        val neededFloats = numVerts * 2
        if (verts.size < neededFloats) verts = FloatArray(neededFloats)
        // API 28 software canvas validates colors.size against vertexCount (2 * numVerts).
        if (colors.size < neededFloats) colors = IntArray(neededFloats)
        val segs = points - 1
        if (segs <= builtSegments) return
        val neededIndices = segs * 18
        if (indices.size < neededIndices) {
            indices = ShortArray(neededIndices)
            builtSegments = 0
        }
        val idx = indices
        var o = builtSegments * 18
        for (i in builtSegments until segs) {
            val bi = i * 4
            val bj = (i + 1) * 4
            for (band in 0..2) {
                val a0 = (bi + band).toShort()
                val a1 = (bi + band + 1).toShort()
                val b0 = (bj + band).toShort()
                val b1 = (bj + band + 1).toShort()
                idx[o++] = a0; idx[o++] = a1; idx[o++] = b1
                idx[o++] = a0; idx[o++] = b1; idx[o++] = b0
            }
        }
        builtSegments = segs
    }

    fun build(start: Float, end: Float, width: Float, mid: Float, wavelength: Float, phase: Float,
        amplitude: Float, strokePx: Float, rtl: Boolean, argb: Int): Boolean {
        val span = end - start
        if (span <= 0f || wavelength <= 0f || strokePx <= 0f) {
            vertFloatCount = 0
            indexCount = 0
            return false
        }
        val points = (ceil(span / WAVE_STEP_PX).toInt() + 1).coerceAtLeast(2)
        if (points * 4 > Short.MAX_VALUE) return false
        ensureCapacity(points)
        val twoPi = 2f * PI.toFloat()
        val k = twoPi / wavelength
        val dTheta = k * WAVE_STEP_PX
        val cosStep = cos(dTheta)
        val sinStep = sin(dTheta)
        val theta0 = twoPi * (start / wavelength - phase)
        var sinT = sin(theta0)
        var cosT = cos(theta0)
        val hw = strokePx * 0.5f
        val aa = min(WAVE_AA_FEATHER_PX, hw)
        val r0 = hw + aa
        val r1 = hw - aa
        val r2 = -r1
        val r3 = -r0
        val clear = argb and 0x00FFFFFF
        val dir = if (rtl) -1f else 1f
        val slopeScale = amplitude * k
        val v = verts
        val col = colors
        var vi = 0
        var ci = 0
        val last = points - 1
        for (i in 0..last) {
            val at: Float
            if (i == last) {
                at = end
                val thetaEnd = twoPi * (end / wavelength - phase)
                sinT = sin(thetaEnd)
                cosT = cos(thetaEnd)
            } else {
                at = start + i * WAVE_STEP_PX
            }
            val px = if (rtl) width - at else at
            val py = mid + amplitude * sinT
            if (i == 0) { startX = px; startY = py }
            if (i == last) { endX = px; endY = py }
            val slope = slopeScale * cosT
            val invLen = 1f / hypot(1f, slope)
            val nx = -slope * invLen * dir
            val ny = invLen
            v[vi++] = px + nx * r0; v[vi++] = py + ny * r0; col[ci++] = clear
            v[vi++] = px + nx * r1; v[vi++] = py + ny * r1; col[ci++] = argb
            v[vi++] = px + nx * r2; v[vi++] = py + ny * r2; col[ci++] = argb
            v[vi++] = px + nx * r3; v[vi++] = py + ny * r3; col[ci++] = clear
            if (i < last - 1) {
                val nextSin = sinT * cosStep + cosT * sinStep
                val nextCos = cosT * cosStep - sinT * sinStep
                sinT = nextSin
                cosT = nextCos
            }
        }
        vertFloatCount = vi
        indexCount = last * 18
        return true
    }
}

/**
 * [moving] is false while paused or while the thumb is held, and flattens the wave. Only the drawing
 * changes: the stock [androidx.compose.material3.Slider] still takes the drag, the taps and TalkBack's
 * seek actions. The wave is read in the draw phase, so rolling it redraws the track alone.
 */
@Composable
internal fun WavySeekTrack(state: SliderState, moving: Boolean, enabled: Boolean) {
    val colors = MaterialTheme.colorScheme
    val active = if (enabled) colors.primary else colors.onSurface.copy(alpha = 0.38f)
    val inactive = if (enabled) colors.secondaryContainer else colors.onSurface.copy(alpha = 0.12f)
    val amplitude = animateFloatAsState(if (moving) 1f else 0f, motionMedium(), label = "wave height")
    val phase = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(moving) {
        if (!moving) return@LaunchedEffect
        rollSeekWave(phase, currentCoroutineContext()[MotionDurationScale])
    }
    val mesh = remember { WavyTrackMesh() }
    val vertexPaint = remember { AndroidPaint() }
    val path = remember { Path() }
    val activeArgb = active.toArgb()
    Canvas(Modifier.fillMaxWidth().height(20.dp).graphicsLayer()) {
        val rtl = layoutDirection == LayoutDirection.Rtl
        val stroke = TRACK_STROKE.toPx()
        val gap = THUMB_GAP.toPx()
        val mid = size.height / 2f
        val thumbX = state.coercedValueAsFraction * size.width
        fun x(at: Float) = if (rtl) size.width - at else at
        val restStart = (thumbX + gap + stroke / 2f).coerceAtMost(size.width)
        if (restStart < size.width - stroke / 2f) drawLine(inactive, Offset(x(restStart), mid), Offset(x(size.width - stroke / 2f), mid),
            strokeWidth = stroke, cap = StrokeCap.Round)
        drawCircle(active, radius = stroke / 2f, center = Offset(x(size.width - stroke / 2f), mid))
        val start = stroke / 2f
        val end = thumbX - gap - stroke / 2f
        if (end > start) {
            val height = WAVE_AMPLITUDE.toPx() * amplitude.value
            if (height < 0.05f) {
                drawLine(active, Offset(x(start), mid), Offset(x(end), mid), strokeWidth = stroke, cap = StrokeCap.Round)
                return@Canvas
            }
            val wavelength = WAVE_LENGTH.toPx()
            val p = phase.floatValue
            if (active.alpha >= 0.999f && mesh.build(start, end, size.width, mid, wavelength, p, height, stroke, rtl, activeArgb)) {
                drawIntoCanvas {
                    it.nativeCanvas.drawVertices(
                        AndroidCanvas.VertexMode.TRIANGLES, mesh.vertFloatCount,
                        mesh.verts, 0, null, 0, mesh.colors, 0, mesh.indices, 0, mesh.indexCount, vertexPaint,
                    )
                }
                val capRadius = stroke * 0.5f
                drawCircle(active, radius = capRadius, center = Offset(mesh.startX, mesh.startY))
                drawCircle(active, radius = capRadius, center = Offset(mesh.endX, mesh.endY))
            } else {
                path.reset()
                var at = start
                path.moveTo(x(at), mid + seekWaveY(at, wavelength, p, height))
                while (at < end) {
                    at = minOf(at + WAVE_STEP_PX, end)
                    path.lineTo(x(at), mid + seekWaveY(at, wavelength, p, height))
                }
                drawPath(path, active, style = Stroke(width = stroke, cap = StrokeCap.Round))
            }
        }
    }
}

/** The raw frame clock does not apply duration scaling. Suspend frame work while animations are
 * disabled; a live scale change cancels the old loop, preserving phase on pause/resume. */
internal suspend fun rollSeekWave(phase: MutableFloatState, scale: MotionDurationScale?) {
    // Android's scale getter lazily starts its observer. Prime it outside snapshotFlow's read-only
    // snapshot before observing subsequent changes to the scale's snapshot state.
    val initial = scale?.scaleFactor ?: 1f
    snapshotFlow { scale?.scaleFactor ?: initial }.collectLatest { factor ->
        if (!factor.isFinite() || factor <= 0f) return@collectLatest
        var previous: Long? = null
        while (true) withFrameMillis { now ->
            previous?.let { before ->
                phase.floatValue = (phase.floatValue + (now - before).coerceAtLeast(0) / WAVE_PERIOD_MS / factor) % 1f
            }
            previous = now
        }
    }
}
