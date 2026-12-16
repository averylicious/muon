package dev.avery.muon

import androidx.graphics.shapes.Cubic
import androidx.graphics.shapes.Morph
import kotlin.math.PI
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.math.sqrt

// Units are the screen's shorter side, so a circle stays round and collisions are true either way up.
private const val FIELD_CRUISE_SPEED = 0.08f
private const val FIELD_MIN_SPEED = 0.045f
private const val FIELD_MAX_SPEED = 0.16f
private const val FIELD_SPEED_SETTLE_SEC = 1.6f
private const val FIELD_RESTITUTION = 0.98f
// Degrees per second of spin per unit of tangential speed at contact, over the body's radius.
private const val FIELD_SPIN_KICK = 170f
private const val FIELD_MAX_SPIN = 28f
private const val FIELD_SPIN_SETTLE_SEC = 3.5f
// How far past an edge, as a share of its radius, a centre may drift before it turns back.
internal const val FIELD_OVERHANG = 0.45f
private const val FIELD_GLOW_SEC = 0.15f
private const val FIELD_MORPH_SEC = 1.4f
internal const val FIELD_SPEED_CRUISE = 0.35f
internal const val FIELD_SPEED_MACRO = 1.15f
internal const val FIELD_SPEED_PUNCH = 0.35f
// Air left between two outlines' collision bounds, in field units.
internal const val FIELD_CONTACT_MARGIN = 0.001f
private const val FIELD_SOLVER_PASSES = 6
private const val FIELD_SPAWN_PASSES = 60
// A point beside the line between centres moves away slowly as the bodies part; pushing by its depth over
// this floor at least keeps the solver from flinging bodies apart.
private const val FIELD_PUSH_COSINE_FLOOR = 0.3f

internal const val CONTOUR_SECTORS = 256
private const val CONTOUR_SECTOR = (2.0 * PI / CONTOUR_SECTORS).toFloat()
// Shape-box units on every sector: about half the stroke, so two lines kiss rather than cross.
internal const val CONTOUR_CUSHION = 0.003f
private const val CONTOUR_SAMPLES_PER_CUBIC = 12
private const val MORPH_CONTOUR_STEPS = 9

private fun sectorOf(radians: Float): Int = Math.floorMod((radians / CONTOUR_SECTOR).roundToInt(), CONTOUR_SECTORS)

/**
 * An outline's reach from (0.5, 0.5) of its unit box: per sector centred on k × 360° / [CONTOUR_SECTORS]
 * (angles as drawn, y down), the farthest the outline goes anywhere in it. Every point of the outline
 * lies within [at] of the centre in its own direction, so two bodies apart by their reaches never touch.
 */
internal class ContourProfile(private val reach: FloatArray) {
    val farthest = reach.max()

    fun at(radians: Float): Float = reach[sectorOf(radians)]

    fun sector(k: Int): Float = reach[k]
}

internal val CircleContour = ContourProfile(FloatArray(CONTOUR_SECTORS) { 0.5f })

/** [cubics] in the unit box, as `RoundedPolygon.cubics` or `Morph.asCubics` give them. */
internal fun contourProfile(cubics: List<Cubic>, cushion: Float = CONTOUR_CUSHION): ContourProfile {
    val reach = FloatArray(CONTOUR_SECTORS)
    var lastSector = -1
    var lastRadius = 0f
    // Consecutive samples a chord apart: every sector the chord crosses takes the farther end, so a sector
    // narrower than the sampling still gets its share.
    fun add(x: Float, y: Float) {
        val dx = x - 0.5f
        val dy = y - 0.5f
        val radius = sqrt(dx * dx + dy * dy)
        val k = sectorOf(atan2(dy, dx))
        if (lastSector >= 0) {
            val far = max(radius, lastRadius)
            var steps = Math.floorMod(k - lastSector, CONTOUR_SECTORS)
            val forward = steps <= CONTOUR_SECTORS / 2
            if (!forward) steps = CONTOUR_SECTORS - steps
            for (s in 0..steps) {
                val i = Math.floorMod(lastSector + if (forward) s else -s, CONTOUR_SECTORS)
                reach[i] = max(reach[i], far)
            }
        } else reach[k] = max(reach[k], radius)
        lastSector = k
        lastRadius = radius
    }
    for (c in cubics) for (s in 0..CONTOUR_SAMPLES_PER_CUBIC) {
        val t = s.toFloat() / CONTOUR_SAMPLES_PER_CUBIC
        val u = 1f - t
        val a = u * u * u
        val b = 3f * u * u * t
        val d = 3f * u * t * t
        val e = t * t * t
        add(a * c.anchor0X + b * c.control0X + d * c.control1X + e * c.anchor1X,
            a * c.anchor0Y + b * c.control0Y + d * c.control1Y + e * c.anchor1Y)
    }
    for (i in reach.indices) reach[i] += cushion
    return ContourProfile(reach)
}

