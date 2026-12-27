package dev.avery.muon

import android.graphics.Bitmap
import android.graphics.RectF
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.toPath
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.graphics.shapes.Morph
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext

private const val SHAPE_TURN_DEG_PER_SEC = 6f
private const val LINES_TURN_DEG_PER_SEC = 4f
private const val SHAPE_CYCLE_SEC = 26f
private const val DIP_CYCLE_SEC = 6f
private const val SAVED_TURN_DEG = 40f
// How strong the shape gets over saved songs. The status bar's icons stand on it, so not a button's full color.
private const val SAVED_INK = 0.34f
private const val ARROW_INK = 0.72f
private const val LINE_STEP_SEC = 2.4f
private const val WAVE_CROSS_SEC = 19f
private const val SHAPE_INK = 0.65f
// How quickly the shape and the wave close in on a new place: most of the way in half a second.
private const val ART_GLIDE_PER_SEC = 5f
private const val ART_FADE_SPEED = 2.5f
private const val SWITCH_SPEED = 1.8f
private const val PRESS_SPEED = 5f
private const val REST_AFTER_MS = 30_000L
private const val REST_TAPER_SEC = 2.5f
private const val REST_WAKE_SEC = 0.5f
internal const val HEADER_FRAME_NANOS = 15_000_000L
// A frame after a long stall moves things as far as this, rather than by the whole stall.
private const val ART_MAX_FRAME_SEC = 0.05f
internal const val ART_LINES = 9
/** Long enough to see the shape reach the middle and its full size. */
internal const val CONNECT_ARRIVAL_MS = 1_100L
/** Where a line growing out from under the shape is clear of it all round, and starts to show. */
internal const val LINE_CLEAR = 0.8f

/** The shape's centre and outer radius, in pixels. */
internal data class ArtPlace(val x: Float, val y: Float, val radius: Float)

/** [loaded] is the share of the library loaded, 0 to 1, or null before the server has answered. */
internal fun artPlace(step: ConnectStep, loaded: Float?, width: Float, height: Float, sideways: Boolean): ArtPlace {
    // Sideways, the art keeps to the half the panel leaves free.
    if (sideways) return when {
        loaded != null -> ArtPlace(0.22f * width, 0.40f * height, (0.20f + 0.14f * loaded) * height)
        step.waiting -> ArtPlace(0.10f * width, 0.30f * height, 0.42f * height)
        else -> ArtPlace(0.08f * width, 0.22f * height, 0.38f * height)
    }
    return when {
        loaded != null -> ArtPlace(0.5f * width, 0.61f * width, (0.295f + 0.195f * loaded) * width)
        step.waiting -> ArtPlace(0.867f * width, 0.303f * width, 0.49f * width)
        step == ConnectStep.AnotherServer -> ArtPlace(0.94f * width, 0.10f * width, 0.355f * width)
        step == ConnectStep.Found -> ArtPlace(0.94f * width, 0.154f * width, 0.365f * width)
        else -> ArtPlace(0.95f * width, 0.246f * width, 0.445f * width)
    }
}

/**
 * 1 is Material's nine-sided cookie, -1 its twelve-sided one and 0 a circle. Going from one cookie to the
 * other through the circle keeps every shape between them even; their bumps don't line up, so a direct morph
 * is lumpy halfway.
 */
internal fun artLobes(seconds: Float): Float {
    val at = (seconds / SHAPE_CYCLE_SEC).mod(1f)
    return when {
        at < 0.3f -> 1f
        at < 0.5f -> cos(PI.toFloat() * (at - 0.3f) / 0.2f)
        at < 0.8f -> -1f
        else -> -cos(PI.toFloat() * (at - 0.8f) / 0.2f)
    }
}

/** [at] counts lines outwards from the shape's edge, which is 0; the result is in the shape's own radii. */
internal fun lineRadius(at: Float): Float = 1.02f + 0.2f * at

