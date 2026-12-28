package dev.avery.muon

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.graphics.shapes.Cubic
import androidx.graphics.shapes.Morph
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot

@OptIn(ExperimentalMaterial3ExpressiveApi::class)
class GroundArtTest {
    private val nine = Morph(MaterialShapes.Circle, MaterialShapes.Cookie9Sided)
    private val twelve = Morph(MaterialShapes.Circle, MaterialShapes.Cookie12Sided)

    // Distances from the centre the art turns about, in outer radii of the unit box.
    private fun reaches(cubics: List<Cubic>): List<Float> = cubics.flatMap { c ->
        (0..12).map { s ->
            val t = s / 12f
            val u = 1f - t
            val x = u * u * u * c.anchor0X + 3 * u * u * t * c.control0X + 3 * u * t * t * c.control1X + t * t * t * c.anchor1X
            val y = u * u * u * c.anchor0Y + 3 * u * u * t * c.control0Y + 3 * u * t * t * c.control1Y + t * t * t * c.anchor1Y
            2f * hypot(x - 0.5f, y - 0.5f)
        }
    }

    @Test fun noVisibleLineEverTouchesTheShape() {
        val shape = (0..200).maxOf { i ->
            val lobes = artLobes(i * 26f / 200)
            reaches((if (lobes >= 0f) nine else twelve).asCubics(abs(lobes))).max()
        }
        for (i in 0..ART_LINES * 20) {
            val at = i / 20f
            if (lineAlpha(at) == 0f) continue
            val line = lineRadius(at) * reaches(nine.asCubics(lineLobes(at))).min()
            assertTrue("line $at reaches in to $line, the shape out to $shape", line > shape + 0.02f)
        }
    }

    @Test fun theShapeOnlyChangesCookieAsACircle() {
        var last = artLobes(0f)
        for (i in 1..2600) {
            val lobes = artLobes(i / 100f)
            assertTrue("jump at $i", abs(lobes - last) < 0.02f)
            last = lobes
        }
        assertEquals(1f, artLobes(0f), 0f)
        assertEquals(-1f, artLobes(26f * 0.6f), 0f)
        assertEquals(artLobes(1f), artLobes(27f), 1e-3f)
    }

    @Test fun linesFinishTheirStepAndRest() {
        var way = 0f
        repeat(40) { way = stepLines(way, pulsing = true, dt = 1f / 60f) }
        assertTrue(way > 0f)
        var frames = 0
        while (way > 0f) { way = stepLines(way, pulsing = false, dt = 1f / 60f); frames++ }
        assertTrue("$frames", frames in 1..160)
        assertEquals(0f, stepLines(0f, pulsing = false, dt = 1f), 0f)
    }

    @Test fun aStepOutwardsLooksTheSameAsNone() {
        // The first line must be unseen where it starts, and the last where it ends, or the loop would blink.
        assertEquals(0f, lineAlpha(0f), 0f)
        assertTrue(lineAlpha(ART_LINES.toFloat()) < 0.03f)
    }

    @Test fun theShapeGrowsAsTheLibraryLoads() {
        for (sideways in listOf(false, true)) {
            val sizes = listOf(0f, 0.5f, 1f).map { artPlace(ConnectStep.Connecting, it, 1080f, 2400f, sideways).radius }
            assertEquals(sizes.sorted(), sizes)
            assertTrue(sizes.last() > sizes.first())
        }
    }

    @Test fun inTheHeaderTheShapeKeepsClearOfTheGreetingAndTheViews() {
        // The greeting's longest line is about half the width, and the view buttons start at 0.57 of it down.
        val place = headerPlace(1080f, 1080f)
        assertTrue(place.x - place.radius > 0.55f * 1080f)
        assertTrue(place.y + place.radius < 0.5f * 1080f)
    }

    @Test fun foldingTakesTheShapeOffTheTop() {
        val gone = foldedPlace(headerPlace(1080f, 1080f), 1f, 1080f)
        assertTrue(gone.y + gone.radius < 0.1f * 1080f)
        assertEquals(headerPlace(1080f, 1080f), foldedPlace(headerPlace(1080f, 1080f), 0f, 1080f))
    }

    @Test fun theHeaderRestsHalfAMinuteAfterTheLastTouch() {
        val art = GroundArt()
        art.touched(1_000L)
        art.doze(30_999L)
        assertTrue(art.awake)
        art.doze(31_000L)
        assertTrue(!art.awake)
        art.touched(40_000L)
        art.doze(40_001L)
        assertTrue(art.awake)
    }

