package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Test

class BarsEditorTest {
    private val draft = BarsDraft(BarSurface.Liquid, NavBarStyle.Floating, 0.9f, 60, BarLook(), LiquidGlass.Clear, tuckIn = false, systemFloating = true, systemEdge = false)

    @Test fun everyDialReadsBackWhatItSets() {
        for (dial in BarDial.entries) for (value in listOf(dial.min, (dial.min + dial.max) / 2f, dial.max))
            assertEquals(dial.name, value, dial.of(dial.set(draft, value)), dial.step / 2f + 0.001f)
    }

    @Test fun aDialStopsAtItsEnds() {
        for (dial in BarDial.entries) {
            assertEquals(dial.name, dial.min, dial.of(dial.set(draft, -500f)), 0.001f)
            assertEquals(dial.name, dial.max, dial.of(dial.set(draft, 500f)), 0.001f)
        }
    }

    @Test fun aDialChangesNothingElse() {
        assertEquals(draft.copy(look = draft.look.copy(gapDp = 12)), BarDial.Gap.set(draft, 12f))
        assertEquals(draft.copy(tabHeight = 50), BarDial.Height.set(draft, 50f))
    }

    @Test fun theWidthHandleStaysUnderTheFinger() {
        val room = 340f
        val moved = BarDial.Width.set(draft, BarDial.Width.of(draft) + BarDial.Width.dragged(-17f, 0f, room))
        // The bar is centred, so its end moves by half of what its width loses.
        assertEquals(-17f, (moved.width - draft.width) * room / 2f, room * 0.005f)
    }

    @Test fun pullingUpMakesRoom() {
        for (dial in listOf(BarDial.Height, BarDial.Edge, BarDial.Gap)) assertEquals(dial.name, 6f, dial.dragged(0f, -6f, 340f), 0f)
    }

    @Test fun systemBlurIsKeptForEachStyle() {
        val docked = draft.copy(style = NavBarStyle.EdgeToEdge).withSystem(true)
        assertEquals(true, docked.system)
        assertEquals(draft.systemFloating, docked.systemFloating)
    }
}