/** How much of the cookie is left in a line, 1 to 0: rounder the further out it is. */
internal fun lineLobes(at: Float): Float = (0.72f - 0.07f * at).coerceIn(0f, 1f)

internal fun lineAlpha(at: Float): Float =
    0.46f * (1f - at / (ART_LINES + 0.5f)).coerceAtLeast(0f) * ((at - LINE_CLEAR) / (1f - LINE_CLEAR)).coerceIn(0f, 1f)

/**
 * The lines' way out to the next one's place, 0 until 1, where the picture is the same again. Once no longer
 * [pulsing] they finish the step they are on and rest at 0.
 */
internal fun stepLines(way: Float, pulsing: Boolean, dt: Float): Float {
    if (!pulsing && way == 0f) return 0f
    val next = way + dt / LINE_STEP_SEC
    return if (next < 1f) next else if (pulsing) next.mod(1f) else 0f
}

/** Lands on [to] once within [near], as an exponential never quite does. */
internal fun artGlide(from: Float, to: Float, dt: Float, near: Float = 0.3f): Float {
    val at = to + (from - to) * exp(-ART_GLIDE_PER_SEC * dt)
    return if (abs(at - to) < near) to else at
}

private const val HEADER_RADIUS_SHARE = 0.262f
internal const val MAX_ART_MASK_SIDE = 2048

/**
 * In Library's top right corner, with its middle clear of the status bar for the arrow that stands there. [unit] is the
 * width it is drawn for, which stops growing on wide windows.
 */
internal fun headerPlace(width: Float, unit: Float): ArtPlace = ArtPlace(width - 0.164f * unit, 0.22f * unit, HEADER_RADIUS_SHARE * unit)

/** Square ALPHA_8 bitmap side for an art mask reaching [outerRadius] with [padPx] clearance. */
internal fun artMaskSide(outerRadius: Float, padPx: Float): Int =
    ceil(2f * outerRadius + 2f * padPx).toInt().coerceIn(1, MAX_ART_MASK_SIDE)

/** Whether a mask baked at [bakedRadius] can be reused for [actualRadius]. With [exact], requires native sharpness. */
internal fun artMaskFits(actualRadius: Float, bakedRadius: Float, exact: Boolean): Boolean {
    if (actualRadius <= 0f || bakedRadius <= 0f) return false
    return if (exact) abs(actualRadius - bakedRadius) <= 1f else (actualRadius / bakedRadius) in 0.55f..1.25f
}

/** Radius to bake a fresh mask at: [targetRadius] when it fits [actualRadius], otherwise [actualRadius] so a glide does not rebake every frame. */
internal fun artMaskBakeRadius(targetRadius: Float, actualRadius: Float, exact: Boolean): Float =
    if (artMaskFits(actualRadius, targetRadius, exact)) targetRadius else actualRadius

/** [folded], 0 to 1, takes the art up and away with Library's bar. */
internal fun foldedPlace(place: ArtPlace, folded: Float, unit: Float): ArtPlace =
    ArtPlace(place.x + 0.10f * unit * folded, place.y - 0.30f * unit * folded, place.radius * (1f - 0.35f * folded))

/** [headerPlace] in a window of [width], and how wide it draws for. */
internal fun Density.headerPlace(width: Float): ArtPlace = headerPlace(width, minOf(width, HEADER_ART_WIDTH.toPx()))

/** How far the arrow is down its shaft, -1 to 1, on its way into the line below it every [DIP_CYCLE_SEC]. */
internal fun arrowDip(seconds: Float): Float {
    val at = (seconds / DIP_CYCLE_SEC).mod(1f)
    fun between(from: Float, to: Float, a: Float, b: Float): Float {
        val t = (at - from) / (to - from)
        return lerp(a, b, t * t * (3f - 2f * t))
    }
    return when {
        at < 0.62f -> 0f
        at < 0.72f -> between(0.62f, 0.72f, 0f, -1f)
        at < 0.82f -> between(0.72f, 0.82f, -1f, 1f)
        at < 0.92f -> between(0.82f, 0.92f, 1f, 0f)
        else -> 0f
    }
}