/** Profiles along a morph; between two steps the larger reach of each holds. */
internal class MorphContour(private val steps: Array<ContourProfile>) {
    private fun lower(progress: Float) = floor(progress.coerceIn(0f, 1f) * (steps.size - 1)).toInt()

    private fun upper(progress: Float) = min(lower(progress) + 1, steps.size - 1)

    fun at(progress: Float, radians: Float): Float =
        max(steps[lower(progress)].at(radians), steps[upper(progress)].at(radians))

    fun sector(progress: Float, k: Int): Float =
        max(steps[lower(progress)].sector(k), steps[upper(progress)].sector(k))

    fun farthest(progress: Float): Float = max(steps[lower(progress)].farthest, steps[upper(progress)].farthest)
}

internal val CircleMorph = MorphContour(arrayOf(CircleContour))

internal fun morphContour(morph: Morph): MorphContour =
    MorphContour(Array(MORPH_CONTOUR_STEPS) { contourProfile(morph.asCubics(it / (MORPH_CONTOUR_STEPS - 1f))) })

/**
 * One drifting outline. [x], [y] and [radius] are in field units; [fx], [fy] place it as shares of the
 * field until the first [ShapeField.resize]. [restSpin] is the degrees per second it settles back to.
 */
internal class BumpingBody(private val fx: Float, private val fy: Float, heading: Float, val radius: Float,
    val restSpin: Float, var angle: Float = 0f, val contour: MorphContour = CircleMorph) {
    var x = 0f
    var y = 0f
    var vx = cos(heading) * FIELD_CRUISE_SPEED
    var vy = sin(heading) * FIELD_CRUISE_SPEED
    var spin = restSpin
    /** 1 at a bump, easing to 0. */
    var bumpGlow = 0f
    /** 0..1 between the body's two shapes; it heads for [morphTarget], which a bump flips. */
    var morph = 0f
    var morphTarget = 0f
    internal val mass get() = radius * radius
    /** The morph as drawn: eased at both ends. */
    val progress get() = morph * morph * (3f - 2f * morph)
    // Boundary of the collision bound around the centre in field units, three points per sector: refreshed
    // once a step, as only position changes between solver passes.
    internal val rimX = FloatArray(CONTOUR_SECTORS * 3)
    internal val rimY = FloatArray(CONTOUR_SECTORS * 3)
    internal var reachMax = 0f

    internal fun place(width: Float, height: Float) {
        x = fx * width
        y = fy * height
    }

    /** How far the outline reaches toward [radians] in the field, in field units. */
    fun reach(radians: Float): Float = contour.at(progress, radians - angle * DEGREE) * 2f * radius

    internal fun refreshRim() {
        val p = progress
        val turn = angle * DEGREE
        val c = cos(turn)
        val s = sin(turn)
        for (k in 0 until CONTOUR_SECTORS) {
            val r = contour.sector(p, k) * 2f * radius
            for (i in k * 3 until k * 3 + 3) {
                rimX[i] = (RIM_COS[i] * c - RIM_SIN[i] * s) * r
                rimY[i] = (RIM_COS[i] * s + RIM_SIN[i] * c) * r
            }
        }
        reachMax = contour.farthest(p) * 2f * radius
    }
}

private const val DEGREE = (PI / 180.0).toFloat()
// Each sector's two edges and centre, in the outline's own frame.
private val RIM_COS = FloatArray(CONTOUR_SECTORS * 3) { cos((it / 3 + (it % 3 - 1) * 0.5f) * CONTOUR_SECTOR) }
private val RIM_SIN = FloatArray(CONTOUR_SECTORS * 3) { sin((it / 3 + (it % 3 - 1) * 0.5f) * CONTOUR_SECTOR) }

