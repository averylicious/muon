package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SoftEdgesTest {
    @Test fun fullViewportUsesEightPercentBlurStripsAndPreservesEdgeFadePosition() {
        val g = softEdgeGeometry(heightPx = 1600f, edgePx = 66f, blur = true, top = true)
        assertEquals(128, g.topBand)
        assertEquals(128, g.bottomBand)
        assertEquals(66f / 128f, g.topEdgeFraction, 1e-5f)
        assertEquals(66f / 128f, g.bottomEdgeFraction, 1e-5f)
        assertEquals(1f, g.blurFraction, 1e-5f)
    }

    @Test fun shortViewportKeepsFadeWidthAndScalesBlurStopWithinStrip() {
        val g = softEdgeGeometry(heightPx = 200f, edgePx = 66f, blur = true, top = true)
        assertEquals(66, g.topBand)
        assertEquals(66, g.bottomBand)
        assertEquals(1f, g.topEdgeFraction, 1e-5f)
        assertEquals(16f / 66f, g.blurFraction, 1e-5f)
    }

    @Test fun unblurredOrBottomOnlySkipsUnneededWork() {
        val noBlur = softEdgeGeometry(heightPx = 1600f, edgePx = 66f, blur = false, top = true)
        assertEquals(66, noBlur.topBand)
        assertEquals(66, noBlur.bottomBand)
        assertEquals(1f, noBlur.topEdgeFraction, 1e-5f)
        assertEquals(0f, noBlur.blurFraction, 1e-5f)

        val bottomOnly = softEdgeGeometry(heightPx = 1600f, edgePx = 66f, blur = true, top = false)
        assertEquals(0, bottomOnly.topBand)
        assertEquals(66, bottomOnly.bottomBand)
        assertEquals(0f, bottomOnly.topEdgeFraction, 1e-5f)
        assertEquals(1f, bottomOnly.bottomEdgeFraction, 1e-5f)
        assertEquals(0f, bottomOnly.blurFraction, 1e-5f)
    }

    @Test fun tinyOrEmptyViewportProducesNoStrips() {
        assertEquals(SoftEdgeGeometry(0, 0, 0f, 0f, 0f), softEdgeGeometry(0f, 66f, blur = true, top = true))
        assertEquals(SoftEdgeGeometry(0, 0, 0f, 0f, 0f), softEdgeGeometry(1f, 66f, blur = true, top = true))
        val tight = softEdgeGeometry(heightPx = 80f, edgePx = 66f, blur = true, top = true)
        assertEquals(40, tight.topBand)
        assertEquals(40, tight.bottomBand)
        assertTrue(tight.blurFraction in 0.15f..0.17f)
    }

    @Test fun blurBleedCoversThreeSigmaAndStaysZeroWhenUnblurred() {
        assertEquals(0, blurBleedPx(0f))
        assertEquals(0, blurBleedPx(-2f))
        assertEquals(7, blurBleedPx(2.2f))
        assertEquals(66, blurBleedPx(22f))
    }
}