internal enum class ArtAt { Connect, Library, Nowhere }

/**
 * What the screens tell the art behind them. The app's root draws it, so it reaches the window's edges and
 * travels from Connect to Library's header as one shape.
 */
@Stable
internal class GroundArt {
    /** Where the screen on show puts it. */
    var placed by mutableStateOf(ArtAt.Connect)
    /** Back is uncovering the Library's front, which is not on show yet. */
    var uncovered by mutableStateOf(false)
    val at: ArtAt get() = if (uncovered && placed == ArtAt.Nowhere && headerFits) ArtAt.Library else placed
    var step by mutableStateOf(ConnectStep.Looking)
    var loaded by mutableStateOf<Float?>(null)
    var sideways by mutableStateOf(false)
    /** The title's top in the root, in pixels, for the wave behind it; NaN until it is placed. */
    var titleTop by mutableFloatStateOf(Float.NaN)
    /** Whether Library's window is tall enough for its greeting, which the art sits beside. */
    var headerFits by mutableStateOf(true)
    /** How far Library's bar is folded, 0 to 1. */
    var fold by mutableStateOf({ 0f })
    /** Something covers the art, so it need not move. */
    var covered by mutableStateOf(false)
    /** Tauon can't be reached: the shape is only a dashed outline, and still. */
    var away by mutableStateOf(false)
    /** The Library shows only saved songs. */
    var saved by mutableStateOf(false)
    /** The shape is the switch between Tauon and saved songs, and shows its arrow. */
    var offers by mutableStateOf(false)
    var pressed by mutableStateOf(false)
    /** [BarLook.bounce], for the way from Connect into the header, which moves as the tabs' droplet does. */
    var bounce by mutableFloatStateOf(BarLook().bounce)
    /** Someone is there to see it. [doze] ends this once the screen has not been touched for a while. */
    var awake by mutableStateOf(true)
        private set
    private var touchedAt = 0L

    fun touched(nowMs: Long) { touchedAt = nowMs; awake = true }

    fun doze(nowMs: Long) { if (nowMs - touchedAt >= REST_AFTER_MS) awake = false }
}

// Plain fields, all read while drawing; [frame] alone is state, and one write a frame redraws once.
private class ArtMotion {
    var frame by mutableLongStateOf(0L)
    var seconds = 0f
    var lines = 0f
    var place: ArtPlace? = null
    var wave = Float.NaN
    /** 0 on Connect, 1 in Library's header, and on the way between them. */
    var header = 0f
    var shown = 0f
    /** 0 is the filled shape and 1 its dashed outline. */
    var hollow = 0f
    /** 0 is Tauon and 1 saved songs. */
    var saved = 0f
    /** How much of the arrow or check shows. */
    var mark = 0f
    var squeeze = 0f
    /** How fast it turns, 1 at full speed. */
    var energy = 1f
    private var at = ArtAt.Connect
    // Seconds since the art left Connect for the header; null once it is there.
    private var arriving: Float? = null
    private var leftPlace: ArtPlace? = null
    private var leftWave = 0f
    var size = Size.Zero
    var unit = 0f

    private fun target(art: GroundArt): ArtPlace? = when (art.at) {
        ArtAt.Connect -> artPlace(art.step, art.loaded, size.width, size.height, art.sideways)
        ArtAt.Library -> headerPlace(size.width, unit)
        ArtAt.Nowhere -> place
    }

    private fun hollowTarget(art: GroundArt) = if (art.away && art.at != ArtAt.Connect) 1f else 0f

    private fun savedTarget(art: GroundArt) = if (art.saved && !art.away) 1f else 0f
    private fun markTarget(art: GroundArt) = if (art.offers && art.at == ArtAt.Library) 1f else 0f
    private fun squeezeTarget(art: GroundArt) = if (art.pressed) 1f else 0f

