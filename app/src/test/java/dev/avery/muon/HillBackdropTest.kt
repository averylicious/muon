package dev.avery.muon

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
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

    // Pulses as the detector makes them, a jump and then its release, read as early as the app reads them.
    private fun accents(hits: List<Pair<Float, Float>>, seconds: Float): FloatArray {
        val envelope = AccentEnvelope()
        val ahead = (ACCENT_AHEAD_US + BEAT_DISPLAY_LEAD_US) / 1e6f
        return FloatArray((seconds / frame).toInt()) { i ->
            val at = i * frame + ahead
            val pulse = hits.filter { it.first <= at }.maxOfOrNull { it.second * exp(-(at - it.first) / BEAT_RELEASE_SEC) } ?: 0f
            envelope.step(pulse, 1f, frame)
        }
    }

    // As in a 126 BPM drop: the kick, and a weaker note halfway to the next.
    private val drop = (0 until 20).map { 1f + it * 0.238f to if (it % 2 == 0) 0.77f else 0.46f }

    private fun FloatArray.peakNear(at: Float): Int = ((at - 0.1f) / frame).toInt().let { from -> (from..from + 24).maxBy { this[it] } }

    @Test fun aKickPeaksWithItsSoundAllOverTheScreen() {
        val shown = accents(drop, 6f)
        // A frame takes about two frames' time to reach the glass.
        val glass = 0.02f
        for ((at, _) in drop.filter { it.second > 0.6f }.drop(2)) for (sweep in listOf(0f, RIPPLE_SEC))
            assertEquals(at, shown.peakNear(at) * frame + glass + sweep, 0.05f)
    }

    @Test fun kicksStandOutAndSettleBeforeTheNextHit() {
        val shown = accents(drop, 6f)
        val kick = shown[shown.peakNear(drop[10].first)]
        val note = shown[shown.peakNear(drop[11].first)]
        assertTrue("$kick against $note", kick > 1.4f * note)
        val between = (shown.peakNear(drop[10].first)..shown.peakNear(drop[11].first)).minOf { shown[it] }
        assertTrue("only fell to $between of $kick", between < 0.35f * kick)
    }

    @Test fun aKickNeverMovesTheLandInOneFrame() {
        // A steady drop, and the first loud kick after a quiet stretch.
        val quietThenLoud = (0 until 12).map { 1f + it * 0.238f to if (it < 8) 0.2f else 0.95f }
        for (hits in listOf(drop, quietThenLoud))
            assertTrue(accents(hits, 6f).asList().zipWithNext { a, b -> abs(b - a) }.max() < 0.17f)
    }

    @Test fun aQuietPassageStillAnswersButMovesLess() {
        val quiet = accents(drop.map { it.first to it.second * 0.3f }, 6f).max()
        assertTrue(quiet > 0.2f && quiet < 0.8f * accents(drop, 6f).max())
    }

    @Test fun aFaintNoteBetweenKicksStillShows() {
        val shown = accents(drop.mapIndexed { i, (at, size) -> at to if (i % 2 == 0) size else 0.24f }, 6f)
        val note = shown[shown.peakNear(drop[11].first)]
        assertTrue("only $note", note > 0.2f)
    }

    @Test fun aRippleReachesEveryCornerInItsTime() {
        for (spot in HillSpot.entries) for (hill in tops(spot)!!) for (x in listOf(0f, 411f)) for (y in listOf(0f, 914f))
            assertTrue(hypot(x - hill.x, y - hill.y) - hill.radius <= rippleReach(hill, 411f, 914f) + 0.01f)
    }

    @Test fun loudPartsRaiseTheHills() {
        assertTrue(hillRise(1f, true) > hillRise(0f, true) * 1.4f)
        assertEquals(hillRise(0f, false), hillRise(1f, false), 0f)
    }

    @Test fun aRippleShowsEachKickLaterFurtherOut() {
        val trail = KickTrail()
        // One kick three slots ago, in millisecond frames.
        val at = 300 - (3 * RIPPLE_SLOT_SEC * 1000).toInt()
        for (ms in 270..300) trail.add(ms * 1_000_000L, if (ms in at - 2..at + 2) 1f else 0f)
        val out = FloatArray(RIPPLE_SLOTS)
        trail.read(300_000_000L, out)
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
        assertEquals(0, RIPPLE_SLOTS % 4)
        for (g in 0 until RIPPLE_SLOTS / 4) assertTrue("uKicks$g" in HILL_SHADER)
    }

    @Test fun wrapTurnsKeepsAnyPhaseInUnitInterval() {
        assertEquals(0f, wrapTurns(0.0), 1e-6f)
        assertEquals(0.25f, wrapTurns(0.5 * PI), 1e-6f)
        assertEquals(0.75f, wrapTurns(-0.5 * PI), 1e-6f)
        assertEquals(0.5f, wrapTurns(1001.0 * PI), 1e-5f)
        val tinyNeg = wrapTurns(-1e-18)
        assertTrue("got $tinyNeg", tinyNeg >= 0f && tinyNeg < 1f)
    }

    @Test fun coverHoleStaysStrictlyInsideRoundedCorners() {
        val density = 2.625f
        val screen = Size(1080f, 2400f)
        val coverPx = Rect(big.left * density, big.top * density, big.right * density, big.bottom * density)
        val hole = opaqueCoverHole(coverPx, screen, density, lowerBlur = false)!!
        val cornerPx = coverCorner(coverPx.width, NOW_PLAYING_COVER_CORNER.value * density)
        // Every corner of hole must lie strictly inside the rounded corner arc with margin to spare.
        val corners = listOf(
            hole.left to hole.top to (coverPx.left + cornerPx to coverPx.top + cornerPx),
            hole.right to hole.top to (coverPx.right - cornerPx to coverPx.top + cornerPx),
            hole.left to hole.bottom to (coverPx.left + cornerPx to coverPx.bottom - cornerPx),
            hole.right to hole.bottom to (coverPx.right - cornerPx to coverPx.bottom - cornerPx),
        )
        for ((pt, center) in corners) {
            val dist = hypot(pt.first - center.first, pt.second - center.second)
            assertTrue("corner $pt too close to rounded arc: $dist vs $cornerPx", dist < cornerPx - density)
        }
        // Skips a substantial portion (> 30%) of the portrait screen.
        val savedShare = (hole.width * hole.height) / (screen.width * screen.height)
        assertTrue("expected > 30% saved, got $savedShare", savedShare > 0.30f)
    }

    @Test fun coverHoleStaysClearOfLowerBlurAndTinyCovers() {
        val density = 2.625f
        val screen = Size(1080f, 2400f)
        val lowCover = Rect(60f, 900f, 1020f, 1860f)
        val hole = opaqueCoverHole(lowCover, screen, density, lowerBlur = true)!!
        assertTrue(hole.bottom <= screen.height * 0.54f - 12f * density)
        val tinyPx = Rect(small.left * density, small.top * density, small.right * density, small.bottom * density)
        assertNull(opaqueCoverHole(tinyPx, screen, density, lowerBlur = false))
    }

    @Test fun surroundRectsPartitionScreenMinusHoleExactly() {
        val screen = Size(1080f, 2400f)
        val hole = Rect(87f, 310f, 991f, 1214f)
        val strips = surroundRects(screen, hole)
        assertEquals(4, strips.size)
        val totalArea = strips.sumOf { (it.width * it.height).toDouble() } + (hole.width * hole.height).toDouble()
        assertEquals((screen.width * screen.height).toDouble(), totalArea, 0.01)
        for (i in strips.indices) {
            assertTrue(!strips[i].overlaps(hole))
            for (j in i + 1 until strips.size) assertTrue(!strips[i].overlaps(strips[j]))
        }
    }

    @Test fun floatHalfRoundTripIsAccurateOnGridRange() {
        for (v in listOf(0f, -0f, 0.15f, 0.25f, 0.5f, 0.75f, 0.85f, 1f, -1f, 0.33333334f, 0.0001f)) {
            val h = floatToHalf(v)
            val back = halfToFloat(h)
            assertEquals(v, back, maxOf(1e-3f * abs(v), 1e-6f))
        }
        // Dekker split recovers > 20 bits of precision in [0.25, 0.75].
        val x = 0.61803399f
        val hi = halfToFloat(floatToHalf(x))
        val lo = halfToFloat(floatToHalf(0.5f + (x - hi) * 1024f))
        val recon = hi + (lo - 0.5f) / 1024f
        assertEquals(x, recon, 1e-6f)
    }

    @Test fun landGridStaysStrictlyInPositiveUnitRange() {
        val gw = 38
        val gh = 80
        val out = ShortArray(gw * gh * 4)
        fillLandGrid(out, gw, gh, originX = 120f, originY = -48f, stepDp = LAND_GRID_STEP_DP, turn1 = 0.37f, turn2 = 0.61f)
        for (i in out.indices) {
            val v = halfToFloat(out[i])
            assertTrue("channel $i out of safe range: $v", v > 0.10f && v < 0.90f)
        }
    }
}