/** Elastic drift for [bodies]; a pause slows it to a stop. */
internal class ShapeField(val bodies: Array<BumpingBody>) {
    var width = 0f
        private set
    var height = 0f
        private set

    /** Keeps each body where it was as a share of the field, so turning the phone does not scatter them. */
    fun resize(widthPx: Float, heightPx: Float) {
        val side = min(widthPx, heightPx)
        if (side <= 0f) return
        val w = widthPx / side
        val h = heightPx / side
        if (w == width && h == height) return
        for (b in bodies) if (width == 0f) b.place(w, h) else {
            b.x *= w / width
            b.y *= h / height
        }
        width = w
        height = h
        for (b in bodies) b.refreshRim()
        solve(FIELD_SPAWN_PASSES, bounce = false)
    }

    /** [dtSec] is clamped to 0.1 s; [speedReactive] paces motion by [macro], [activity] and [punch]. */
    fun step(dtSec: Float, energy: Float, macro: Float = 0f, punch: Float = 0f, speedReactive: Boolean = false,
        activity: Float = 1f) {
        if (width == 0f) return
        val real = dtSec.coerceIn(0f, 0.1f)
        val glowKeep = exp(-real / FIELD_GLOW_SEC)
        for (b in bodies) b.bumpGlow *= glowKeep
        val m = macro.coerceIn(0f, 1f)
        val p = punch.coerceIn(0f, 1f)
        val a = activity.coerceIn(0f, 1f)
        val drive = m.pow(1.4f) * (0.50f + 0.50f * a) + 0.15f * a * a
        val pace = if (speedReactive) FIELD_SPEED_CRUISE + FIELD_SPEED_MACRO * drive + FIELD_SPEED_PUNCH * p else 1f
        val spinTargetScale = if (speedReactive) 0.6f + 0.8f * m else 1f
        val dt = real * energy.coerceIn(0f, 1f) * pace
        if (dt <= 0f) return
        val speedEase = 1f - exp(-dt / FIELD_SPEED_SETTLE_SEC)
        val spinEase = 1f - exp(-dt / FIELD_SPIN_SETTLE_SEC)
        val morphStep = dt / FIELD_MORPH_SEC
        for (b in bodies) {
            b.x += b.vx * dt
            b.y += b.vy * dt
            b.angle = (b.angle + b.spin * dt) % 360f
            b.spin += (b.restSpin * spinTargetScale - b.spin) * spinEase
            b.morph = if (b.morph < b.morphTarget) min(b.morphTarget, b.morph + morphStep)
                else max(b.morphTarget, b.morph - morphStep)
            val speed = sqrt(b.vx * b.vx + b.vy * b.vy)
            val goal = speed.coerceIn(FIELD_MIN_SPEED, FIELD_MAX_SPEED)
            if (speed > 0f && goal != speed) {
                val scale = (speed + (goal - speed) * speedEase) / speed
                b.vx *= scale
                b.vy *= scale
            } else if (speed == 0f) b.vx = FIELD_MIN_SPEED
            b.refreshRim()
        }
        solve(FIELD_SOLVER_PASSES, bounce = true)
    }

    // Walls first, then every pair, over and over: a body pinned by the edge or squeezed between two others
    // hands its share of a push on until nothing overlaps. Walls go first so the last word is no overlap.
    private fun solve(passes: Int, bounce: Boolean) {
        repeat(passes) {
            for (b in bodies) keepInside(b)
            var touching = false
            for (i in bodies.indices) for (j in i + 1 until bodies.size)
                if (collide(bodies[i], bodies[j], bounce)) touching = true
            if (!touching) return
        }
    }