    // Off Connect, down past the bottom edge.
    private fun waveTarget(art: GroundArt) = if (art.at == ArtAt.Connect) art.titleTop else size.height * 1.1f

    fun step(dt: Float, art: GroundArt) {
        energy = stepBackdropEnergy(energy, art.at != ArtAt.Library || art.awake && !art.away, dt, REST_TAPER_SEC, REST_WAKE_SEC)
        seconds += dt * energy
        lines = stepLines(lines, art.at == ArtAt.Connect && art.step.waiting && art.loaded == null, dt)
        hollow = artGlide(hollow, hollowTarget(art), dt * ART_FADE_SPEED, near = 0.004f)
        saved = artGlide(saved, savedTarget(art), dt * SWITCH_SPEED, near = 0.004f)
        mark = artGlide(mark, markTarget(art), dt * ART_FADE_SPEED, near = 0.004f)
        squeeze = artGlide(squeeze, squeezeTarget(art), dt * PRESS_SPEED, near = 0.01f)
        val to = target(art) ?: return
        if (at == ArtAt.Connect && art.at == ArtAt.Library && shown > 0f && header < 1f) { arriving = 0f; leftPlace = place; leftWave = wave }
        at = art.at
        val left = leftPlace
        val along = arriving?.plus(dt)
        if (along != null && at == ArtAt.Library && left != null) {
            val there = along >= bounceSeconds(art.bounce)
            val e = if (there) 1f else bounceTravel(along, art.bounce)
            place = if (there) to else ArtPlace(lerp(left.x, to.x, e), lerp(left.y, to.y, e), lerp(left.radius, to.radius, e))
            // Only the shape swings past; what fades in or leaves with it stops where it belongs.
            header = maxOf(header, e.coerceAtMost(1f))
            wave = if (there) waveTarget(art) else maxOf(wave, lerp(leftWave, waveTarget(art), e.coerceAtMost(1f)))
            arriving = along.takeUnless { there }
            return
        }
        arriving = null
        // Out of sight it goes straight there, rather than flying in from where it was last seen.
        val from = place.takeIf { shown > 0f } ?: to
        place = ArtPlace(artGlide(from.x, to.x, dt), artGlide(from.y, to.y, dt), artGlide(from.radius, to.radius, dt))
        if (art.at != ArtAt.Nowhere) header = artGlide(header, if (art.at == ArtAt.Library) 1f else 0f, dt, near = 0.001f)
        shown = artGlide(shown, if (art.at == ArtAt.Nowhere) 0f else 1f, dt * ART_FADE_SPEED, near = 0.004f)
        wave = if (wave.isNaN()) art.titleTop else artGlide(wave, waveTarget(art), dt).takeUnless(Float::isNaN) ?: wave
    }

    fun settle(art: GroundArt) {
        place = target(art)
        if (art.at != ArtAt.Nowhere) header = if (art.at == ArtAt.Library) 1f else 0f
        shown = if (art.at == ArtAt.Nowhere) 0f else 1f
        hollow = hollowTarget(art)
        saved = savedTarget(art)
        mark = markTarget(art)
        squeeze = squeezeTarget(art)
        wave = waveTarget(art)
    }

    fun settled(art: GroundArt): Boolean = size == Size.Zero || place == target(art) && lines == 0f && hollow == hollowTarget(art) &&
        saved == savedTarget(art) && mark == markTarget(art) && squeeze == squeezeTarget(art) &&
        header == (if (art.at == ArtAt.Library) 1f else if (art.at == ArtAt.Connect) 0f else header) && shown == (if (art.at == ArtAt.Nowhere) 0f else 1f) && (wave.isNaN() || wave == waveTarget(art))
}

