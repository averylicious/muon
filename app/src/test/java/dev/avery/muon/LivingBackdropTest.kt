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
import kotlin.math.exp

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

    @Test fun playingRampsUpSmoothlyToFull() {
        var e = 0f
        var previous = 0f
        repeat(60) {
            e = stepBackdropEnergy(e, playing = true, frame, 2.8f)
            assertTrue(e >= previous)
            previous = e
        }
        assertTrue("a second in, still easing rather than snapping", e in 0.3f..0.99f)
        assertEquals(1f, settle(e, playing = true, 10f, 2.8f), 0f)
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
        assertEquals("about 5.2 times cruise on a full kick", 5.22f, BACKDROP_SPEED_CRUISE + BACKDROP_SPEED_SURGE, 1e-6f)
        assertEquals(surged, advanceBackdropPhase(1f, 1f, frame, beatSpeed = 1f, speedReactive = true), 1e-6f)
        assertEquals(surged, advanceBackdropPhase(1f, 1f, frame, beatSpeed = 7f, speedReactive = true), 1e-6f)
        assertEquals(cruise, advanceBackdropPhase(1f, 1f, frame, beatSpeed = -3f, speedReactive = true), 1e-6f)
        assertEquals(3f, advanceBackdropPhase(3f, 0f, frame, beatSpeed = 1f, speedReactive = true), 0f)
    }

    @Test fun theFlywheelSnapsUpOnAKickAndCoastsToTheNext() {
        var speed = stepBackdropBeatSpeed(0f, pulse = 1f, energy = 1f, dtSec = frame)
        assertEquals(1f - exp(-frame / BACKDROP_SPEED_RISE_SEC), speed, 1e-5f)
        assertTrue("one frame into a kick: $speed", speed > 0.7f)
        speed = stepBackdropBeatSpeed(speed, pulse = 1f, energy = 1f, dtSec = frame)
        assertTrue("two frames in: $speed", speed > 0.9f)
        assertEquals(exp(-frame / BACKDROP_SPEED_COAST_SEC), stepBackdropBeatSpeed(1f, 0f, 1f, frame), 1e-5f)
        // 128 BPM: still coasting halfway to the next kick, nearly back to cruise as it lands.
        speed = 1f
        repeat(14) { speed = stepBackdropBeatSpeed(speed, pulse = 0f, energy = 1f, dtSec = frame) }
        assertTrue("half a beat on: $speed", speed in 0.3f..0.6f)
        repeat(14) { speed = stepBackdropBeatSpeed(speed, pulse = 0f, energy = 1f, dtSec = frame) }
        assertTrue("a beat on: $speed", speed < 0.25f)
        assertEquals(0f, stepBackdropBeatSpeed(0f, pulse = 1f, energy = 0f, dtSec = frame), 0f)
    }

    @Test fun theBeatFadesWithTheEnergy() {
        var beat = 0f
        repeat(30) { beat = smoothBackdropBeat(beat, pulse = 1f, energy = 1f, dtSec = frame) }
        assertTrue("half a second of hits: $beat", beat > 0.95f)
        repeat(60) { beat = smoothBackdropBeat(beat, pulse = 1f, energy = 0f, dtSec = frame) }
        assertTrue("paused: $beat", beat < 0.01f)
        assertEquals(0f, smoothBackdropBeat(0f, pulse = 1f, energy = 0f, dtSec = frame), 0f)
    }

    @Test fun aKickRisesAtOnceAndFallsBeforeTheNext() {
        val rise = smoothBackdropBeat(0f, pulse = 1f, energy = 1f, dtSec = frame)
        assertTrue("one frame into a kick: $rise", rise > 0.85f)
        val fall = smoothBackdropBeat(1f, pulse = 0f, energy = 1f, dtSec = frame)
        assertTrue("one frame after the pulse drops: $fall", fall in 0.6f..0.8f)
        assertEquals(exp(-frame / BACKDROP_BEAT_FALL_SEC), fall, 1e-5f)
        assertEquals(1f - exp(-frame / BACKDROP_BEAT_RISE_SEC), rise, 1e-5f)
        var beat = 1f
        // 160 BPM puts the next kick 375 ms on.
        repeat(22) { beat = smoothBackdropBeat(beat, pulse = 0f, energy = 1f, dtSec = frame) }
        assertTrue("by the next kick: $beat", beat < 0.01f)
    }

    @Test fun pauseFadeKeepsDimsOrHidesTheLines() {
        for (energy in listOf(0f, 0.5f, 1f)) assertEquals(1f, pauseVisibilityAlpha(energy, BackdropPauseFade.Keep), 0f)
        assertEquals(1f, pauseVisibilityAlpha(1f, BackdropPauseFade.Dim), 1e-6f)
        assertEquals(0.625f, pauseVisibilityAlpha(0.5f, BackdropPauseFade.Dim), 1e-6f)
        assertEquals(0.25f, pauseVisibilityAlpha(0f, BackdropPauseFade.Dim), 1e-6f)
        assertEquals(1f, pauseVisibilityAlpha(1f, BackdropPauseFade.Hide), 0f)
        assertEquals(0.5f, pauseVisibilityAlpha(0.5f, BackdropPauseFade.Hide), 0f)
        assertEquals(0f, pauseVisibilityAlpha(0f, BackdropPauseFade.Hide), 0f)
        assertEquals(1f, pauseVisibilityAlpha(3f, BackdropPauseFade.Dim), 1e-6f)
        assertEquals(0f, pauseVisibilityAlpha(-1f, BackdropPauseFade.Hide), 0f)
    }

    @Test fun pauseBlurIsNoneWhilePlayingAndSoftAtRest() {
        assertEquals(0f, pauseBlurDp(1f, enabled = true), 0f)
        assertEquals(4f, pauseBlurDp(0.5f, enabled = true), 1e-6f)
        assertEquals(8f, pauseBlurDp(0f, enabled = true), 0f)
        assertEquals(8f, pauseBlurDp(-2f, enabled = true), 0f)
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
