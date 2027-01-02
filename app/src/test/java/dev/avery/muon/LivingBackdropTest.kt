package dev.avery.muon

import androidx.compose.material3.ExperimentalMaterial3ExpressiveApi
import androidx.compose.material3.MaterialShapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.graphics.shapes.Cubic
import androidx.graphics.shapes.Morph
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.roundToInt

class LivingBackdropTest {
    private val frame = 1f / 60f

    private fun settle(energy: Float, playing: Boolean, seconds: Float): Float {
        var e = energy
        repeat((seconds / frame).roundToInt()) { e = stepBackdropEnergy(e, playing, frame) }
        return e
    }

    private fun lightness(argb: Int): Float {
        val r = argb shr 16 and 0xFF
        val g = argb shr 8 and 0xFF
        val b = argb and 0xFF
        return (maxOf(r, g, b) + minOf(r, g, b)) / 510f
    }

    private fun hueDistance(a: Float, b: Float): Float = abs(((a - b + 540f) % 360f) - 180f)

    private fun over(top: Int, bottom: Color, alpha: Float): Int {
        val under = bottom.toArgb()
        fun channel(shift: Int) = ((top shr shift and 0xFF) * (1f - alpha) + (under shr shift and 0xFF) * alpha).toInt()
        return (0xFF shl 24) or (channel(16) shl 16) or (channel(8) shl 8) or channel(0)
    }

    private fun contrast(a: Int, b: Int): Float {
        val (hi, lo) = listOf(relativeLuminance(a), relativeLuminance(b)).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }

    @Test fun aPauseSpreadsOverTheWholeTaperAndStartsAndLandsGently() {
        assertEquals(0.5f, settle(1f, playing = false, BACKDROP_TAPER_SEC / 2f), 0.03f)
        assertTrue(settle(1f, playing = false, BACKDROP_TAPER_SEC * 0.85f) > 0f)
        assertEquals(0f, settle(1f, playing = false, BACKDROP_TAPER_SEC), 0f)
        val firstFrame = 1f - stepBackdropEnergy(1f, playing = false, frame)
        var e = 1f
        var steepest = 0f
        repeat((BACKDROP_TAPER_SEC / frame).toInt()) {
            val next = stepBackdropEnergy(e, playing = false, frame)
            steepest = maxOf(steepest, e - next)
            e = next
        }
        assertTrue("first frame barely moves: $firstFrame vs $steepest", firstFrame < steepest / 20f)
        assertTrue("never drops faster than a straight line by more than pi/2: $steepest", steepest <= frame / BACKDROP_TAPER_SEC * 1.6f)
    }

    @Test fun resumingMidTaperContinuesFromTheSameEnergy() {
        val half = settle(1f, playing = false, BACKDROP_TAPER_SEC / 2f)
        val resumed = stepBackdropEnergy(half, playing = true, frame)
        assertTrue("resume rises from where the pause was: $half -> $resumed", resumed > half && resumed - half < 0.2f)
    }

    @Test fun playClearsThePauseQuicklyAndSmoothly() {
        val first = stepBackdropEnergy(0f, playing = true, frame)
        assertTrue("the first frame eases in: $first", first > 0f && first < 0.04f)
        assertEquals(1f, settle(0f, playing = true, BACKDROP_PLAY_RISE_SEC + frame), 0f)
    }

    @Test fun aResumeJumpCountsAsOneShortFrame() {
        val jumped = stepBackdropEnergy(1f, playing = false, 30f)
        assertEquals(stepBackdropEnergy(1f, playing = false, 0.1f), jumped, 0f)
        assertEquals(1.0 + 0.1 * 0.5, advanceBackdropPhase(1.0, 0.5f, 30f), 1e-6)
        assertEquals(1.0, advanceBackdropPhase(1.0, 1f, -5f), 0.0)
        assertEquals(0.4f, stepBackdropEnergy(0.4f, playing = false, -1f), 0f)
    }

    @Test fun phaseStandsStillAtRestAndKeepsPrecisionAfterHours() {
        assertEquals(3.0, advanceBackdropPhase(3.0, 0f, frame), 0.0)
        val hoursIn = 100_000.0
        val stepped = advanceBackdropPhase(hoursIn, 1f, frame, BACKDROP_SPEED_CRUISE)
        assertEquals(frame * BACKDROP_SPEED_CRUISE.toDouble(), stepped - hoursIn, 1e-9)
    }