/** The big shape, the contour lines around it and, on Connect, the wave the title stands on. */
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
@Composable
internal fun GroundArtLayer(art: GroundArt, modifier: Modifier = Modifier) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    val animate = remember(context) { systemAnimationsOn(context) }
    val power = remember(context) { context.getSystemService(PowerManager::class.java) }
    val shapes by produceState<ArtShapes?>(null) { value = withContext(Dispatchers.Default) { ArtShapes() } }
    val masks = remember { ArtMasks() }
    val motion = remember { ArtMotion() }
    val ground = colors.background
    // A wallpaper's container colour can be as strong as a button's, too much for a shape this big.
    val live = lerp(ground, colors.primaryContainer, SHAPE_INK)
    val kept = lerp(live, colors.primary, SAVED_INK)
    val arrow = lerp(live, colors.primary, ARROW_INK)
    val fade = remember(ground) { Brush.verticalGradient(listOf(ground.copy(alpha = 0f), ground)) }
    LifecycleStartEffect(art) {
        art.touched(SystemClock.uptimeMillis())
        onStopOrDispose { }
    }
    // Arriving counts as someone being there, however long Connect took.
    LaunchedEffect(art.at) { art.touched(SystemClock.uptimeMillis()) }
    LaunchedEffect(animate) {
        if (!animate) return@LaunchedEffect
        // Library is where Muon is left open, so there it turns only while it can be seen, and not on battery saver.
        fun resting() = art.at != ArtAt.Connect && motion.settled(art) &&
            (art.at == ArtAt.Nowhere || art.covered || art.fold() >= 1f || power?.isPowerSaveMode == true ||
                (!art.awake || art.away) && motion.energy == 0f) &&
            // Never halfway into its line.
            (motion.mark == 0f || motion.energy == 0f || arrowDip(motion.seconds) == 0f)
        while (true) {
            snapshotFlow { resting() }.first { !it }
            var last = withFrameNanos { it }
            while (!resting()) {
                val now = withFrameNanos { it }
                // At rest in the header it turns by a fraction of a pixel a frame, so half a fast screen's frames do.
                if (art.at == ArtAt.Library && now - last < HEADER_FRAME_NANOS && motion.settled(art)) continue
                if (motion.size != Size.Zero) motion.step(((now - last) / 1e9f).coerceAtMost(ART_MAX_FRAME_SEC), art)
                last = now
                art.doze(SystemClock.uptimeMillis())
                motion.frame = now
            }
        }
    }
    Box(modifier.background(ground)) {
        val drawn = shapes ?: return@Box
        // A layer of its own, so a frame records this drawing and nothing else of the app.
        Spacer(Modifier.fillMaxSize().graphicsLayer {}.drawBehind {
            motion.frame
            motion.size = size
            motion.unit = minOf(size.width, HEADER_ART_WIDTH.toPx())
            if (!animate || motion.place == null) motion.settle(art)
            val folded = motion.header * art.fold().coerceIn(0f, 1f)
            val ink = motion.shown * (1f - folded)
            val fill = lerp(live, kept, motion.saved)
            val place = foldedPlace(motion.place ?: return@drawBehind, folded, motion.unit).let { it.copy(radius = it.radius * (1f - 0.05f * motion.squeeze)) }
            if (ink > 0f && place.radius > 0f) {
                val linesOpacity = ink * (1f - 0.55f * motion.hollow)
                val targetRadius = if (motion.header > 0f) HEADER_RADIUS_SHARE * motion.unit else place.radius
                val exact = motion.header >= 1f && folded == 0f && motion.squeeze == 0f
                val strokePx = 1.5.dp.toPx()
                if (linesOpacity > 0f) {
                    val drawLines: DrawScope.() -> Unit = {
                        if (motion.lines == 0f) {
                            val mask = masks.lines(drawn, targetRadius, place.radius, strokePx, exact)
                            val half = (mask.worldDiameter * 0.5f) * (place.radius / mask.radius)
                            masks.dst.set(place.x - half, place.y - half, place.x + half, place.y + half)
                            masks.paint.color = colors.primary.copy(alpha = colors.primary.alpha * linesOpacity).toArgb()
                            withTransform({ rotate(motion.seconds * LINES_TURN_DEG_PER_SEC, Offset(place.x, place.y)) }) {
                                drawIntoCanvas { it.nativeCanvas.drawBitmap(mask.bitmap, null, masks.dst, masks.paint) }
                            }
                        } else {
                            for (n in 0 until ART_LINES) {
                                val at = n + motion.lines
                                val alpha = lineAlpha(at) * linesOpacity
                                if (alpha <= 0f) continue
                                val across = 2f * place.radius * lineRadius(at)
                                // Each a little further round than the last, as contours of one hill never quite repeat.
                                placed(place, across, motion.seconds * LINES_TURN_DEG_PER_SEC + at * 3f) {
                                    drawPath(drawn.line(lineLobes(at)), colors.primary, alpha = alpha, style = Stroke(strokePx / across))
                                }
                            }
                        }
                    }
                    // Below top + band, ground paints over the lines opaquely once header reaches 1.
                    if (motion.header >= 1f) {
                        val visibleBottom = ((0.56f - 0.28f * folded) * motion.unit + 1f).coerceAtLeast(0f)
                        clipRect(0f, 0f, size.width, visibleBottom) { drawLines() }
                    } else drawLines()
                }
                // In the header the lines run out above the view buttons.
                if (motion.header > 0f) {
                    val top = (0.27f - 0.28f * folded) * motion.unit
                    val band = 0.29f * motion.unit
                    translate(top = top) { drawRect(fade, size = Size(size.width, band), alpha = motion.header) }
                    drawRect(ground, Offset(0f, top + band), Size(size.width, size.height - top - band), alpha = motion.header)
                }
                val lobes = artLobes(motion.seconds)
                val shapeAngle = motion.seconds * SHAPE_TURN_DEG_PER_SEC + 50f * folded + SAVED_TURN_DEG * motion.saved
                if (motion.hollow < 1f) {
                    val shapeAlpha = ink * (1f - motion.hollow)
                    if (lobes == 1f || lobes == -1f) {
                        val mask = masks.shape(drawn, lobes, targetRadius, place.radius, exact)
                        val half = (mask.worldDiameter * 0.5f) * (place.radius / mask.radius)
                        masks.dst.set(place.x - half, place.y - half, place.x + half, place.y + half)
                        masks.paint.color = fill.copy(alpha = fill.alpha * shapeAlpha).toArgb()
                        withTransform({ rotate(shapeAngle, Offset(place.x, place.y)) }) {
                            drawIntoCanvas { it.nativeCanvas.drawBitmap(mask.bitmap, null, masks.dst, masks.paint) }
                        }
                    } else if (abs(lobes) < 0.005f) {
                        drawCircle(fill, radius = place.radius, center = Offset(place.x, place.y), alpha = shapeAlpha)
                    } else {
                        placed(place, 2f * place.radius, shapeAngle) {
                            drawPath(drawn.shape(lobes), fill, alpha = shapeAlpha)
                        }
                    }
                }
                if (motion.hollow > 0f) {
                    placed(place, 2f * place.radius, shapeAngle) {
                        val dp = 1.dp.toPx() / (2f * place.radius)
                        drawPath(drawn.shape(lobes), colors.primary, alpha = 0.55f * ink * motion.hollow, style = Stroke(2f * dp, cap = StrokeCap.Round,
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(7f * dp, 7f * dp))))
                    }
                }
            }
            val mark = ink * motion.mark * motion.header
            if (mark > 0f) drawMark(drawn, place, motion.unit * (1f - 0.05f * motion.squeeze), mark, motion.saved,
                dip = arrowDip(motion.seconds) * motion.energy, lerp(arrow, colors.onBackground, motion.saved))
            if (!motion.wave.isNaN())
                drawWave(drawn.wave, motion.wave - WAVE_ABOVE_TITLE.toPx(), motion.seconds, colors.surfaceContainerLow)
        })
    }
}

