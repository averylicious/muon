package dev.avery.muon

import androidx.compose.ui.geometry.Rect
import kotlin.math.abs
import kotlin.math.hypot
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HillBackdropTest {
    private val big = Rect(24f, 109f, 387f, 472f)
    private val small = Rect(16f, 110f, 68f, 162f)
    private val frame = 1f / 120f

    private fun tops(spot: HillSpot, cover: Rect? = big, reading: Boolean = false) = hillTops(spot, 411f, 914f, cover, reading)

    @Test fun theCoverHillShowsAllRoundEitherCover() {
        for (cover in listOf(big, small)) {
            val hill = tops(HillSpot.Cover, cover)!!.single()
            assertEquals(cover.center.x, hill.x, 0.01f)
            assertEquals(cover.center.y, hill.y, 0.01f)
            // Its troughs are 11% in from the crests.
            assertTrue(hill.radius * 0.89f > cover.width / 2f)
        }
    }

    @Test fun aCoverHillWaitsForItsCover() {
        assertNull(tops(HillSpot.Cover, cover = null))
        assertEquals(emptyList<HillTop>(), tops(HillSpot.None, cover = null))
        assertEquals(2, tops(HillSpot.Two, cover = null)!!.size)
    }

    @Test fun twoHillsLeaveAValleyBetweenThem() {
        for ((w, h) in listOf(411f to 914f, 914f to 411f)) for (reading in listOf(false, true)) {
            val (a, b) = hillTops(HillSpot.Two, w, h, null, reading)!!
            assertTrue(hypot(a.x - b.x, a.y - b.y) > a.radius + b.radius + 60f)
        }
    }

    @Test fun openingLyricsMovesTheHillSmoothlyAndLandsExactly() {
        val motion = HillMotion()
        val from = tops(HillSpot.Cover)!!
        val to = tops(HillSpot.Cover, small, reading = true)!!
        motion.settle(from, false)
        var last = motion[0]
        var lastStep = 0f
        var seconds = 0f
        while (!motion.settled(to, true)) {
            motion.step(to, true, frame)
            val step = abs(motion[0].radius - last.radius)
            // A spring starting out speeds up by just over 1 dp a frame.
            assertTrue("jumped by $step", step - lastStep < 1.5f)
            lastStep = step
            last = motion[0]
            seconds += frame
            assertTrue("never landed", seconds < 3f)
        }
        assertEquals(to.single(), motion[0])
        assertEquals(1f, motion.reading, 0f)
    }

    @Test fun aNewHillGrowsInPlace() {
        val motion = HillMotion()
        motion.settle(tops(HillSpot.Corner)!!, false)
        val two = tops(HillSpot.Two)!!
        motion.step(two, false, frame)
        assertEquals(two[1].x, motion[1].x, 0.01f)
        assertTrue(motion[1].radius < 5f)
    }

    @Test fun mostKicksShowAndNoneAtZeroStrength() {
        assertEquals(0f, hillKick(0f, 1f), 0f)
        assertEquals(0f, hillKick(1f, 0f), 0f)
        assertTrue(hillKick(0.3f, 1f) > 0.4f)
        assertTrue(hillKick(1f, 1f) < 1f)
    }

    @Test fun loudPartsRaiseTheHills() {
        assertTrue(hillRise(1f, true) > hillRise(0f, true) * 1.4f)
        assertEquals(hillRise(0f, false), hillRise(1f, false), 0f)
    }

    @Test fun aRippleShowsEachKickLaterFurtherOut() {
        val trail = KickTrail()
        // One kick 0.18 s ago, at 120 frames a second.
        for (f in 0..120) trail.add(f * 8_333_333L, if (f in 97..99) 1f else 0f)
        val out = FloatArray(RIPPLE_SLOTS)
        trail.read(120 * 8_333_333L, out)
        assertEquals(3, out.indices.maxBy { out[it] })
        assertEquals(0f, out[0], 0f)
        assertEquals(0f, out[RIPPLE_SLOTS - 1], 0f)
    }

    @Test fun aTrailTooShortForTheRippleIsStill() {
        val out = FloatArray(RIPPLE_SLOTS) { 9f }
        KickTrail().read(5L, out)
        assertTrue(out.all { it == 0f })
    }

    @Test fun theShaderTakesAsManySlotsAsTheTrailFills() {
        assertTrue("uKicks[$RIPPLE_SLOTS]" in HILL_SHADER)
        assertTrue("i < $RIPPLE_SLOTS;" in HILL_SHADER)
    }
}
