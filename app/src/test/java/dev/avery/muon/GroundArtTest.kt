package dev.avery.muon

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.ui.geometry.Size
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
        for (sideways in listOf(false, true)) for (besidePlayer in listOf(false, true)) {
            val sizes = listOf(0f, 0.5f, 1f).map { artPlace(ConnectStep.Connecting, it, 1080f, 2400f, sideways, besidePlayer).radius }
            assertEquals(sizes.sorted(), sizes)
            assertTrue(sizes.last() > sizes.first())
        }
    }

    @Test fun sidewaysTheShapeKeepsClearOfTheTitleAndShowsBesideThePlayer() {
        val (width, height) = 914f to 411f
        for (step in ConnectStep.entries) {
            val alone = artPlace(step, null, width, height, sideways = true)
            assertTrue("$step", alone.x - alone.radius > 0.62f * width && alone.x + alone.radius < width && alone.y - alone.radius > 0f)
            val beside = artPlace(step, null, width, height, sideways = true, besidePlayer = true)
            // “Reconnecting…” ends at 0.37 of the width, “Bring your library along.” at 0.55, and the card starts at 0.69.
            assertTrue("$step", beside.x - beside.radius in (if (step.waiting) 0.47f else 0.58f) * width..0.64f * width)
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

    @Test fun theShutCurtainCoversEveryCornerOfTheWindow() {
        for ((width, height) in listOf(1080f to 2400f, 720f to 1280f, 1840f to 2208f)) {
            val shut = curtainPlace(width, height)
            assertTrue("$width x $height", shut.radius * reaches(nine.asCubics(1f)).min() > hypot(width, height) / 2f)
        }
    }

    @Test fun theCurtainShrinksByTheSameShareAtEveryStep() {
        val from = curtainPlace(1080f, 2400f)
        val to = headerPlace(1080f, 1080f)
        val sizes = (0..10).map { artZoom(from, to, it / 10f).radius }
        for (i in 2..10) assertEquals(sizes[1] / sizes[0], sizes[i] / sizes[i - 1], 1e-3f)
        val there = artZoom(from, to, 1f)
        assertEquals(to.x, there.x, 0.5f)
        assertEquals(to.y, there.y, 0.5f)
        assertEquals(to.radius, there.radius, 0.5f)
    }

    @Test fun sidewaysTheCurtainLeavesNothingOfTheShape() {
        val art = GroundArt().apply { step = ConnectStep.Reconnecting; sideways = true; pastTitle = 500f }
        val motion = art.motion.apply { size = Size(914f, 411f); unit = 411f; settle(art) }
        art.curtain = Curtain.Closing
        repeat(30) { motion.step(1f / 60f, art) }
        assertEquals(Curtain.Shut, art.curtain)
        art.placed = ArtAt.Nowhere
        var last = motion.place!!.radius
        repeat(240) {
            motion.step(1f / 60f, art)
            val radius = motion.place!!.radius
            assertTrue("$radius after $last", radius <= last + 0.01f)
            last = radius
        }
        assertEquals(Curtain.Open, art.curtain)
        assertEquals(0f, motion.shown, 0f)
        assertTrue(motion.settled(art))
    }

    @Test fun theCurtainClosesAndOpensWithoutTurningBack() {
        val closing = (0..60).map { curtainCloses(it / 60f) }
        assertEquals(closing.sorted(), closing)
        assertEquals(1f, closing.last(), 0f)
        val opening = (0..600).map { curtainOpens(it / 120f) }
        assertEquals(opening.sorted(), opening)
        assertTrue(opening.last() > 0.9995f && opening.last() <= 1f)
        assertTrue("half the way within a quarter of a second: ${curtainOpens(0.25f)}", curtainOpens(0.25f) > 0.5f)
    }

    @Test fun theCurtainWaitsForAQuickFrameButNotForEver() {
        assertTrue(!curtainMayOpen(1, 0.008f))
        assertTrue(!curtainMayOpen(5, 0.05f))
        assertTrue(curtainMayOpen(5, 0.008f))
        assertTrue(curtainMayOpen(12, 0.05f))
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
}
