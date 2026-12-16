package dev.avery.muon

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.abs

class LivingBackdropTest {
    private val frame = 1f / 60f

    private fun settle(energy: Float, playing: Boolean, seconds: Float, taper: Float): Float {
        var e = energy
        repeat((seconds / frame).toInt()) { e = stepBackdropEnergy(e, playing, frame, taper) }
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

    @Test fun pausingComesToRestAroundTheTaper() {
        val taper = 2.8f
        assertTrue(settle(1f, playing = false, taper / 2f, taper) > 0.01f)
        assertTrue(settle(1f, playing = false, taper * 0.85f, taper) > 0f)
        assertEquals(0f, settle(1f, playing = false, taper, taper), 0f)
    }

    @Test fun aLongerTaperCoastsLonger() {
        assertTrue(settle(1f, playing = false, 1f, taper = 4f) > settle(1f, playing = false, 1f, taper = 1f))
    }

    @Test fun playingRampsUpBrisklyAndSmoothlyRegardlessOfPauseTaper() {
        var e = 0f
        var previous = 0f
        repeat(21) { // ~0.35 s at 60 Hz
            e = stepBackdropEnergy(e, playing = true, frame, taperSec = 8f, playRiseSec = 0.35f)
            assertTrue(e >= previous)
            previous = e
        }
        assertTrue("0.35 s in, nearly clear even with an 8 s pause taper: $e", e in 0.92f..0.99f)
        assertEquals("ramp-up does not depend on pause taper",
            stepBackdropEnergy(0f, playing = true, frame, 1f),
            stepBackdropEnergy(0f, playing = true, frame, 8f), 0f)
        assertTrue("shorter play ramp clears faster",
            stepBackdropEnergy(0f, playing = true, frame, 4f, playRiseSec = 0.25f) >
                stepBackdropEnergy(0f, playing = true, frame, 4f, playRiseSec = 1.5f))
        assertEquals(1f, settle(e, playing = true, 2f, 8f), 0f)
    }

    @Test fun aResumeJumpCountsAsOneShortFrame() {
        val jumped = stepBackdropEnergy(1f, playing = false, 30f, 2.8f)
        assertEquals(stepBackdropEnergy(1f, playing = false, 0.1f, 2.8f), jumped, 0f)
        assertEquals(1f + 0.1f * 0.5f, advanceBackdropPhase(1f, 0.5f, 30f), 1e-6f)
        assertEquals(1f, advanceBackdropPhase(1f, 1f, -5f), 0f)
        assertEquals(0.4f, stepBackdropEnergy(0.4f, playing = false, -1f, 2.8f), 0f)
    }

    @Test fun phaseStandsStillAtRest() {
        assertEquals(3f, advanceBackdropPhase(3f, 0f, frame), 0f)
    }

    @Test fun withoutBeatSpeedThePhaseKeepsAConstantPace() {
        for (beatSpeed in listOf(0f, 0.5f, 1f)) assertEquals(1f + frame,
            advanceBackdropPhase(1f, 1f, frame, beatSpeed, speedReactive = false), 1e-6f)
    }

    @Test fun beatSpeedCruisesSlowlyAndSurgesOnKicksButNeverReverses() {
        val cruise = 1f + frame * BACKDROP_SPEED_CRUISE
        assertEquals(cruise, advanceBackdropPhase(1f, 1f, frame, beatSpeed = 0f, speedReactive = true), 1e-6f)
        val surged = 1f + frame * (BACKDROP_SPEED_CRUISE + BACKDROP_SPEED_SURGE)
        assertEquals("strong forward wave push on a full kick", 14.3f, BACKDROP_SPEED_CRUISE + BACKDROP_SPEED_SURGE, 1e-5f)
        assertEquals(surged, advanceBackdropPhase(1f, 1f, frame, beatSpeed = 1f, speedReactive = true), 1e-6f)
        assertEquals(surged, advanceBackdropPhase(1f, 1f, frame, beatSpeed = 7f, speedReactive = true), 1e-6f)
        assertEquals(cruise, advanceBackdropPhase(1f, 1f, frame, beatSpeed = -3f, speedReactive = true), 1e-6f)
        assertEquals(3f, advanceBackdropPhase(3f, 0f, frame, beatSpeed = 1f, speedReactive = true), 0f)
    }

    @Test fun beatEnvelopeClimbsSmoothlyDecaysWithoutJitterAndRetriggersOnNextKick() {
        val env = BeatEnvelope()
        assertEquals(0f, env.step(pulse = 0.2f, energy = 1f, dtSec = frame), 0f)
        // A real beat starts a smooth 55 ms ease-out climb rather than a 1-frame snap.
        val first = env.step(pulse = 0.95f, energy = 1f, dtSec = frame)
        assertTrue("first frame eases in rather than snapping: $first", first in 0.35f..0.80f)
        var level = first
        repeat(3) { level = env.step(pulse = 0.1f, energy = 1f, dtSec = frame) }
        assertEquals("reaches peak after attack", 0.95f, level, 0.02f)
        // In-cooldown spikes and sub-threshold ripples during decay never make the envelope jitter upward.
        var previous = level
        repeat(3) {
            val next = env.step(pulse = if (it % 2 == 0) 0.55f else 0.1f, energy = 1f, dtSec = frame)
            assertTrue("smooth monotonic decay inside cooldown: $next < $previous", next < previous)
            previous = next
        }
        repeat(4) {
            val next = env.step(pulse = if (it % 2 == 0) 0.35f else 0.05f, energy = 1f, dtSec = frame)
            assertTrue("smooth monotonic decay on sub-threshold ripples: $next < $previous", next < previous)
            previous = next
        }
        // Once past cooldown and a valley, the next real kick immediately catches it and climbs smoothly back up.
        val caught = env.step(pulse = 1f, energy = 1f, dtSec = frame)
        assertTrue("re-triggered immediately: $caught > $previous", caught > previous)
        assertEquals(0f, env.step(pulse = 1f, energy = 0f, dtSec = frame), 0f)
    }

    @Test fun pauseFadeKeepsDimsOrHidesTheLines() {
        for (energy in listOf(0f, 0.5f, 1f)) assertEquals(1f, pauseVisibilityAlpha(energy, BackdropPauseFade.Keep), 0f)
        assertEquals(1f, pauseVisibilityAlpha(1f, BackdropPauseFade.Dim), 1e-6f)
        assertEquals(0.675f, pauseVisibilityAlpha(0.5f, BackdropPauseFade.Dim), 1e-6f)
        assertEquals(0.35f, pauseVisibilityAlpha(0f, BackdropPauseFade.Dim), 1e-6f)
        assertEquals(1f, pauseVisibilityAlpha(1f, BackdropPauseFade.Hide), 0f)
        assertEquals(0.5f, pauseVisibilityAlpha(0.5f, BackdropPauseFade.Hide), 0f)
        assertEquals(0f, pauseVisibilityAlpha(0f, BackdropPauseFade.Hide), 0f)
        assertEquals(1f, pauseVisibilityAlpha(3f, BackdropPauseFade.Dim), 1e-6f)
        assertEquals(0f, pauseVisibilityAlpha(-1f, BackdropPauseFade.Hide), 0f)
    }

    @Test fun pauseBlurIsNoneWhilePlayingAndSoftAtRest() {
        assertEquals(0f, pauseBlurDp(1f, enabled = true), 0f)
        assertEquals(1.5f, pauseBlurDp(0.5f, enabled = true), 1e-6f)
        assertEquals(3f, pauseBlurDp(0f, enabled = true), 0f)
        assertEquals(3f, pauseBlurDp(-2f, enabled = true), 0f)
        assertEquals(4f, pauseBlurDp(0.5f, enabled = true, maxDp = 8f), 1e-6f)
        assertEquals(8f, pauseBlurDp(0f, enabled = true, maxDp = 8f), 0f)
        for (energy in listOf(0f, 0.5f, 1f)) assertEquals(0f, pauseBlurDp(energy, enabled = false), 0f)
    }

    @Test fun aKickLiftsWhisperContoursWithoutRunningAway() {
        assertEquals(0.03f, beatContourOpacity(0.03f, 0f), 0f)
        assertEquals("3% reaches nearly 10% on a full hit", 0.096f, beatContourOpacity(0.03f, 1f), 1e-6f)
        assertEquals(0.12f + 0.07f, beatContourOpacity(0.12f, 1f), 1e-6f)
        assertEquals(beatContourOpacity(BACKDROP_OPACITY_MAX, 1f), beatContourOpacity(BACKDROP_OPACITY_MAX, 5f), 0f)
        assertEquals(BACKDROP_OPACITY_MAX + 0.07f, beatContourOpacity(BACKDROP_OPACITY_MAX, 1f), 1e-6f)
        assertEquals(0.08f, beatContourOpacity(0.08f, -2f), 0f)
    }

    @Test fun shapeLinesGoFromAWhisperToSolid() {
        for (wash in listOf(false, true)) {
            assertTrue(shapeLineAlpha(0.03f, wash, 0f, 0f) < 0.25f)
            assertTrue(shapeLineAlpha(BACKDROP_OPACITY_DEFAULT, wash, 0f, 0f) in 0.4f..0.6f)
            assertEquals(1f, shapeLineAlpha(0.2f, wash, 0f, 0f), 0f)
            assertTrue(shapeLineAlpha(0.03f, wash, 1f, 0f) > shapeLineAlpha(0.03f, wash, 0f, 0f))
            assertTrue(shapeLineAlpha(0.03f, wash, 0f, 1f) > shapeLineAlpha(0.03f, wash, 0f, 0f))
            assertEquals(1f, shapeLineAlpha(BACKDROP_OPACITY_MAX, wash, 1f, 1f), 0f)
        }
        assertTrue(shapeLineAlpha(BACKDROP_OPACITY_DEFAULT, true, 0f, 0f) > shapeLineAlpha(BACKDROP_OPACITY_DEFAULT, false, 0f, 0f))
    }

    @Test fun autoGroundFollowsTheTheme() {
        assertEquals(BackdropGround.CleanTonal, resolveBackdropGround(BackdropGround.Auto, dark = true))
        assertEquals(BackdropGround.VibrantCover, resolveBackdropGround(BackdropGround.Auto, dark = false))
        for (dark in listOf(true, false)) {
            assertEquals(BackdropGround.CleanTonal, resolveBackdropGround(BackdropGround.CleanTonal, dark))
            assertEquals(BackdropGround.VibrantCover, resolveBackdropGround(BackdropGround.VibrantCover, dark))
        }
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

    @Test fun storedTuningIsClampedToTheLabsRanges() {
        assertEquals(BACKDROP_OPACITY_DEFAULT, backdropOpacityFrom(Float.NaN), 0f)
        assertEquals(BACKDROP_OPACITY_MIN, backdropOpacityFrom(0f), 0f)
        assertEquals(BACKDROP_OPACITY_MAX, backdropOpacityFrom(1f), 0f)
        assertEquals(0.12f, backdropOpacityFrom(0.12f), 0f)
        assertEquals(BACKDROP_TAPER_DEFAULT_SEC, backdropTaperFrom(Float.NaN), 0f)
        assertEquals(BACKDROP_TAPER_MIN_SEC, backdropTaperFrom(0.2f), 0f)
        assertEquals(BACKDROP_TAPER_MAX_SEC, backdropTaperFrom(9f), 0f)
        assertEquals(BACKDROP_PLAY_RISE_DEFAULT_SEC, backdropPlayRiseFrom(Float.NaN), 0f)
        assertEquals(BACKDROP_PLAY_RISE_MIN_SEC, backdropPlayRiseFrom(0.01f), 0f)
        assertEquals(BACKDROP_PLAY_RISE_MAX_SEC, backdropPlayRiseFrom(9f), 0f)
        assertEquals(BACKDROP_PAUSE_BLUR_DEFAULT_DP, backdropPauseBlurDpFrom(Float.NaN), 0f)
        assertEquals(BACKDROP_PAUSE_BLUR_MIN_DP, backdropPauseBlurDpFrom(0f), 0f)
        assertEquals(BACKDROP_PAUSE_BLUR_MAX_DP, backdropPauseBlurDpFrom(20f), 0f)
    }

    @Test fun unknownStoredStylesFallBackToTheLabDefaults() {
        assertEquals(BackdropStyle.Topographic, backdropStyleFrom(null))
        assertEquals(BackdropStyle.Topographic, backdropStyleFrom("Sparkles"))
        assertEquals(BackdropStyle.M3eShapes, backdropStyleFrom("M3eShapes"))
        assertEquals(BackdropGround.Auto, backdropGroundFrom(null))
        assertEquals(BackdropGround.VibrantCover, backdropGroundFrom("VibrantCover"))
        assertEquals(BackdropPauseFade.Dim, backdropPauseFadeFrom(null))
        assertEquals(BackdropPauseFade.Dim, backdropPauseFadeFrom("Hide"))
        assertEquals(BackdropPauseFade.Hide, backdropPauseFadeFrom("hide"))
        assertEquals(BackdropPauseFade.Keep, backdropPauseFadeFrom("keep"))
    }

    @Test fun theVibrantMiniPlayerIsTintedTheOtherIsNot() {
        val colors = darkColorScheme()
        assertEquals(colors.surfaceVariant, miniPlayerTint(colors, vibrant = false))
        assertNotEquals(colors.surfaceVariant, miniPlayerTint(colors, vibrant = true))
    }
}