// The widest window the header's art still grows with.
private val HEADER_ART_WIDTH = 440.dp

// Draws a path of the unit box as [across] pixels, turned about the shape's centre.
private inline fun DrawScope.placed(at: ArtPlace, across: Float, degrees: Float, draw: DrawScope.() -> Unit) =
    withTransform({
        translate(at.x - across / 2f, at.y - across / 2f)
        rotate(degrees, Offset(across / 2f, across / 2f))
        scale(across, across, Offset.Zero)
    }) { draw() }

// The arrow falls away into its line as the check grows in its place.
private fun DrawScope.drawMark(drawn: ArtShapes, at: ArtPlace, unit: Float, alpha: Float, saved: Float, dip: Float, color: Color) {
    val going = (1f - saved * 2f).coerceIn(0f, 1f)
    val coming = (saved * 2f - 1f).coerceIn(0f, 1f)
    val stroke = Stroke(MARK_STROKE, cap = StrokeCap.Round, join = StrokeJoin.Round)
    fun mark(path: Path, down: Float, size: Float, share: Float) {
        if (share <= 0f) return
        withTransform({
            translate(at.x, at.y)
            scale(unit * size, unit * size, Offset.Zero)
            translate(0f, down)
        }) { drawPath(path, color, alpha = alpha * share, style = stroke) }
    }
    mark(drawn.arrow, MARK_DIP * dip + 3f * MARK_DIP * (1f - going), 1f, going)
    mark(drawn.arrowLine, MARK_DIP * 0.5f * dip.coerceAtLeast(0f), 1f, going)
    mark(drawn.check, 0f, 0.4f + 0.6f * coming, coming)
}

