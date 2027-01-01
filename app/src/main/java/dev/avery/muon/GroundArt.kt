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
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.ClipOp
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import androidx.graphics.shapes.Morph
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

private const val SHAPE_TURN_DEG_PER_SEC = 6f
private const val LINES_TURN_DEG_PER_SEC = 4f
private const val SHAPE_CYCLE_SEC = 26f
private const val LINE_STEP_SEC = 2.4f
private const val WAVE_CROSS_SEC = 19f
private const val SHAPE_INK = 0.65f
// How quickly the shape and the wave close in on a new place: most of the way in half a second.
private const val ART_GLIDE_PER_SEC = 5f
private const val ART_FADE_SPEED = 2.5f
private const val REST_AFTER_MS = 30_000L
private const val REST_TAPER_SEC = 2.5f
private const val REST_WAKE_SEC = 0.5f
internal const val HEADER_FRAME_NANOS = 15_000_000L
// A frame after a long stall moves things as far as this, rather than by the whole stall.
private const val ART_MAX_FRAME_SEC = 0.05f
// Less than that on the way from Connect: the Library is being built then, and the first frames, which are the late ones, would take the flight with them.
private const val ARRIVAL_MAX_STEP_SEC = 1f / 60f
internal const val ART_LINES = 9
/** Long enough to see the shape reach the middle and its full size. */
internal const val CONNECT_ARRIVAL_MS = 1_100L
/** Where a line growing out from under the shape is clear of it all round, and starts to show. */
internal const val LINE_CLEAR = 0.8f

/** The shape's centre and outer radius, in pixels. */
internal data class ArtPlace(val x: Float, val y: Float, val radius: Float)

/**
 * [loaded] is the share of the library loaded, 0 to 1, or null before the server has answered. Sideways the title stands at the
 * left, and the shape past it: whole on its own, and out from behind the player's card when that is there ([besidePlayer]).
 */
