package dev.avery.muon

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.graphics.shapes.Morph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
class ShapeFieldTest {
    private val frame = 1f / 60f

    // On a 3 × 1 field, so x and y are in field units once it is sized.
    private fun body(x: Float, y: Float, vx: Float, radius: Float = 0.3f) =
        BumpingBody(x / 3f, y, heading = 0f, radius = radius, restSpin = 0f).apply { this.vx = vx }

    private fun field(vararg bodies: BumpingBody) = ShapeField(arrayOf(*bodies)).apply { resize(3000f, 1000f) }

    private fun gap(a: BumpingBody, b: BumpingBody) = hypot(b.x - a.x, b.y - a.y) - a.radius - b.radius

    private fun runUntilBump(field: ShapeField, seconds: Float = 20f): Boolean {
        repeat((seconds / frame).toInt()) {
            field.step(frame, energy = 1f)
            if (field.bodies.any { it.bumpGlow == 1f }) return true
        }
        return false
    }

    private val morphs = arrayOf(
        Morph(MaterialShapes.Cookie12Sided, MaterialShapes.Cookie9Sided),
        Morph(MaterialShapes.Circle, MaterialShapes.Circle),
        Morph(MaterialShapes.Clover8Leaf, MaterialShapes.Clover4Leaf),
        Morph(MaterialShapes.SoftBurst, MaterialShapes.Flower),
    )

    private fun welcomeField(widthPx: Float, heightPx: Float) =
        ShapeField(welcomeBodies(Array(morphs.size) { morphContour(morphs[it]) })).apply { resize(widthPx, heightPx) }

    // The outline as LivingShapes draws it, before its bump squeeze.
    private fun outline(body: BumpingBody, morph: Morph): FloatArray {
        val cubics = morph.asCubics(body.progress)
        val out = FloatArray(cubics.size * 8 * 2)
        val turn = body.angle * PI.toFloat() / 180f
        val side = 2f * body.radius
        var n = 0
        for (c in cubics) for (s in 0 until 8) {
            val t = s / 8f
            val u = 1f - t
            val lx = (u * u * u * c.anchor0X + 3 * u * u * t * c.control0X + 3 * u * t * t * c.control1X + t * t * t * c.anchor1X - 0.5f) * side
            val ly = (u * u * u * c.anchor0Y + 3 * u * u * t * c.control0Y + 3 * u * t * t * c.control1Y + t * t * t * c.anchor1Y - 0.5f) * side
            out[n++] = body.x + lx * cos(turn) - ly * sin(turn)
            out[n++] = body.y + lx * sin(turn) + ly * cos(turn)
        }
        return out
    }

    private fun inside(px: Float, py: Float, polygon: FloatArray): Boolean {
        var crossings = false
        var j = polygon.size - 2
        for (i in polygon.indices step 2) {
            val (xi, yi) = polygon[i] to polygon[i + 1]
            val (xj, yj) = polygon[j] to polygon[j + 1]
            if ((yi > py) != (yj > py) && px < (xj - xi) * (py - yi) / (yj - yi) + xi) crossings = !crossings
            j = i
        }
        return crossings
    }

    private fun outlinesCross(field: ShapeField): String? {
        val shapes = field.bodies.indices.map { outline(field.bodies[it], morphs[it]) }
        for (i in field.bodies.indices) for (j in field.bodies.indices) {
            if (i == j) continue
            val a = field.bodies[i]
            val b = field.bodies[j]
            if (hypot(a.x - b.x, a.y - b.y) > a.radius + b.radius + 0.01f) continue
            val points = shapes[i]
            for (p in points.indices step 2) if (inside(points[p], points[p + 1], shapes[j])) return "body $i crosses body $j"
        }
        return null
    }

    @Test fun convergingBodiesBounceApartWithoutOverlapping() {
        val a = body(0.6f, 0.5f, 0.05f)
        val b = body(2.4f, 0.5f, -0.05f)
        val field = field(a, b)
        assertTrue(runUntilBump(field))
        assertTrue("gap ${gap(a, b)}", gap(a, b) >= -1e-4f)
        assertTrue("a turned back: ${a.vx}", a.vx < 0f)
        assertTrue("b turned back: ${b.vx}", b.vx > 0f)
        assertEquals("equal bodies trade their speeds, a touch less lively", 0.05f * 0.98f, b.vx, 0.003f)
        assertEquals(1f, a.morphTarget, 0f)
        assertEquals(1f, b.morphTarget, 0f)
        repeat(60) { field.step(frame, 1f, 0f) }
        assertTrue("parting", gap(a, b) > 0f)
        assertTrue("the glow eases off", a.bumpGlow < 0.01f)
    }