// Shares of the width the header is drawn for, as the shape's own size is.
private const val MARK_STROKE = 0.023f
private const val MARK_DIP = 0.013f

private val WAVE_ABOVE_TITLE = 34.dp
private val WAVE_RISE = 16.dp

private fun DrawScope.drawWave(path: Path, top: Float, seconds: Float, color: Color) {
    if (top >= size.height) return
    val rise = WAVE_RISE.toPx()
    // Two waves side by side in one unit each: a whole wave's shift looks the same as none.
    withTransform({
        translate(-(seconds / WAVE_CROSS_SEC).mod(1f) * size.width, top)
        scale(size.width, rise, Offset.Zero)
    }) { drawPath(path, color) }
    drawRect(color, Offset(0f, top + rise - 1f), Size(size.width, size.height - top - rise + 1f))
}

// Material's own shapes, in the unit box. Paths are kept, as building one from a morph is the costly part.
@OptIn(ExperimentalMaterial3ExpressiveApi::class)
private class ArtShapes {
    private val nine = Morph(MaterialShapes.Circle, MaterialShapes.Cookie9Sided)
    private val twelve = Morph(MaterialShapes.Circle, MaterialShapes.Cookie12Sided)
    private val filled = Path()
    private var filledLobes = Float.NaN
    private val lines = arrayOfNulls<Path>(LINE_LEVELS + 1)
    val wave = Path().apply {
        moveTo(0f, 0f)
        for (n in 0 until 2) {
            cubicTo(n + 0.18f, -1f, n + 0.32f, -1f, n + 0.5f, 0f)
            cubicTo(n + 0.68f, 1f, n + 0.82f, 1f, n + 1f, 0f)
        }
        lineTo(2f, 1f)
        lineTo(0f, 1f)
        close()
    }

    // About the shape's middle, in [MARK_STROKE]'s unit.
    val arrow = Path().apply {
        moveTo(0f, -0.094f); lineTo(0f, 0.029f)
        moveTo(-0.056f, -0.026f); lineTo(0f, 0.03f); lineTo(0.056f, -0.026f)
    }
    val arrowLine = Path().apply { moveTo(-0.087f, 0.095f); lineTo(0.087f, 0.095f) }
    val check = Path().apply { moveTo(-0.067f, 0.003f); lineTo(-0.021f, 0.049f); lineTo(0.067f, -0.049f) }

    fun shape(lobes: Float): Path {
        if (lobes != filledLobes) {
            (if (lobes >= 0f) nine else twelve).toPath(abs(lobes), filled)
            filledLobes = lobes
        }
        return filled
    }