    @Test fun beatPaceTracksMacroIntensityTempoActivityAndSlewLimit() {
        assertEquals(BACKDROP_SPEED_CRUISE, targetBackdropPace(0f, 0f, activity = 0f), 1e-6f)
        val slowLoud = targetBackdropPace(1f, 0f, activity = 0f)
        val fastLoud = targetBackdropPace(1f, 0f, activity = 1f)
        assertTrue("slow loud ballad stays calmer than fast drop: $slowLoud < $fastLoud", slowLoud < fastLoud - 1f)
        val peak = targetBackdropPace(1f, 1f, activity = 1f)
        assertEquals(peak, targetBackdropPace(5f, 5f, activity = 5f), 1e-5f)
        assertEquals(BACKDROP_SPEED_CRUISE, targetBackdropPace(-2f, -3f, activity = -1f), 1e-6f)
        val slewed = stepBackdropPace(BACKDROP_SPEED_CRUISE, peak, frame)
        assertEquals(BACKDROP_SPEED_CRUISE + BACKDROP_PACE_SLEW_PER_SEC * frame, slewed, 1e-5f)
    }

    @Test fun beatEnvelopeStaysProportionalRisesSmoothlyAndDecaysCleanly() {
        val env = BeatEnvelope()
        assertEquals(0f, env.step(pulse = 0f, energy = 1f, dtSec = frame), 0f)
        // Soft ghost note stays proportionally soft (no binary 0.8 jump).
        var soft = 0f
        repeat(8) { soft = env.step(pulse = 0.35f, energy = 1f, dtSec = frame) }
        assertTrue("ghost note stays proportional: $soft", soft in 0.30f..0.36f)
        // A strong kick starts from zero speed: one 120 Hz frame moves it only a little.
        val first = BeatEnvelope().step(pulse = 0.95f, energy = 1f, dtSec = 1f / 120f)
        assertTrue("first 120 Hz frame eases in: $first", first < 0.1f)
        var peak = 0f
        val kick = BeatEnvelope()
        repeat(8) { peak = kick.step(pulse = 0.95f, energy = 1f, dtSec = frame) }
        assertTrue("climbs to full hit within ~130 ms: $peak", peak > 0.90f)
        // Decays monotonically back near rest within ~500 ms so the next beat breathes.
        var previous = peak
        repeat(30) {
            val next = kick.step(pulse = 0f, energy = 1f, dtSec = frame)
            assertTrue("smooth monotonic decay: $next < $previous", next < previous)
            previous = next
        }
        assertTrue("mostly settled after half a second: $previous", previous < 0.08f)
        assertEquals(0f, env.step(pulse = 1f, energy = 0f, dtSec = frame), 0f)
    }

    @Test fun songLevelsGlideInsteadOfJumping() {
        val step = glideBackdropLevel(0.8f, 0f, 1f / 120f)
        assertTrue("one frame moves a level only a little: $step", step > 0.77f)
        var level = 0.8f
        repeat(60) { level = glideBackdropLevel(level, 0f, frame) }
        assertTrue("settles within a second: $level", level < 0.04f)
        assertEquals(0.5f, glideBackdropLevel(0.5f, 0.9f, -1f), 0f)
    }

    @Test fun aPauseDimsAndSoftensTheLines() {
        assertEquals(1f, pauseVisibilityAlpha(1f), 1e-6f)
        assertEquals(0.675f, pauseVisibilityAlpha(0.5f), 1e-6f)
        assertEquals(0.35f, pauseVisibilityAlpha(0f), 1e-6f)
        assertEquals(1f, pauseVisibilityAlpha(3f), 1e-6f)
        assertEquals(0f, pauseBlurDp(1f), 0f)
        assertEquals(3f, pauseBlurDp(0.5f), 1e-6f)
        assertEquals(6f, pauseBlurDp(0f), 0f)
        assertEquals(6f, pauseBlurDp(-2f), 0f)
    }

    @Test fun aKickLiftsWhisperContoursWithoutRunningAway() {
        assertEquals(0.03f, beatContourOpacity(0.03f, 0f, 0f), 0f)
        assertEquals(0.03f + 0.85f * 0.066f, beatContourOpacity(0.03f, 1f, 1f), 1e-6f)
        assertEquals(0.12f + 0.85f * 0.07f, beatContourOpacity(0.12f, 1f, 1f), 1e-6f)
        assertEquals(beatContourOpacity(BACKDROP_OPACITY, 1f, 1f), beatContourOpacity(BACKDROP_OPACITY, 5f, 5f), 0f)
        assertEquals(0.08f, beatContourOpacity(0.08f, -2f, -1f), 0f)
    }

