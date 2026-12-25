package dev.avery.muon

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameMillis
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

private val WAVE_LENGTH = 36.dp
/** Either side of the middle. */
private val WAVE_AMPLITUDE = 3.dp
private const val WAVE_PERIOD_MS = 1600f
private val TRACK_STROKE = 4.dp
private val THUMB_GAP = 6.dp

/** Offset from the middle; [phase] is in wavelengths, 0 to 1. */
internal fun seekWaveY(x: Float, wavelength: Float, phase: Float, amplitude: Float): Float =
    amplitude * sin(2f * PI.toFloat() * (x / wavelength - phase))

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
    val path = remember { Path() }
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
        val end = thumbX - gap - stroke / 2f
        if (end > stroke / 2f) {
            val wavelength = WAVE_LENGTH.toPx()
            val height = WAVE_AMPLITUDE.toPx() * amplitude.value
            val p = phase.floatValue
            path.reset()
            var at = stroke / 2f
            path.moveTo(x(at), mid + seekWaveY(at, wavelength, p, height))
            val step = 2f
            while (at < end) {
                at = minOf(at + step, end)
                path.lineTo(x(at), mid + seekWaveY(at, wavelength, p, height))
            }
            drawPath(path, active, style = Stroke(width = stroke, cap = StrokeCap.Round))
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