    @Test fun aGlancingBumpSetsBothSpinning() {
        val a = body(0.6f, 0.45f, 0.05f)
        val b = body(2.4f, 0.75f, -0.05f)
        val field = field(a, b)
        assertTrue(runUntilBump(field))
        assertTrue("a spin ${a.spin}", abs(a.spin) > 1f)
        assertTrue("b spin ${b.spin}", abs(b.spin) > 1f)
    }

    @Test fun aHeavierBodyIsPushedLess() {
        val small = body(0.6f, 0.5f, 0.05f, radius = 0.2f)
        val large = body(2.4f, 0.5f, -0.05f, radius = 0.4f)
        val field = field(small, large)
        assertTrue(runUntilBump(field))
        assertTrue(abs(small.vx) > abs(large.vx))
    }

    @Test fun nothingMovesAtRest() {
        val field = welcomeField(1080f, 2400f)
        val before = field.bodies.map { listOf(it.x, it.y, it.angle, it.morph) }
        repeat(600) { field.step(frame, energy = 0f, macro = 1f, punch = 1f, speedReactive = true) }
        assertEquals(before, field.bodies.map { listOf(it.x, it.y, it.angle, it.morph) })
    }

    @Test fun beatSpeedGlidesBetweenKicksAndTracksMacroEnergy() {
        fun motion(macro: Float, punch: Float, speedReactive: Boolean, activity: Float = 0f): Pair<Float, Float> {
            val body = BumpingBody(1f / 3f, 0.5f, heading = 0f, radius = 0.3f, restSpin = 10f)
            val field = field(body)
            repeat(30) { field.step(frame, 1f, macro, punch, speedReactive, activity) }
            return body.x - 1f to body.angle
        }
        val (drift, turn) = motion(0f, 0f, speedReactive = false)
        assertEquals("off, a beat changes nothing", drift to turn, motion(1f, 1f, speedReactive = false, activity = 1f))
        val (calmDrift, _) = motion(0f, 0f, speedReactive = true, activity = 0f)
        assertEquals("calm drift at whisper macro", drift * FIELD_SPEED_CRUISE, calmDrift, 1e-4f)
        val (slowLoudDrift, _) = motion(1f, 0f, speedReactive = true, activity = 0f)
        val (fastDropDrift, _) = motion(1f, 1f, speedReactive = true, activity = 1f)
        assertTrue("fast drop moves faster than slow loud passage", fastDropDrift > slowLoudDrift * 1.5f)
        val topPace = FIELD_SPEED_CRUISE + FIELD_SPEED_MACRO * 1.15f + FIELD_SPEED_PUNCH
        assertEquals("drop drift at peak macro + activity + punch", drift * topPace, fastDropDrift, 1e-4f)
    }

    @Test fun theReachFollowsLobesAndValleys() {
        val cookie = contourProfile(MaterialShapes.Cookie12Sided.cubics, cushion = 0f)
        // Cookie12Sided is turned so a lobe points straight up, as drawn with y down.
        val lobe = cookie.at(-PI.toFloat() / 2f)
        val valley = cookie.at(-PI.toFloat() / 2f + PI.toFloat() / 12f)
        assertEquals("the lobe touches its box", 0.5f, lobe, 0.01f)
        assertTrue("lobe $lobe, valley $valley", valley < lobe - 0.025f)
        for (shape in listOf(MaterialShapes.Cookie12Sided, MaterialShapes.Clover8Leaf, MaterialShapes.SoftBurst,
            MaterialShapes.Flower, MaterialShapes.Clover4Leaf)) {
            val profile = contourProfile(shape.cubics, cushion = 0f)
            for (c in shape.cubics) for (s in 0..16) {
                val t = s / 16f
                val u = 1f - t
                val x = u * u * u * c.anchor0X + 3 * u * u * t * c.control0X + 3 * u * t * t * c.control1X + t * t * t * c.anchor1X - 0.5f
                val y = u * u * u * c.anchor0Y + 3 * u * u * t * c.control0Y + 3 * u * t * t * c.control1Y + t * t * t * c.anchor1Y - 0.5f
                assertTrue(hypot(x, y) <= profile.at(atan2(y, x)) + 1e-4f)
            }
        }
        assertEquals(0.5f, contourProfile(MaterialShapes.Circle.cubics, cushion = 0f).farthest, 0.005f)
    }