    @Test fun shapeLinesGrowWithOpacityAndKeepHeadroomForBeats() {
        for (wash in listOf(false, true)) {
            val low = shapeLineAlpha(0.03f, wash, 0f, 0f)
            val mid = shapeLineAlpha(0.08f, wash, 0f, 0f)
            val fifteen = shapeLineAlpha(0.15f, wash, 0f, 0f)
            val max = shapeLineAlpha(BACKDROP_OPACITY, wash, 0f, 0f)
            assertTrue("3% stays a whisper: $low", low < 0.25f)
            assertTrue("8% legible: $mid", mid in 0.40f..0.50f)
            assertTrue("15% still well below 1.0: $fifteen", fifteen in 0.60f..0.75f)
            assertTrue("30% visibly deeper than 15% and not hard-clipped: $max", max > fifteen + 0.15f && max < 0.94f)
            assertTrue("beat still visibly lifts even at 30%", shapeLineAlpha(BACKDROP_OPACITY, wash, 1f, 0f) > max + 0.03f)
            assertTrue("bump glow visibly lifts", shapeLineAlpha(0.08f, wash, 0f, 1f) > mid)
        }
        assertTrue(shapeLineAlpha(0.08f, true, 0f, 0f) > shapeLineAlpha(0.08f, false, 0f, 0f))
    }

    @Test fun vividPixelsGetMoreSaturatedAndKeepTheirHue() {
        val pixel = hsl(200f, 0.4f, 0.5f)
        for (dark in listOf(true, false)) {
            val out = vibrantCoverPixels(intArrayOf(pixel), hsl(20f, 0.8f, 0.5f), dark).single()
            val (hue, saturation) = hueAndSaturation(out)
            assertTrue("dark $dark: $saturation", saturation > 0.5f)
            assertTrue("dark $dark: $hue", hueDistance(hue, 200f) < 6f)
        }
    }

    @Test fun greysAndWhitesTakeOnTheCoversHue() {
        val seed = hsl(30f, 0.8f, 0.5f)
        val greys = intArrayOf(0xFFC8C8C8.toInt(), 0xFFFFFFFF.toInt(), 0xFFF4F1EC.toInt())
        for (dark in listOf(true, false)) for (out in vibrantCoverPixels(greys, seed, dark)) {
            val (hue, saturation) = hueAndSaturation(out)
            assertTrue("dark $dark: $saturation", saturation > 0.3f)
            assertTrue("dark $dark: $hue", hueDistance(hue, 30f) < 10f)
        }
    }

    @Test fun aMutedCoverStaysMuted() {
        val out = vibrantCoverPixels(intArrayOf(0xFFC8C8C8.toInt()), 0xFF808080.toInt(), dark = true).single()
        assertTrue(hueAndSaturation(out).second < 0.05f)
    }

    @Test fun lightnessStaysInItsBandClearOfThePrimary() {
        val pixels = IntArray(36 * 5 * 4) { i ->
            hsl((i / 20) * 10f, listOf(0f, 0.3f, 0.6f, 1f)[i % 4], listOf(0f, 0.25f, 0.5f, 0.75f, 1f)[(i / 4) % 5])
        }
        val seed = hsl(140f, 0.7f, 0.5f)
        for (out in vibrantCoverPixels(pixels, seed, dark = true)) {
            assertTrue(lightness(out) <= VIBRANT_DARK_MAX + 0.01f)
            assertTrue(relativeLuminance(out) <= VIBRANT_DARK_LUMINANCE_MAX)
        }
        for (out in vibrantCoverPixels(pixels, seed, dark = false)) {
            assertTrue(lightness(out) >= VIBRANT_LIGHT_MIN - 0.01f)
            assertTrue(relativeLuminance(out) >= VIBRANT_LIGHT_LUMINANCE_MIN)
        }
    }

    /** The point of the bands and the luminance guard: secondary text reads over the wash and its scrim. */
    @Test fun secondaryTextReadsOverTheWashWhateverTheCover() {
        val samples = mutableListOf<Int>()
        for (h in 0 until 360 step 15) for (s in listOf(0f, 0.3f, 0.6f, 1f)) for (l in listOf(0f, 0.25f, 0.5f, 0.75f, 1f))
            samples += hsl(h.toFloat(), s, l)
        val pixels = samples.toIntArray()
        for (dark in listOf(true, false)) for (hue in 0 until 360 step 15) for (seedSaturation in listOf(0.3f, 0.6f, 1f)) {
            val seed = hsl(hue.toFloat(), seedSaturation, 0.5f)
            val scheme = artworkScheme(if (dark) darkColorScheme() else lightColorScheme(), seed, dark, pureBlack = false)
            val text = scheme.onSurfaceVariant.toArgb()
            for (out in vibrantCoverPixels(pixels, seed, dark)) {
                val ground = over(out, scheme.background, vibrantScrimAlpha(dark))
                assertTrue("dark $dark, seed hue $hue", contrast(text, ground) >= 4.5f)
            }
        }
    }

