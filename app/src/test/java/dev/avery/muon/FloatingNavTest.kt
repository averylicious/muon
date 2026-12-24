package dev.avery.muon

import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** A list consuming a negative delta is moving its content up: the user is scrolling down. */
class FloatingNavTest {
    private fun scroll(tuckPx: Float = 120f, untuckPx: Float = 80f) = TuckScroll(tuckPx, untuckPx)

    private fun TuckScroll.steps(tucked: Boolean, vararg consumedY: Float): Boolean =
        consumedY.fold(tucked) { state, y -> after(state, y, 0f) }

    @Test fun nudgesUnderTheThresholdLeaveTheBarAsItWas() {
        assertFalse(scroll().steps(false, -5f, -15f, -10f))
        assertTrue(scroll().steps(true, 5f, 15f, 10f))
        assertFalse(scroll().after(false, 0f, 0f))
    }

    @Test fun jitterBackAndForthNeverFlips() {
        val s = scroll()
        var tucked = false
        repeat(50) { tucked = s.after(tucked, if (it % 2 == 0) -15f else 12f, 0f) }
        assertFalse(tucked)
        tucked = true
        repeat(50) { tucked = s.after(tucked, if (it % 2 == 0) 15f else -12f, 0f) }
        assertTrue(tucked)
    }

    @Test fun steadyScrollDownTucksOnceItAddsUpToTheThreshold() {
        val s = scroll()
        assertFalse(s.steps(false, -40f, -40f, -39f))
        assertTrue(s.after(false, -1f, 0f))
        assertEquals(0f, s.travel, 0f)
    }

    @Test fun steadyScrollUpBringsTheBarBackAtTheShorterThreshold() {
        val s = scroll()
        assertTrue(s.steps(true, 30f, 30f, 19f))
        assertFalse(s.after(true, 1f, 0f))
        assertEquals(0f, s.travel, 0f)
    }

    @Test fun oneLongStepFlipsAtOnce() {
        assertTrue(scroll().after(false, -200f, 0f))
        assertFalse(scroll().after(true, 200f, 0f))
    }

    @Test fun turningBackStartsTheCountAgain() {
        val s = scroll()
        assertFalse(s.steps(false, -100f, 5f))
        assertEquals(0f, s.travel, 0f)
        assertFalse(s.steps(false, -100f))
        assertTrue(s.steps(false, -20f))

        assertTrue(s.steps(true, 70f, -5f, 70f))
        assertEquals(70f, s.travel, 0f)
    }

    @Test fun scrollingFurtherTheWayTheBarAlreadyIsCountsForNothing() {
        val s = scroll()
        assertFalse(s.steps(false, 500f, 500f))
        assertEquals(0f, s.travel, 0f)
        assertTrue(s.steps(true, -500f))
        assertEquals(0f, s.travel, 0f)
    }

    @Test fun aStepWithNoMovementKeepsTheCount() {
        val s = scroll()
        s.steps(false, -60f, 0f)
        assertEquals(60f, s.travel, 0f)
    }

    @Test fun pullingPastTheTopBringsATuckedBarBackAtOnce() {
        val s = scroll()
        assertFalse(s.after(true, 0f, 3f))
        assertEquals(0f, s.travel, 0f)
        assertFalse(s.after(true, 10f, 2f))
        assertFalse(s.after(false, 0f, 1f))
    }

    @Test fun pushingPastTheBottomChangesNothing() {
        val s = scroll()
        assertFalse(s.after(false, 0f, -50f))
        assertTrue(s.after(true, 0f, -50f))
        assertEquals(0f, s.travel, 0f)
    }

    @Test fun resetClearsTheCount() {
        val s = scroll()
        s.steps(false, -110f)
        s.reset()
        assertEquals(0f, s.travel, 0f)
        assertFalse(s.steps(false, -110f))
    }

    @Test fun aThresholdOfZeroOrLessFlipsOnAnyMovement() {
        assertTrue(scroll(tuckPx = 0f).after(false, -0.1f, 0f))
        assertFalse(scroll(untuckPx = -5f).after(true, 0.1f, 0f))
        assertFalse(scroll(tuckPx = 0f).after(false, 0f, 0f))
    }

    @Test fun theGapOpensWithTheTabsAndStaysOpenWhileTheyTuck() {
        assertEquals(0f, tabsGapShare(0, 189), 0f)
        assertEquals(0.5f, tabsGapShare(47, 188), 0f)
        assertEquals(1f, tabsGapShare(168, 189), 0f)
        assertEquals(0f, tabsGapShare(0, 0), 0f)
    }

    private fun widths(chosen: Int, folded: Float = 1f, rest: Float = 0f, open: Float = 0f) = tabWidths(300f, 3, chosen, folded, 58f, field = 1, rest, open)

    @Test fun theSearchTabWidensAtRestAndTakesTheWholeBarWhenOpen() {
        assertEquals(listOf(100f, 100f, 100f), widths(chosen = 0))
        assertEquals(listOf(58f, 184f, 58f), widths(chosen = 1, rest = 1f))
        assertEquals(listOf(0f, 300f, 0f), widths(chosen = 1, rest = 1f, open = 1f))
    }

    @Test fun theTabsAlwaysFillTheBar() {
        for (chosen in 0..2) for (folded in listOf(0.001f, 0.5f, 1f)) for (rest in listOf(0f, 0.4f, 1f)) for (open in listOf(0f, 0.6f, 1f))
            assertEquals(300f, widths(chosen, folded, rest, open).sum(), 0.01f)
    }

    @Test fun theDropletTakesEachTabsPlaceAndWidth() {
        val cells = listOf(58f, 184f, 58f)
        assertEquals(0f to 58f, dropletAt(0f, cells))
        assertEquals(58f to 184f, dropletAt(1f, cells))
        assertEquals(29f to 121f, dropletAt(0.5f, cells))
        assertEquals(242f to 58f, dropletAt(2f, cells))
    }

    /** Measured as `Modifier.padding` and the tabs are: each part is rounded on its own. */
    @Test fun theRoomKeptForTheTabsIsExactlyWhatTheyTake() {
        for (scale in listOf(1f, 1.5f, 2f, 2.625f, 2.75f, 3f, 3.5f)) for (tab in 44..72) {
            val rest = with(Density(scale)) { tab.dp.roundToPx() + 6.dp.roundToPx() + 6.dp.roundToPx() }
            assertEquals("$tab dp at $scale", rest, Density(scale).floatingTabsHeight(tab.dp))
        }
    }
}
