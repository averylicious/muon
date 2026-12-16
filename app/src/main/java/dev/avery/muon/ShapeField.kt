package dev.avery.muon

import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

// Units are the screen's shorter side, so a circle stays round and collisions are true either way up.
private const val FIELD_CRUISE_SPEED = 0.05f
private const val FIELD_MIN_SPEED = 0.03f
private const val FIELD_MAX_SPEED = 0.11f
private const val FIELD_SPEED_SETTLE_SEC = 1.6f
private const val FIELD_RESTITUTION = 0.96f
// Degrees per second of spin per unit of tangential speed at contact, over the body's radius.
private const val FIELD_SPIN_KICK = 140f
private const val FIELD_MAX_SPIN = 24f
private const val FIELD_SPIN_SETTLE_SEC = 3.5f
// How far past an edge, as a share of its radius, a centre may drift before it turns back.
internal const val FIELD_OVERHANG = 0.45f
private const val FIELD_GLOW_SEC = 0.15f
private const val FIELD_MORPH_SEC = 1.4f
private const val FIELD_BEAT_SURGE = 0.8f

/**
 * One drifting outline. [x], [y] and [radius] are in field units; [fx], [fy] place it as shares of the
 * field until the first [ShapeField.resize]. [restSpin] is the degrees per second it settles back to.
 */
internal class BumpingBody(private val fx: Float, private val fy: Float, heading: Float, val radius: Float,
    val restSpin: Float, var angle: Float = 0f) {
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

    internal fun place(width: Float, height: Float) {
        x = fx * width
        y = fy * height
    }
}

/** Elastic drift for [bodies]; a pause slows it to a stop and a beat hurries it a little. */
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
    }

    /** [dtSec] is real time, clamped to 0.1 s; motion runs at [energy], quickened by [beat]. */
    fun step(dtSec: Float, energy: Float, beat: Float) {
        if (width == 0f) return
        val real = dtSec.coerceIn(0f, 0.1f)
        val glowKeep = exp(-real / FIELD_GLOW_SEC)
        for (b in bodies) b.bumpGlow *= glowKeep
        val dt = real * energy.coerceIn(0f, 1f) * (1f + beat.coerceIn(0f, 1f) * FIELD_BEAT_SURGE)
        if (dt <= 0f) return
        val speedEase = 1f - exp(-dt / FIELD_SPEED_SETTLE_SEC)
        val spinEase = 1f - exp(-dt / FIELD_SPIN_SETTLE_SEC)
        val morphStep = dt / FIELD_MORPH_SEC
        for (b in bodies) {
            b.x += b.vx * dt
            b.y += b.vy * dt
            b.angle = (b.angle + b.spin * dt) % 360f
            b.spin += (b.restSpin - b.spin) * spinEase
            b.morph = if (b.morph < b.morphTarget) min(b.morphTarget, b.morph + morphStep)
                else max(b.morphTarget, b.morph - morphStep)
            val speed = sqrt(b.vx * b.vx + b.vy * b.vy)
            val goal = speed.coerceIn(FIELD_MIN_SPEED, FIELD_MAX_SPEED)
            if (speed > 0f && goal != speed) {
                val scale = (speed + (goal - speed) * speedEase) / speed
                b.vx *= scale
                b.vy *= scale
            } else if (speed == 0f) b.vx = FIELD_MIN_SPEED
        }
        for (i in bodies.indices) for (j in i + 1 until bodies.size) collide(bodies[i], bodies[j])
        for (b in bodies) keepInside(b)
    }

    private fun collide(a: BumpingBody, b: BumpingBody) {
        var dx = b.x - a.x
        var dy = b.y - a.y
        val reach = a.radius + b.radius
        val distSq = dx * dx + dy * dy
        if (distSq >= reach * reach) return
        var dist = sqrt(distSq)
        if (dist < 1e-4f) {
            dx = 1f
            dy = 0f
            dist = 1f
        }
        val nx = dx / dist
        val ny = dy / dist
        val inverseA = 1f / a.mass
        val inverseB = 1f / b.mass
        val share = (reach - min(dist, reach)) / (inverseA + inverseB)
        a.x -= nx * share * inverseA
        a.y -= ny * share * inverseA
        b.x += nx * share * inverseB
        b.y += ny * share * inverseB
        val rvx = b.vx - a.vx
        val rvy = b.vy - a.vy
        val closing = rvx * nx + rvy * ny
        // Already parting: the overlap is resolved and nothing bounces twice.
        if (closing >= 0f) return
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
 * the middle and three companions. Index order matches LivingShapes' shape pairs.
 */
internal fun welcomeBodies(): Array<BumpingBody> = arrayOf(
    BumpingBody(0.62f, 0.06f, heading = 2.6f, radius = 0.44f, restSpin = 3f),
    BumpingBody(0.08f, 0.52f, heading = -0.5f, radius = 0.52f, restSpin = -1.5f),
    BumpingBody(0.96f, 0.72f, heading = 3.9f, radius = 0.30f, restSpin = -4f, angle = 20f),
    BumpingBody(0.18f, 0.97f, heading = 0.9f, radius = 0.34f, restSpin = 3.5f, angle = 10f),
    BumpingBody(0.86f, 0.34f, heading = 2.0f, radius = 0.26f, restSpin = 5f),
)