    @Test fun mixHueTakesTheShortWayRound() {
        assertEquals(5f, mixHue(350f, 20f, 0.5f), 1e-3f)
        assertEquals(350f, mixHue(20f, 320f, 0.5f), 1e-3f)
        assertEquals(120f, mixHue(120f, 300f, 0f), 1e-3f)
    }

    @Test fun anUnknownStoredStyleFallsBackToHills() {
        for (stored in listOf(null, "Breathing", "M3eShapes", "BigShape")) assertEquals(BackdropStyle.Hills, backdropStyleFrom(stored))
        assertEquals(BackdropStyle.Topographic, backdropStyleFrom("Topographic"))
    }

    @Test fun topoSimplexGradMatchesFiniteDifferences() {
        val center = FloatArray(3)
        val dxPlus = FloatArray(3)
        val dxMinus = FloatArray(3)
        val dyPlus = FloatArray(3)
        val dyMinus = FloatArray(3)
        val eps = 1e-3f
        for ((x, y) in listOf(0.17f to -0.43f, 2.91f to 1.37f, -4.25f to 5.62f, 11.4f to -8.8f)) {
            evalTopoSimplexGrad(x, y, center)
            evalTopoSimplexGrad(x + eps, y, dxPlus)
            evalTopoSimplexGrad(x - eps, y, dxMinus)
            evalTopoSimplexGrad(x, y + eps, dyPlus)
            evalTopoSimplexGrad(x, y - eps, dyMinus)
            assertEquals("dx at ($x,$y)", (dxPlus[0] - dxMinus[0]) / (2f * eps), center[1], 1e-2f)
            assertEquals("dy at ($x,$y)", (dyPlus[0] - dyMinus[0]) / (2f * eps), center[2], 1e-2f)
        }
    }

    @Test fun topoGridIncrementalShiftsMatchColdRecomputeAndStayInSafeRange() {
        val inc = TopoFieldGrid()
        val times = listOf(0.0f, 0.001f, 0.6f, 1.2f, 2.5f, 12.0f, -3.5f)
        for ((idx, t) in times.withIndex()) {
            inc.update(1080f, 2400f, t)
            val cold = TopoFieldGrid()
            cold.update(1080f, 2400f, t)
            assertEquals(cold.gw, inc.gw)
            assertEquals(cold.gh, inc.gh)
            assertEquals(cold.originCellX, inc.originCellX)
            assertEquals(cold.originCellY, inc.originCellY)
            assertArrayEquals("mismatch at step $idx (t=$t)", cold.shorts, inc.shorts)
            if (idx == 1) assertEquals(0, inc.lastEvaluatedCells)
            for (j in inc.shorts.indices) {
                val v = halfToFloatUnit(inc.shorts[j])
                assertTrue("channel $j out of safe range: $v", v > 0.10f && v < 0.90f)
            }
        }
        inc.update(2400f, 1080f, 12.0f)
        assertTrue(inc.gw > inc.gh)
        assertTrue("uField" in TOPO_SHADER && "fieldHermite" in TOPO_SHADER)
        assertTrue("uField" in HILL_SHADER && "fieldHermite" in HILL_SHADER)
    }

    private fun distPointToSegment(px: Float, py: Float, ax: Float, ay: Float, bx: Float, by: Float): Float {
        val dx = bx - ax
        val dy = by - ay
        val len2 = dx * dx + dy * dy
        if (len2 <= 1e-12f) return hypot(px - ax, py - ay)
        val t = (((px - ax) * dx + (py - ay) * dy) / len2).coerceIn(0f, 1f)
        return hypot(px - (ax + t * dx), py - (ay + t * dy))
    }

