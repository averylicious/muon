package dev.avery.muon

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FrostedGlassTest {
    @Test fun onlyFrostedBarsBlurInPortrait() {
        assertTrue(frostedGlassOn(BarSurface.Frosted, sideways = false))
        assertTrue(frostedGlassOn(BarSurface.Liquid, sideways = false))
        assertFalse(frostedGlassOn(BarSurface.Tinted, sideways = false))
        assertFalse(frostedGlassOn(BarSurface.Solid, sideways = false))
    }

    @Test fun frostedAndTintedBarsShowTheContentUnderThem() {
        assertTrue(barsSeeThrough(BarSurface.Frosted, sideways = false))
        assertTrue(barsSeeThrough(BarSurface.Tinted, sideways = false))
        assertFalse(barsSeeThrough(BarSurface.Solid, sideways = false))
    }

    @Test fun nothingIsSeeThroughSideways() {
        for (surface in BarSurface.entries) {
            assertFalse(barsSeeThrough(surface, sideways = true))
            assertFalse(frostedGlassOn(surface, sideways = true))
        }
    }

    @Test fun tintedBarsAreThickerThanFrostedOnesAndSolidOnesOpaque() {
        assertEquals(GLASS_TINT, barTint(BarSurface.Frosted), 0f)
        assertEquals(LiquidGlass.Clear.tint, barTint(BarSurface.Liquid, LiquidGlass.Clear), 0f)
        assertTrue(barTint(BarSurface.Tinted) > barTint(BarSurface.Frosted))
        assertEquals(1f, barTint(BarSurface.Solid), 0f)
    }

    @Test fun aFloatingCapsuleBlursThePageAroundIt() {
        val reads = frostReads(Offset(40f, 1800f), Size(1000f, 150f), IntSize(1080, 2400), reach = 100f)
        assertEquals(Rect(-40f, -100f, 1040f, 250f), reads)
    }

    @Test fun anEdgeToEdgeBarStopsAtThePagesEdges() {
        val reads = frostReads(Offset(0f, 2200f), Size(1080f, 200f), IntSize(1080, 2400), reach = 100f)
        assertEquals(Rect(0f, -100f, 1080f, 200f), reads)
    }
}
