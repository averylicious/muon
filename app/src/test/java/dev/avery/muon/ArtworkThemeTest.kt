package dev.avery.muon

import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.lerp
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArtworkThemeTest {
    private fun contrast(a: Color, b: Color): Float {
        val (hi, lo) = listOf(a.luminance(), b.luminance()).sortedDescending()
        return (hi + 0.05f) / (lo + 0.05f)
    }

    @Test fun textKeepsItsContrastWhateverTheCover() {
        for (dark in listOf(false, true)) for (hue in 0 until 360) for (saturation in listOf(0f, 0.1f, 0.3f, 0.6f, 1f)) {
            val base = if (dark) darkColorScheme() else lightColorScheme()
            val s = artworkScheme(base, hsl(hue.toFloat(), saturation, 0.5f), dark, pureBlack = false)
            val where = "hue $hue, saturation $saturation, dark $dark"
            assertTrue(where, contrast(s.onSurface, s.background) >= 7f)
            assertTrue(where, contrast(s.onSurfaceVariant, s.background) >= 4.5f)
            assertTrue(where, contrast(s.onPrimaryContainer, s.primaryContainer) >= 4.5f)
            assertTrue(where, contrast(s.onSecondaryContainer, s.secondaryContainer) >= 4.5f)
            assertTrue(where, contrast(s.onPrimary, s.primary) >= 4.5f)
            assertTrue(where, contrast(s.primary, s.background) >= 4.5f)
        }
    }

    @Test fun pureBlackKeepsItsSurfaces() {
        val base = darkColorScheme(background = Color.Black, surface = Color.Black)
        val s = artworkScheme(base, hsl(200f, 1f, 0.5f), dark = true, pureBlack = true)
        assertEquals(Color.Black, s.background)
        assertTrue(s.primary != base.primary)
    }

    @Test fun hslRoundTrips() {
        val (hue, saturation) = hueAndSaturation(hsl(210f, 0.6f, 0.5f))
        assertEquals(210f, hue, 1.5f)
        assertEquals(0.6f, saturation, 0.02f)
    }

    @Test fun theVividHueLeads() {
        val grey = 0xFF808080.toInt()
        val red = hsl(0f, 0.9f, 0.5f)
        // Mostly grey, with a red accent: red is the seed.
        val (hue, saturation) = hueAndSaturation(coverSeed((List(80) { grey } + List(20) { red }).toIntArray())!!)
        assertEquals(0f, minOf(hue, 360f - hue), 2f)
        assertTrue(saturation > 0.8f)
    }

    @Test fun aGreyCoverGivesAGreySeed() {
        val (_, saturation) = hueAndSaturation(coverSeed((List(50) { 0xFF404040.toInt() } + List(50) { 0xFFB0B0B0.toInt() }).toIntArray())!!)
        assertEquals(0f, saturation, 0.01f)
        assertNull(coverSeed(IntArray(0)))
    }

    @Test fun gridSampleTakesEveryStepthPixelOfEveryStepthRow() {
        // 5 by 3, each pixel its own index.
        val pixels = IntArray(15) { it }
        assertArrayEquals(intArrayOf(0, 2, 4, 10, 12, 14), gridSample(pixels, width = 5, height = 3, step = 2))
        assertArrayEquals(pixels, gridSample(pixels, width = 5, height = 3, step = 1))
    }

    private fun assertClose(where: String, expected: Color, actual: Color) {
        assertEquals("$where red", expected.red, actual.red, 1f / 255)
        assertEquals("$where green", expected.green, actual.green, 1f / 255)
        assertEquals("$where blue", expected.blue, actual.blue, 1f / 255)
        assertEquals("$where alpha", expected.alpha, actual.alpha, 1f / 255)
    }

    private val light = lightColorScheme()
    private val tinted = artworkScheme(darkColorScheme(), hsl(200f, 0.8f, 0.5f), dark = true, pureBlack = false)

    @Test fun lerpColorSchemeEndsAtEachScheme() {
        val start = lerpColorScheme(light, tinted, 0f)
        val end = lerpColorScheme(light, tinted, 1f)
        assertClose("start primary", light.primary, start.primary)
        assertClose("start background", light.background, start.background)
        assertClose("start outlineVariant", light.outlineVariant, start.outlineVariant)
        assertClose("end primary", tinted.primary, end.primary)
        assertClose("end background", tinted.background, end.background)
        assertClose("end outlineVariant", tinted.outlineVariant, end.outlineVariant)
    }

    @Test fun lerpColorSchemeMovesEveryTintedRoleTogether() {
        val half = lerpColorScheme(light, tinted, 0.5f)
        assertClose("primary", lerp(light.primary, tinted.primary, 0.5f), half.primary)
        assertClose("onSecondaryContainer", lerp(light.onSecondaryContainer, tinted.onSecondaryContainer, 0.5f), half.onSecondaryContainer)
        assertClose("surfaceContainerHighest", lerp(light.surfaceContainerHighest, tinted.surfaceContainerHighest, 0.5f),
            half.surfaceContainerHighest)
        assertClose("outline", lerp(light.outline, tinted.outline, 0.5f), half.outline)
    }

    @Test fun lerpColorSchemeTakesTheOtherRolesFromRest() {
        val rest = darkColorScheme(error = Color.Magenta, tertiary = Color.Cyan)
        val half = lerpColorScheme(light, tinted, 0.5f, rest = rest)
        assertEquals(Color.Magenta, half.error)
        assertEquals(Color.Cyan, half.tertiary)
    }

    @Test fun sameAnimatedRolesComparesColoursNotInstances() {
        val seed = hsl(30f, 0.7f, 0.5f)
        val base = darkColorScheme()
        assertTrue(sameAnimatedRoles(artworkScheme(base, seed, dark = true, pureBlack = false),
            artworkScheme(base, seed, dark = true, pureBlack = false)))
        assertFalse(sameAnimatedRoles(base, artworkScheme(base, seed, dark = true, pureBlack = false)))
    }
}