    fun line(lobes: Float): Path {
        val level = (lobes * LINE_LEVELS).roundToInt()
        return lines[level] ?: nine.toPath(level.toFloat() / LINE_LEVELS, Path()).also { lines[level] = it }
    }

    private companion object {
        /** Neighbouring levels differ by under half a pixel on the largest line. */
        const val LINE_LEVELS = 160
    }
}

private class ArtMask(val bitmap: Bitmap, val radius: Float, val worldDiameter: Float, val strokePx: Float)

// Rotating giant paths misses HWUI's path mask cache on every frame; baking the static contour lines
// and the held cookie shapes into ALPHA_8 masks lets each frame rotate a cached texture on the GPU.
private class ArtMasks {
    private var linesMask: ArtMask? = null
    private var nineMask: ArtMask? = null
    private var twelveMask: ArtMask? = null
    val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG or android.graphics.Paint.FILTER_BITMAP_FLAG)
    val dst = RectF()

    fun lines(drawn: ArtShapes, targetRadius: Float, actualRadius: Float, strokePx: Float, exact: Boolean): ArtMask {
        linesMask?.let { if (abs(it.strokePx - strokePx) <= 0.05f && artMaskFits(actualRadius, it.radius, exact)) return it }
        val wanted = artMaskBakeRadius(targetRadius, actualRadius, exact)
        val outerRadius = wanted * lineRadius((ART_LINES - 1).toFloat())
        val pad = strokePx + 4f
        val worldDiameter = 2f * outerRadius + 2f * pad
        val side = artMaskSide(outerRadius, pad)
        val bakeScale = side / worldDiameter
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ALPHA_8)
        val canvas = android.graphics.Canvas(bitmap)
        val strokePaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            style = android.graphics.Paint.Style.STROKE
        }
        val center = side / 2f
        for (n in 0 until ART_LINES) {
            val at = n.toFloat()
            val alpha = lineAlpha(at)
            if (alpha <= 0f) continue
            val across = 2f * wanted * lineRadius(at) * bakeScale
            strokePaint.strokeWidth = (strokePx * bakeScale) / across
            strokePaint.color = android.graphics.Color.argb((alpha * 255f).roundToInt(), 255, 255, 255)
            canvas.save()
            canvas.translate(center - across / 2f, center - across / 2f)
            canvas.rotate(at * 3f, across / 2f, across / 2f)
            canvas.scale(across, across)
            canvas.drawPath(drawn.line(lineLobes(at)).asAndroidPath(), strokePaint)
            canvas.restore()
        }
        return ArtMask(bitmap, wanted, worldDiameter, strokePx).also { linesMask = it }
    }

    fun shape(drawn: ArtShapes, lobes: Float, targetRadius: Float, actualRadius: Float, exact: Boolean): ArtMask {
        val isNine = lobes >= 0f
        (if (isNine) nineMask else twelveMask)?.let { if (artMaskFits(actualRadius, it.radius, exact)) return it }
        val wanted = artMaskBakeRadius(targetRadius, actualRadius, exact)
        val pad = 2f
        val worldDiameter = 2f * wanted + 2f * pad
        val side = artMaskSide(wanted, pad)
        val bakeScale = side / worldDiameter
        val bitmap = Bitmap.createBitmap(side, side, Bitmap.Config.ALPHA_8)
        val canvas = android.graphics.Canvas(bitmap)
        val fillPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = android.graphics.Color.WHITE
        }
        val center = side / 2f
        val across = 2f * wanted * bakeScale
        canvas.save()
        canvas.translate(center - across / 2f, center - across / 2f)
        canvas.scale(across, across)
        canvas.drawPath(drawn.shape(if (isNine) 1f else -1f).asAndroidPath(), fillPaint)
        canvas.restore()
        return ArtMask(bitmap, wanted, worldDiameter, 0f).also { if (isNine) nineMask = it else twelveMask = it }
    }
}