    private fun maxOutlineErrorPx(cubics: List<Cubic>, mesh: ShapeContourMesh, sidePx: Float): Float {
        val n = mesh.count
        var maxDist = 0f
        for (c in cubics) {
            for (k in 0 until 16) {
                val t = k / 16f
                val u = 1f - t
                val a = u * u * u
                val b = 3f * u * u * t
                val d = 3f * u * t * t
                val e = t * t * t
                val cx = a * c.anchor0X + b * c.control0X + d * c.control1X + e * c.anchor1X - 0.5f
                val cy = a * c.anchor0Y + b * c.control0Y + d * c.control1Y + e * c.anchor1Y - 0.5f
                var best = Float.MAX_VALUE
                for (i in 0 until n) {
                    val j = if (i + 1 == n) 0 else i + 1
                    val dist = distPointToSegment(cx, cy, mesh.px[i], mesh.py[i], mesh.px[j], mesh.py[j])
                    if (dist < best) best = dist
                }
                if (best > maxDist) maxDist = best
            }
        }
        return maxDist * sidePx
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Test fun shapeContourMeshesStayStarShapedOutwardAndInBounds() {
        val pairs = welcomeMorphs().toList() + Morph(MaterialShapes.Cookie9Sided, MaterialShapes.SoftBurst)
        val mesh = ShapeContourMesh()
        for ((pairIdx, morph) in pairs.withIndex()) {
            for (p in listOf(0f, 0.25f, 0.5f, 0.75f, 1f)) {
                mesh.sample(morph.asCubics(p), 800f)
                assertTrue("pair $pairIdx at $p count=${mesh.count}", mesh.count >= 24)
                // Outward normal at the farthest vertex from the centre must point away from it.
                var farIdx = 0
                var farDist2 = -1f
                for (i in 0 until mesh.count) {
                    val d2 = mesh.px[i] * mesh.px[i] + mesh.py[i] * mesh.py[i]
                    if (d2 > farDist2) { farDist2 = d2; farIdx = i }
                }
                val dot = mesh.px[farIdx] * mesh.nx[farIdx] + mesh.py[farIdx] * mesh.ny[farIdx]
                assertTrue("pair $pairIdx at $p outward dot=$dot", dot > 0f)
                assertTrue(mesh.buildStroke(540f, 1200f, 800f, 25f, 6f, 0x112233, 0.8f))
                val strokeVerts = mesh.vertFloatCount / 2
                assertEquals(mesh.count * 4, strokeVerts)
                assertTrue("API 28 colors buffer padding", mesh.colors.size >= mesh.vertFloatCount)
                for (k in 0 until mesh.indexCount) assertTrue(mesh.indices[k].toInt() in 0 until strokeVerts)
                // Edge vertices keep the same RGB as solid ones with zero alpha.
                assertEquals(0x00112233, mesh.colors[0])
                assertEquals(0xCC112233.toInt(), mesh.colors[1])
                if (mesh.starShaped) {
                    assertTrue(mesh.buildFill(540f, 1200f, 800f, 25f, 0x112233, 0.8f))
                    val fillVerts = mesh.vertFloatCount / 2
                    assertEquals(1 + mesh.count * 2, fillVerts)
                    assertTrue("API 28 colors buffer padding", mesh.colors.size >= mesh.vertFloatCount)
                    for (k in 0 until mesh.indexCount) assertTrue(mesh.indices[k].toInt() in 0 until fillVerts)
                }
            }
        }
    }

    @OptIn(ExperimentalMaterial3ExpressiveApi::class)
    @Test fun shapeContourMeshesStayWithinSubpixelToleranceAtDrawnSize() {
        val bodies = welcomeBodies()
        val morphs = welcomeMorphs()
        val cases = morphs.indices.map { i -> "body $i" to (morphs[i] to 2f * bodies[i].radius * 1080f) } +
            listOf(
                "BigShape portrait" to (Morph(MaterialShapes.Cookie9Sided, MaterialShapes.SoftBurst) to 1080f * 1.3f * 1.03f),
                "BigShape landscape" to (Morph(MaterialShapes.Cookie9Sided, MaterialShapes.SoftBurst) to 2400f * 1.3f * 1.03f),
            )
        val mesh = ShapeContourMesh()
        for ((label, pair) in cases) {
            val (morph, sidePx) = pair
            for (p in listOf(0f, 0.1f, 0.25f, 0.5f, 0.75f, 0.9f, 1f)) {
                val cubics = morph.asCubics(p)
                mesh.sample(cubics, sidePx)
                val errPx = maxOutlineErrorPx(cubics, mesh, sidePx)
                assertTrue("$label at p=$p deviated ${errPx}px (> 0.1px)", errPx <= 0.1f)
                // Every cubic anchor (including real corners) stays on a sampled vertex.
                for (c in cubics) {
                    val ax = c.anchor0X - 0.5f
                    val ay = c.anchor0Y - 0.5f
                    var nearest = Float.MAX_VALUE
                    for (i in 0 until mesh.count) {
                        val d = hypot(mesh.px[i] - ax, mesh.py[i] - ay)
                        if (d < nearest) nearest = d
                    }
                    assertTrue("$label at p=$p missed corner by ${nearest * sidePx}px", nearest * sidePx <= 0.05f)
                }
            }
        }
    }
}
