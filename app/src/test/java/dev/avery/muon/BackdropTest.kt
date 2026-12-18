package dev.avery.muon

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackdropTest {
    @Test fun frostedIsGlassOnlyWithTheBackdrop() {
        assertEquals(GlassLook.Glass, glassLook(BarSurface.Frosted, backdrop = true))
        assertEquals(GlassLook.Solid, glassLook(BarSurface.Frosted, backdrop = false))
    }

    @Test fun tintedAndSolidIgnoreTheBackdrop() {
        for (backdrop in listOf(true, false)) {
            assertEquals(GlassLook.Tinted, glassLook(BarSurface.Tinted, backdrop))
            assertEquals(GlassLook.Solid, glassLook(BarSurface.Solid, backdrop))
        }
    }

    @Test fun nothingToUniteIsNull() {
        assertNull(unionOf(emptyList()))
        assertNull(unionOf(listOf(Rect(10f, 10f, 10f, 40f), Rect(0f, 5f, 30f, 5f))))
    }

    @Test fun oneRectIsItsOwnUnion() {
        assertEquals(Rect(4f, 8f, 100f, 60f), unionOf(listOf(Rect(4f, 8f, 100f, 60f))))
    }

    @Test fun stackedCapsulesSpanBothAndTheGap() {
        assertEquals(Rect(0f, 0f, 900f, 380f), unionOf(listOf(Rect(0f, 0f, 900f, 170f), Rect(0f, 190f, 900f, 380f))))
    }

    @Test fun sideBySideCapsulesSpanBoth() {
        assertEquals(Rect(0f, 20f, 920f, 190f), unionOf(listOf(Rect(170f, 20f, 920f, 190f), Rect(0f, 25f, 150f, 175f))))
    }

    @Test fun overlappingRectsUniteToTheirOuterEdges() {
        assertEquals(Rect(-10f, 0f, 200f, 150f), unionOf(listOf(Rect(0f, 0f, 200f, 100f), Rect(-10f, 50f, 120f, 150f))))
    }

    @Test fun emptyRectsAreIgnored() {
        assertEquals(Rect(0f, 0f, 50f, 50f), unionOf(listOf(Rect(0f, 0f, 50f, 50f), Rect(500f, 500f, 500f, 900f), Rect(-90f, -90f, 0f, -90f))))
    }

    @Test fun theSearchFadeStartsOpaqueAndEndsTransparent() {
        val (colors, positions) = searchFadeStops(0.7f)
        assertEquals(colors.size, positions.size)
        assertEquals(255, colors.first() ushr 24)
        assertEquals(0, colors.last() ushr 24)
        assertEquals(0f, positions.first(), 0f)
        assertEquals(1f, positions.last(), 0f)
    }

    @Test fun theSearchFadeHoldsFullAlphaThroughTheHold() {
        val (colors, positions) = searchFadeStops(0.7f)
        positions.indices.filter { positions[it] <= 0.7f }.forEach { assertEquals(255, colors[it] ushr 24) }
        assertTrue(positions.any { it == 0.7f })
    }

    @Test fun theSearchFadeOnlyFadesDownwards() {
        val (colors, positions) = searchFadeStops(0.65f)
        for (i in 1 until colors.size) {
            assertTrue(positions[i] > positions[i - 1])
            assertTrue((colors[i] ushr 24) <= (colors[i - 1] ushr 24))
        }
        assertTrue(positions.all { it in 0f..1f })
    }

    @Test fun theSearchFadeIsBlack() {
        searchFadeStops(0.7f).first.forEach { assertEquals(0, it and 0xFFFFFF) }
    }
}