    // True if they overlapped.
    private fun collide(a: BumpingBody, b: BumpingBody, bounce: Boolean): Boolean {
        var dx = b.x - a.x
        var dy = b.y - a.y
        val reach = a.reachMax + b.reachMax + FIELD_CONTACT_MARGIN
        val distSq = dx * dx + dy * dy
        if (distSq >= reach * reach) return false
        var dist = sqrt(distSq)
        if (dist < 1e-4f) {
            dx = 1f
            dy = 0f
            dist = 1f
        }
        val nx = dx / dist
        val ny = dy / dist
        val push = max(depth(a, b, nx, ny), depth(b, a, -nx, -ny))
        if (push <= 0f) return false
        val inverseA = 1f / a.mass
        val inverseB = 1f / b.mass
        val share = push / (inverseA + inverseB)
        a.x -= nx * share * inverseA
        a.y -= ny * share * inverseA
        b.x += nx * share * inverseB
        b.y += ny * share * inverseB
        if (!bounce) return true
        val rvx = b.vx - a.vx
        val rvy = b.vy - a.vy
        val closing = rvx * nx + rvy * ny
        // Already parting: the overlap is resolved and nothing bounces twice.
        if (closing >= 0f) return true
        val impulse = -(1f + FIELD_RESTITUTION) * closing / (inverseA + inverseB)
        a.vx -= impulse * inverseA * nx
        a.vy -= impulse * inverseA * ny
        b.vx += impulse * inverseB * nx
        b.vy += impulse * inverseB * ny
        val tangential = rvx * -ny + rvy * nx
        a.spin = (a.spin - FIELD_SPIN_KICK * tangential / a.radius * inverseA / (inverseA + inverseB))
            .coerceIn(-FIELD_MAX_SPIN, FIELD_MAX_SPIN)
        b.spin = (b.spin - FIELD_SPIN_KICK * tangential / b.radius * inverseB / (inverseA + inverseB))
            .coerceIn(-FIELD_MAX_SPIN, FIELD_MAX_SPIN)
        bumped(a)
        bumped(b)
        return true
    }

    // How far [mover] must travel along (nx, ny) for its rim to clear [still]'s bound plus the margin.
    private fun depth(still: BumpingBody, mover: BumpingBody, nx: Float, ny: Float): Float {
        val near = still.reachMax + FIELD_CONTACT_MARGIN
        var deepest = 0f
        for (i in mover.rimX.indices) {
            val px = mover.x + mover.rimX[i] - still.x
            val py = mover.y + mover.rimY[i] - still.y
            val distSq = px * px + py * py
            if (distSq >= near * near) continue
            val dist = sqrt(distSq)
            val short = still.reach(atan2(py, px)) + FIELD_CONTACT_MARGIN - dist
            if (short <= 0f) continue
            val along = if (dist > 1e-6f) (px * nx + py * ny) / dist else 1f
            deepest = max(deepest, short / max(along, FIELD_PUSH_COSINE_FLOOR))
        }
        return deepest
    }

    // A morph already under way finishes before another bump can turn it round.
    private fun bumped(body: BumpingBody) {
        body.bumpGlow = 1f
        if (body.morph == body.morphTarget) body.morphTarget = 1f - body.morphTarget
    }

    private fun keepInside(b: BumpingBody) {
        val pad = b.radius * FIELD_OVERHANG
        if (b.x < -pad) { b.x = -pad; if (b.vx < 0f) b.vx = -b.vx }
        if (b.x > width + pad) { b.x = width + pad; if (b.vx > 0f) b.vx = -b.vx }
        if (b.y < -pad) { b.y = -pad; if (b.vy < 0f) b.vy = -b.vy }
        if (b.y > height + pad) { b.y = height + pad; if (b.vy > 0f) b.vy = -b.vy }
    }
}

/**
 * The welcome-screen set: a scalloped cookie peeking down from the top, a huge circle sweeping across
 * the middle and two companions. Index order matches LivingShapes' shape pairs.
 */
internal fun welcomeBodies(contours: Array<MorphContour> = Array(4) { CircleMorph }): Array<BumpingBody> = arrayOf(
    BumpingBody(0.70f, 0.10f, heading = 2.6f, radius = 0.40f, restSpin = 3f, contour = contours[0]),
    BumpingBody(0.10f, 0.55f, heading = -0.5f, radius = 0.48f, restSpin = -1.5f, contour = contours[1]),
    BumpingBody(0.85f, 0.80f, heading = 3.9f, radius = 0.30f, restSpin = -4f, angle = 20f, contour = contours[2]),
    BumpingBody(0.25f, 0.95f, heading = 0.9f, radius = 0.27f, restSpin = 5f, angle = 10f, contour = contours[3]),
)