    @Test fun aBodysReachTurnsWithIt() {
        val contour = morphContour(morphs[0])
        val body = BumpingBody(0f, 0f, heading = 0f, radius = 0.4f, restSpin = 0f, contour = contour)
        val up = -PI.toFloat() / 2f
        val notch = PI.toFloat() / 12f
        val lobeReach = body.reach(up)
        assertTrue(body.reach(up + notch) < lobeReach - 0.02f)
        body.angle = 15f
        assertEquals(lobeReach, body.reach(up + notch), 1e-4f)
    }

    @Test fun shapesNeverSpawnCrossedWhateverTheScreen() {
        for ((w, h) in listOf(1080f to 2400f, 2400f to 1080f, 1000f to 1000f, 1812f to 2176f, 2176f to 1812f, 720f to 1600f)) {
            val field = welcomeField(w, h)
            assertEquals("${w}x$h", null, outlinesCross(field))
        }
    }

    @Test fun outlinesKissButNeverCrossForMinutes() {
        for ((w, h) in listOf(1080f to 2400f, 2400f to 1080f)) {
            val field = welcomeField(w, h)
            var bumps = 0
            repeat(3 * 60 * 60) {
                field.step(frame, 1f, macro = 0.8f, punch = if (it % 30 < 3) 1f else 0f, speedReactive = true)
                if (field.bodies.any { b -> b.bumpGlow == 1f }) bumps++
                outlinesCross(field)?.let { crossed -> throw AssertionError("${w}x$h frame $it: $crossed") }
            }
            assertTrue("they meet: $bumps", bumps > 5)
        }
    }

    @Test fun aPileUpInACornerNeverCrosses() {
        val contours = Array(morphs.size) { morphContour(morphs[it]) }
        val bodies = arrayOf(
            BumpingBody(0.2f, 0.2f, heading = (PI * 1.25).toFloat(), radius = 0.40f, restSpin = 20f, contour = contours[0]),
            BumpingBody(0.6f, 0.3f, heading = (PI * 1.1).toFloat(), radius = 0.48f, restSpin = -20f, contour = contours[1]),
            BumpingBody(0.3f, 0.7f, heading = (PI * 1.4).toFloat(), radius = 0.30f, restSpin = 25f, contour = contours[2]),
            BumpingBody(0.7f, 0.8f, heading = (PI * 1.2).toFloat(), radius = 0.27f, restSpin = -25f, contour = contours[3]),
        )
        val field = ShapeField(bodies).apply { resize(1000f, 1000f) }
        assertEquals(null, outlinesCross(field))
        repeat(20 * 60) {
            // Every body is shoved toward the top-left corner each frame, so they pile up there.
            for (b in field.bodies) {
                b.vx -= 0.02f
                b.vy -= 0.02f
            }
            field.step(frame, 1f, macro = 1f, punch = 1f, speedReactive = true)
            outlinesCross(field)?.let { crossed -> throw AssertionError("frame $it: $crossed") }
        }
    }

    @Test fun shapesStayWithinTheOverhangForever() {
        for ((w, h) in listOf(1080f to 2400f, 2400f to 1080f)) {
            val field = welcomeField(w, h)
            repeat(20 * 60 * 60) {
                field.step(frame, 1f, macro = 0.8f, punch = if (it % 30 < 3) 1f else 0f, speedReactive = true)
                for (b in field.bodies) {
                    val pad = b.radius * FIELD_OVERHANG + 1e-3f
                    assertTrue(b.x in -pad..field.width + pad && b.y in -pad..field.height + pad)
                }
            }
            for (b in field.bodies) assertTrue("still drifting", hypot(b.vx, b.vy) > 0.03f)
        }
    }

    @Test fun turningThePhoneKeepsEachShapeInItsPlace() {
        val field = welcomeField(1000f, 2000f)
        val share = field.bodies.map { it.x / field.width to it.y / field.height }
        field.resize(2000f, 1000f)
        assertEquals(2f, field.width, 0f)
        assertEquals(1f, field.height, 0f)
        // Only bodies the new shape left overlapping are eased apart.
        val moved = field.bodies.indices.count { i ->
            val b = field.bodies[i]
            abs(share[i].first - b.x / field.width) > 1e-5f || abs(share[i].second - b.y / field.height) > 1e-5f
        }
        assertTrue("moved $moved", moved <= 2)
        assertEquals(null, outlinesCross(field))
    }
}