internal fun artPlace(step: ConnectStep, loaded: Float?, width: Float, height: Float, sideways: Boolean, besidePlayer: Boolean = false): ArtPlace {
    // Coming back to a server, the shape waits where it is and closes over the screen from there ([Curtain]).
    val loaded = loaded.takeUnless { step == ConnectStep.Reconnecting }
    if (sideways) return when {
        !besidePlayer -> ArtPlace(0.82f * width, 0.43f * height, (0.20f + 0.145f * (loaded ?: 1f)) * height)
        step.waiting -> ArtPlace(0.71f * width, 0.155f * height, (0.29f + 0.14f * (loaded ?: 1f)) * height)
        else -> ArtPlace(0.78f * width, 0.155f * height, 0.38f * height)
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

/** On the way from Reconnecting to the Library the shape closes over the whole screen, and opens on the Library once that is built. */
internal enum class Curtain { Open, Closing, Shut, Opening }

private const val CURTAIN_CLOSE_SEC = 0.24f
private const val CURTAIN_TURN_DEG = 40f
/** Where the shape in the page takes over from the one above it, which is gone at the second. */
private const val CURTAIN_LIFTS = 0.8f
private const val CURTAIN_LIFTED = 0.95f

/** Big enough to cover the window from its middle: a cookie's hollows reach in to about 0.9 of its radius. */
internal fun curtainPlace(width: Float, height: Float): ArtPlace = ArtPlace(width / 2f, height / 2f, hypot(width, height) / 2f * 1.17f)

/** Quick off the mark, and at rest when it has closed. [share] is of the time it takes. */
internal fun curtainCloses(share: Float): Float {
    val n = share.coerceIn(0f, 1f)
    val left = 1f - n
    return 0.55f * (1f - left * left * left) + 0.45f * n * n * (3f - 2f * n)
}

// From rest, soon at its fastest, and then slower and slower without ever passing its place.
private fun settling(seconds: Float, span: Float): Float {
    val x = 5.8f / span * seconds
    return 1f - (1f + x) * exp(-x)
}

/** Most of the way goes quickly, and the rest takes its time. */
internal fun curtainOpens(seconds: Float): Float =
    if (seconds <= 0f) 0f else 0.62f * settling(seconds, 0.455f) + 0.38f * settling(seconds, 1.47f)

/** The Library's first frames are the slow ones. The curtain opens on the first quick frame after them, and doesn't wait for ever. */
internal fun curtainMayOpen(frames: Int, dt: Float): Boolean = frames >= 2 && dt < 0.02f || frames >= 12

/**
 * One even zoom from [from] to [to], about the one point that stays where it is: the size changes by the same share
 * at every moment, where equal steps would seem to rush once it is small.
 */
internal fun artZoom(from: ArtPlace, to: ArtPlace, way: Float): ArtPlace {
    val whole = to.radius / from.radius
    if (abs(whole - 1f) < 0.001f) return ArtPlace(lerp(from.x, to.x, way), lerp(from.y, to.y, way), to.radius)
    val k = whole.pow(way)
    val x = (to.x - from.x * whole) / (1f - whole)
    val y = (to.y - from.y * whole) / (1f - whole)
    return ArtPlace(x + (from.x - x) * k, y + (from.y - y) * k, from.radius * k)
}

private const val HEADER_RADIUS_SHARE = 0.34f
internal const val MAX_ART_MASK_SIDE = 2048

/** Sideways nothing of it stays: it shrinks to this on its way behind the player's card, or out of sight where there is none. */
internal fun vanishingPlace(width: Float, height: Float): ArtPlace = ArtPlace(0.71f * width, 0.14f * height, 0.06f * height)

/** In Library's top right corner. [unit] is the width it is drawn for, which stops growing on wide windows. */
internal fun headerPlace(width: Float, unit: Float): ArtPlace = ArtPlace(width - 0.067f * unit, 0.103f * unit, HEADER_RADIUS_SHARE * unit)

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
    ArtPlace(place.x + 0.10f * unit * folded, place.y - 0.28f * unit * folded, place.radius * (1f - 0.35f * folded))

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
    /** The player's card is on the page too. */
    var besidePlayer by mutableStateOf(false)
    /** How much of the window is left above the title, or past its end [sideways], in pixels, for the wave behind it; NaN until it is placed. */
    var pastTitle by mutableFloatStateOf(Float.NaN)
    /** Whether Library's window is tall enough for its greeting, which the art sits beside. */
    var headerFits by mutableStateOf(true)
    /** How far Library's bar is folded, 0 to 1. */
    var fold by mutableStateOf({ 0f })
    /** Something covers the art, so it need not move. */
    var covered by mutableStateOf(false)
    /** Tauon can't be reached: the shape is only a dashed outline, and still. */
    var away by mutableStateOf(false)
    /** [BarLook.bounce], for the way from Connect into the header, which moves as the tabs' droplet does. */
    var bounce by mutableFloatStateOf(BarLook().bounce)
    var curtain by mutableStateOf(Curtain.Open)
    /** The page the curtain would open on has the shape in its corner, or [sideways] has no need to. */
    var lands by mutableStateOf(false)
    internal val motion = ArtMotion()

    /** Closes the curtain, and returns once it has. It opens by itself when [at] is the Library. */
    suspend fun close() {
        curtain = Curtain.Closing
        withTimeoutOrNull(1_000L) { snapshotFlow { curtain }.first { it != Curtain.Closing } }
    }

    /** Someone is there to see it. [doze] ends this once the screen has not been touched for a while. */
    var awake by mutableStateOf(true)
        private set
    private var touchedAt = 0L

    fun touched(nowMs: Long) { touchedAt = nowMs; awake = true }

    fun doze(nowMs: Long) { if (nowMs - touchedAt >= REST_AFTER_MS) awake = false }
}

// Plain fields, all read while drawing; [frame] alone is state, and one write a frame redraws once.
internal class ArtMotion {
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
    /** How fast it turns, 1 at full speed. */
    var energy = 1f
    private var at = ArtAt.Connect
    // Seconds since the art left Connect for the header; null once it is there.
    private var arriving: Float? = null
    val inFlight: Boolean get() = arriving != null
    private var curtainSeconds = 0f
    private var closesFrom: ArtPlace? = null
    private var shutFrames = 0
    /** How far the curtain has closed, and then how far it has opened. */
    var closed = 0f
        private set
    var opened by mutableFloatStateOf(1f)
        private set
    /** In degrees, on top of its usual turning. */
    var turned = 0f
        private set
    private var leftPlace: ArtPlace? = null
    private var leftWave = 0f
    var size = Size.Zero
    var unit = 0f
    var rtl = false

    private fun target(art: GroundArt): ArtPlace? = when (art.at) {
        ArtAt.Connect -> artPlace(art.step, art.loaded, size.width, size.height, art.sideways, art.besidePlayer).let { if (art.sideways) mirrored(it) else it }
        ArtAt.Library -> headerPlace(size.width, unit)
        ArtAt.Nowhere -> place
    }

    private fun mirrored(place: ArtPlace) = if (rtl) place.copy(x = size.width - place.x) else place

    private fun hollowTarget(art: GroundArt) = if (art.away && art.at != ArtAt.Connect) 1f else 0f

    // Off Connect, out past the edge.
    private fun waveTarget(art: GroundArt) = if (art.at == ArtAt.Connect) art.pastTitle else (if (art.sideways) size.width else size.height) * 1.1f

    /** Of the shape above the page. */
    fun curtainAlpha(art: GroundArt): Float = when (art.curtain) {
        Curtain.Open -> 0f
        Curtain.Closing, Curtain.Shut -> 1f
        Curtain.Opening -> 1f - ((opened - CURTAIN_LIFTS) / (CURTAIN_LIFTED - CURTAIN_LIFTS)).coerceIn(0f, 1f)
    }

    private fun stepCurtain(dt: Float, art: GroundArt) {
        val full = curtainPlace(size.width, size.height)
        val home = if (art.sideways) mirrored(vanishingPlace(size.width, size.height)) else headerPlace(size.width, unit)
        when (art.curtain) {
            Curtain.Closing -> {
                val from = closesFrom ?: (place ?: return).also { closesFrom = it; curtainSeconds = 0f; closed = 0f; opened = 0f }
                curtainSeconds += dt.coerceAtMost(ARRIVAL_MAX_STEP_SEC)
                closed = curtainCloses(curtainSeconds / CURTAIN_CLOSE_SEC)
                place = artZoom(from, full, closed)
                if (curtainSeconds >= CURTAIN_CLOSE_SEC) { art.curtain = Curtain.Shut; shutFrames = 0 }
            }
            Curtain.Shut -> {
                place = full
                if (art.at == ArtAt.Connect) return
                at = art.at
                lines = 0f; header = 1f; shown = if (art.sideways) 0f else 1f; wave = waveTarget(art)
                if (curtainMayOpen(shutFrames++, dt)) { art.curtain = Curtain.Opening; curtainSeconds = 0f }
            }
            Curtain.Opening -> {
                curtainSeconds += dt.coerceAtMost(ARRIVAL_MAX_STEP_SEC)
                val e = curtainOpens(curtainSeconds)
                val there = e > 0.9995f || art.at != ArtAt.Library && !art.sideways
                opened = if (there) 1f else e
                place = if (there) home else artZoom(full, home, e)
                if (there) art.curtain = Curtain.Open
            }
            Curtain.Open -> Unit
        }
        turned = CURTAIN_TURN_DEG * (0.35f * closed + 0.65f * opened)
    }

    fun step(dt: Float, art: GroundArt) {
        energy = stepBackdropEnergy(energy, art.at != ArtAt.Library || art.awake && !art.away, dt, REST_TAPER_SEC, REST_WAKE_SEC)
        seconds += dt * energy
        lines = stepLines(lines, art.at == ArtAt.Connect && art.step.waiting && art.loaded == null, dt)
        hollow = artGlide(hollow, hollowTarget(art), dt * ART_FADE_SPEED, near = 0.004f)
        if (art.curtain != Curtain.Open) return stepCurtain(dt, art)
        closesFrom = null
        val to = target(art) ?: return
        val leaves = at == ArtAt.Connect && art.at == ArtAt.Library && shown > 0f && header < 1f
        if (leaves) { leftPlace = place; leftWave = wave }
        at = art.at
        val left = leftPlace
        // The frame it leaves in still shows it where it was.
        val along = if (leaves) 0f else arriving?.plus(dt.coerceAtMost(ARRIVAL_MAX_STEP_SEC))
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
        wave = if (wave.isNaN()) art.pastTitle else artGlide(wave, waveTarget(art), dt).takeUnless(Float::isNaN) ?: wave
    }

    fun settle(art: GroundArt) {
        place = target(art)
        if (art.at != ArtAt.Nowhere) header = if (art.at == ArtAt.Library) 1f else 0f
        shown = if (art.at == ArtAt.Nowhere) 0f else 1f
        hollow = hollowTarget(art)
        wave = waveTarget(art)
    }

    fun settled(art: GroundArt): Boolean = art.curtain == Curtain.Open && (size == Size.Zero || place == target(art) && lines == 0f && hollow == hollowTarget(art) &&
        header == (if (art.at == ArtAt.Library) 1f else if (art.at == ArtAt.Connect) 0f else header) && shown == (if (art.at == ArtAt.Nowhere) 0f else 1f) && (wave.isNaN() || wave == waveTarget(art)))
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
    val motion = art.motion
    val ground = colors.background
    // A wallpaper's container colour can be as strong as a button's, too much for a shape this big.
    val fill = lerp(ground, colors.primaryContainer, SHAPE_INK)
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
                (!art.awake || art.away) && motion.energy == 0f)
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
            motion.rtl = layoutDirection == LayoutDirection.Rtl
            if (!animate || motion.place == null) motion.settle(art)
            val folded = motion.header * art.fold().coerceIn(0f, 1f)
            val ink = motion.shown * (1f - folded)
            val place = foldedPlace(motion.place ?: return@drawBehind, folded, motion.unit)
            if (ink > 0f && place.radius > 0f) {
                val curtain = art.curtain
                val linesOpacity = ink * (1f - 0.55f * motion.hollow) * (if (curtain == Curtain.Closing) (1f - 2f * motion.closed).coerceAtLeast(0f) else if (curtain == Curtain.Shut) 0f else 1f)
                val targetRadius = if (motion.header > 0f) HEADER_RADIUS_SHARE * motion.unit else place.radius
                // Not while it swings past its place, or its picture would be drawn anew in every size on the way.
                val exact = motion.header >= 1f && folded == 0f && !motion.inFlight
                val strokePx = 1.5.dp.toPx()
                // Behind the curtain at the size they end up in, so the way there draws nothing anew.
                val masked = if (curtain == Curtain.Opening) targetRadius else place.radius
                if (curtain == Curtain.Shut && motion.header >= 1f) {
                    masks.lines(drawn, targetRadius, targetRadius, strokePx, exact)
                    masks.shape(drawn, 1f, targetRadius, targetRadius, exact)
                }
                if (linesOpacity > 0f) {
                    val drawLines: DrawScope.() -> Unit = {
                        if (motion.lines == 0f) {
                            val mask = masks.lines(drawn, targetRadius, masked, strokePx, exact)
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
                    // A gradient fills the area it is drawn in, so the area is cut to the band.
                    inset(0f, top, 0f, size.height - top - band) { drawRect(fade, alpha = motion.header) }
                    drawRect(ground, Offset(0f, top + band), Size(size.width, size.height - top - band), alpha = motion.header)
                }
                val lobes = artLobes(motion.seconds)
                val shapeAngle = motion.seconds * SHAPE_TURN_DEG_PER_SEC + 50f * folded + motion.turned
                // The curtain above the page has it until it lifts.
                if (motion.hollow < 1f && (curtain == Curtain.Open || motion.opened > CURTAIN_LIFTS)) {
                    val shapeAlpha = ink * (1f - motion.hollow)
                    if (lobes == 1f || lobes == -1f) {
                        val mask = masks.shape(drawn, lobes, targetRadius, masked, exact)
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
            if (!motion.wave.isNaN())
                drawWave(drawn.wave, motion.wave - (if (art.sideways) WAVE_PAST_TITLE else WAVE_ABOVE_TITLE).toPx(), motion.seconds, colors.surfaceContainerLow, art.sideways)
        })
    }
}

/**
 * The shape above the page, while it covers it. Its picture is drawn once, off the main thread, and only scaled from then on.
 * [stays] is the player's card, which is on both pages and stays on top of it.
 */
@Composable
internal fun GroundCurtain(art: GroundArt, stays: () -> Rect?, modifier: Modifier = Modifier) {
    val wanted = art.curtain != Curtain.Open || art.at == ArtAt.Connect && art.step == ConnectStep.Reconnecting
    if (!wanted) return
    val colors = MaterialTheme.colorScheme
    val fill = lerp(colors.background, colors.primaryContainer, SHAPE_INK)
    val masks = remember { ArtMasks() }
    val shapes = remember { ArtShapes() }
    val mask by produceState<ArtMask?>(null) { value = withContext(Dispatchers.Default) { curtainMask() } }
    val card = remember { Path() }
    Spacer(modifier.graphicsLayer {}.drawBehind {
        art.motion.frame
        val place = art.motion.place ?: return@drawBehind
        val alpha = art.motion.curtainAlpha(art)
        if (alpha <= 0f) return@drawBehind
        val angle = art.motion.seconds * SHAPE_TURN_DEG_PER_SEC + art.motion.turned
        card.rewind()
        stays()?.let { card.addRoundRect(RoundRect(it, CornerRadius(SIDE_PANEL_CORNER.toPx()))) }
        clipPath(card, ClipOp.Difference) {
            val drawn = mask ?: return@clipPath placed(place, 2f * place.radius, angle) { drawPath(shapes.shape(1f), fill, alpha = alpha) }
            val half = drawn.worldDiameter * 0.5f * (place.radius / drawn.radius)
            masks.dst.set(place.x - half, place.y - half, place.x + half, place.y + half)
            masks.paint.color = fill.copy(alpha = alpha).toArgb()
            withTransform({ rotate(angle, Offset(place.x, place.y)) }) {
                drawIntoCanvas { it.nativeCanvas.drawBitmap(drawn.bitmap, null, masks.dst, masks.paint) }
            }
        }
    })
}

/** What the curtain opens on moves with it, by the last bit of the way. What it closes over stays put. */
internal fun Modifier.behindCurtain(art: GroundArt): Modifier = if (art.curtain == Curtain.Open || art.curtain == Curtain.Closing) this else graphicsLayer {
    val left = 1f - art.motion.opened
    translationY = 30.dp.toPx() * left
    scaleX = 1f + 0.035f * left
    scaleY = scaleX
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

private val WAVE_ABOVE_TITLE = 34.dp
private val WAVE_PAST_TITLE = 56.dp
private val WAVE_RISE = 16.dp

// Leaves [free] pixels above it, or [sideways] past its end, where its edge runs down the window.
private fun DrawScope.drawWave(path: Path, free: Float, seconds: Float, color: Color, sideways: Boolean) {
    val along = if (sideways) size.height else size.width
    val deep = if (sideways) size.width else size.height
    if (free >= deep) return
    val rise = WAVE_RISE.toPx()
    val rtl = layoutDirection == LayoutDirection.Rtl
    withTransform({
        if (sideways) {
            if (rtl) scale(-1f, 1f)
            translate(deep, 0f)
            rotate(90f, Offset.Zero)
        }
    }) {
        // Two waves side by side in one unit each: a whole wave's shift looks the same as none.
        withTransform({
            translate(-(seconds / WAVE_CROSS_SEC).mod(1f) * along, free)
            scale(along, rise, Offset.Zero)
        }) { drawPath(path, color) }
        drawRect(color, Offset(0f, free + rise - 1f), Size(along, deep - free - rise + 1f))
    }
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

private const val CURTAIN_MASK_RADIUS = 1_000f

// Shown from larger than it is down to a third of it, for which it needs the smaller copies of itself.
private fun curtainMask(): ArtMask = ArtMasks().shape(ArtShapes(), 1f, CURTAIN_MASK_RADIUS, CURTAIN_MASK_RADIUS, exact = true).also { it.bitmap.setHasMipMap(true) }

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