    @Test fun aGlideLandsExactly() {
        var at = 0f
        repeat(240) { at = artGlide(at, 100f, 1f / 60f) }
        assertEquals(100f, at, 0f)
    }

    @Test fun aGlideArrivesWhateverTheFrameRate() {
        fun after(frames: Int) = (1..frames).fold(0f) { at, _ -> artGlide(at, 100f, 1f / frames) }
        assertEquals(after(30), after(120), 0.01f)
        assertTrue(after(60) > 99f)
    }

    @Test fun artMaskSideCoversTheOuterRingAndStaysBounded() {
        val header = headerPlace(1080f, 1080f)
        val outer = header.radius * lineRadius((ART_LINES - 1).toFloat())
        val side = artMaskSide(outer, padPx = 4f)
        assertTrue("header lines should bake at native 1:1 resolution ($side)", side >= (2f * outer + 8f).toInt())
        assertTrue(side <= MAX_ART_MASK_SIDE)
        assertEquals(MAX_ART_MASK_SIDE, artMaskSide(2000f, padPx = 4f))
        assertEquals(1, artMaskSide(0f, padPx = 0f))
    }

    @Test fun artMaskReuseAllowsFoldingAndDemandsExactAtRest() {
        val rest = headerPlace(1080f, 1080f).radius
        val folded = foldedPlace(headerPlace(1080f, 1080f), 1f, 1080f).radius
        assertTrue(artMaskFits(rest, rest, exact = true))
        assertTrue(artMaskFits(folded, rest, exact = false))
        assertTrue(!artMaskFits(rest, rest * 1.44f, exact = true))
        assertTrue(!artMaskFits(rest * 1.3f, rest, exact = false))
        assertTrue(!artMaskFits(0f, rest, exact = false))
        assertEquals(rest, artMaskBakeRadius(rest, folded, exact = false), 0f)
        assertEquals(rest * 1.4f, artMaskBakeRadius(rest, rest * 1.4f, exact = false), 0f)
    }

    @Test fun arrivalFlightStartsAtZeroAndDoesNotSkipThroughStalls() {
        val bounce = BarLook().bounce
        val duration = arrivalSeconds(bounce)
        assertEquals(bounceSeconds(bounce), duration, 0f)
        assertEquals(bounceTravel(0.08f, bounce), arrivalTravel(0.08f, bounce), 0f)
        // First flight frame ignores pre-switch frame time.
        var elapsed = stepArrival(null, dt = 0.05f, duration = duration)
        assertEquals(0f, elapsed!!, 0f)
        assertEquals(0f, arrivalTravel(elapsed, bounce), 1e-6f)
        // Three stalled 50 ms frames still leave most of the flight visible instead of jumping to the corner.
        val seen = mutableListOf(arrivalTravel(elapsed, bounce))
        repeat(3) {
            elapsed = stepArrival(elapsed, dt = 0.05f, duration = duration)
            seen += arrivalTravel(elapsed!!, bounce)
        }
        assertEquals(3f * ARRIVAL_MAX_STEP_SEC, elapsed!!, 1e-5f)
        assertTrue("after 3 stall frames the shape should still be early in flight: $seen", seen.last() < 0.4f)
        // Smooth 120 Hz frames advance at exact wall time and eventually settle.
        val before = elapsed!!
        elapsed = stepArrival(elapsed, dt = 1f / 120f, duration = duration)
        assertEquals(before + 1f / 120f, elapsed!!, 1e-6f)
        var frames = 0
        while (elapsed != null && frames++ < 500) {
            seen += arrivalTravel(elapsed, bounce)
            elapsed = stepArrival(elapsed, dt = 1f / 120f, duration = duration)
        }
        assertEquals(null, elapsed)
        assertTrue("flight should cross midpoint and bounce", seen.any { it in 0.4f..0.6f } && seen.max() > 1.1f)
    }

    @Test fun holdConnectDelaysOnlyTheLibraryFlight() {
        val art = GroundArt()
        art.holdConnect = true
        art.placed = ArtAt.Library
        assertEquals(ArtAt.Connect, art.at)
        art.placed = ArtAt.Nowhere
        assertEquals(ArtAt.Nowhere, art.at)
        art.placed = ArtAt.Library
        art.holdConnect = false
        assertEquals(ArtAt.Library, art.at)
    }
}
