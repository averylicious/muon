package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

class ShapeFieldTest {
    private val frame = 1f / 60f

    /** On a 3 × 1 field, so [x] and [y] are in field units once it is sized. */
    private fun body(x: Float, y: Float, vx: Float, radius: Float = 0.3f) =
        BumpingBody(x / 3f, y, heading = 0f, radius = radius, restSpin = 0f).apply { this.vx = vx }

    private fun field(vararg bodies: BumpingBody) = ShapeField(arrayOf(*bodies)).apply { resize(3000f, 1000f) }

    private fun gap(a: BumpingBody, b: BumpingBody) = hypot(b.x - a.x, b.y - a.y) - a.radius - b.radius

    private fun runUntilBump(field: ShapeField, seconds: Float = 20f): Boolean {
        repeat((seconds / frame).toInt()) {
            field.step(frame, energy = 1f, beat = 0f)
            if (field.bodies.any { it.bumpGlow == 1f }) return true
        }
        return false
    }

    @Test fun convergingBodiesBounceApartWithoutOverlapping() {
        val a = body(0.6f, 0.5f, 0.05f)
        val b = body(2.4f, 0.5f, -0.05f)
        val field = field(a, b)
        assertTrue(runUntilBump(field))
        assertTrue("gap ${gap(a, b)}", gap(a, b) >= -1e-4f)
        assertTrue("a turned back: ${a.vx}", a.vx < 0f)
        assertTrue("b turned back: ${b.vx}", b.vx > 0f)
        assertEquals("equal bodies trade their speeds, a little less lively", 0.05f * 0.96f, b.vx, 0.003f)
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
        val field = ShapeField(welcomeBodies()).apply { resize(1080f, 2400f) }
        val before = field.bodies.map { listOf(it.x, it.y, it.angle) }
        repeat(600) { field.step(frame, energy = 0f, beat = 1f) }
        assertEquals(before, field.bodies.map { listOf(it.x, it.y, it.angle) })
    }

    @Test fun aBeatHurriesTheDrift() {
        fun travel(beat: Float): Float {
            val field = field(body(1f, 0.5f, 0.05f))
            repeat(30) { field.step(frame, 1f, beat) }
            return field.bodies[0].x - 1f
        }
        assertTrue(travel(1f) > travel(0f) * 1.5f)
    }

    @Test fun shapesStayWithinTheOverhangForever() {
        for ((w, h) in listOf(1080f to 2400f, 2400f to 1080f)) {
            val field = ShapeField(welcomeBodies()).apply { resize(w, h) }
            repeat(20 * 60 * 60) {
                field.step(frame, 1f, if (it % 30 < 3) 1f else 0f)
                for (b in field.bodies) {
                    val pad = b.radius * FIELD_OVERHANG + 1e-4f
                    assertTrue(b.x in -pad..field.width + pad && b.y in -pad..field.height + pad)
                }
            }
            for (b in field.bodies) assertTrue("still drifting", hypot(b.vx, b.vy) > 0.02f)
        }
    }

    @Test fun turningThePhoneKeepsEachShapeInItsPlace() {
        val field = ShapeField(welcomeBodies()).apply { resize(1000f, 2000f) }
        val share = field.bodies.map { it.x / field.width to it.y / field.height }
        field.resize(2000f, 1000f)
        assertEquals(2f, field.width, 0f)
        assertEquals(1f, field.height, 0f)
        field.bodies.forEachIndexed { i, b ->
            assertEquals(share[i].first, b.x / field.width, 1e-5f)
            assertEquals(share[i].second, b.y / field.height, 1e-5f)
        }
    }
}
