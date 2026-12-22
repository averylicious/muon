package dev.avery.muon

import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Test

class BarLookTest {
    private val bar = Size(300f, 66f)

    @Test fun fullCornersAreHalfCircles() {
        assertEquals(33f, barRadius(66f, 1f, 12f), 0f)
        assertEquals(12f, barRadius(66f, 0f, 12f), 0f)
    }

    @Test fun aLowBarNeverHasCornersPastItsMiddle() = assertEquals(10f, barRadius(20f, 0f, 12f), 0f)

    @Test fun theDropletFollowsTheBarsCorner() {
        assertEquals(30.dp, innerCorner(72.dp, 6.dp, 1f))
        assertEquals(8.dp, innerCorner(72.dp, 6.dp, 0f))
    }

    @Test fun separateBarsAreRoundAllOver() {
        val upper = BarShape(1f, BarPart.Upper, join = 0f).rect(bar, 1f)
        assertEquals(33f, upper.topLeftCornerRadius.x, 0f)
        assertEquals(33f, upper.bottomLeftCornerRadius.x, 0f)
    }

    @Test fun joinedBarsAreSquareWhereTheyMeet() {
        val upper = BarShape(1f, BarPart.Upper, join = 1f).rect(bar, 1f)
        val lower = BarShape(1f, BarPart.Lower, join = 1f).rect(bar, 1f)
        assertEquals(36f, upper.topRightCornerRadius.x, 0f)
        assertEquals(0f, upper.bottomRightCornerRadius.x, 0f)
        assertEquals(0f, lower.topRightCornerRadius.x, 0f)
        assertEquals(36f, lower.bottomRightCornerRadius.x, 0f)
    }

    @Test fun joinedBarsPartBeforeTheFoldIsHalfDone() {
        assertEquals(1f, joinWhile(1f, tuck = 0f), 0f)
        assertEquals(0f, joinWhile(1f, tuck = 0.5f), 0f)
        assertEquals(0f, joinWhile(0f, tuck = 0f), 0f)
    }

    @Test fun touchingPanesBendAsOne() {
        val upper = GlassPane(Rect(0f, 0f, 300f, 66f), 36f)
        val lower = GlassPane(Rect(0f, 66f, 300f, 138f), 30f)
        assertEquals(listOf(GlassPane(Rect(0f, 0f, 300f, 138f), 36f)), listOf(lower, upper).joined())
    }

    @Test fun panesWithAGapOrAnotherWidthStayTwo() {
        val upper = GlassPane(Rect(0f, 0f, 300f, 66f), 33f)
        val below = GlassPane(Rect(0f, 74f, 300f, 146f), 36f)
        val beside = GlassPane(Rect(80f, 60f, 300f, 126f), 33f)
        assertEquals(listOf(upper, below), listOf(upper, below).joined())
        assertEquals(listOf(upper, beside), listOf(upper, beside).joined())
    }

    @Test fun theDropletLandsOnTheNearestTab() {
        assertEquals(1, droppedTab(0.6f, 3))
        assertEquals(0, droppedTab(0.4f, 3))
        assertEquals(2, droppedTab(2.4f, 3))
    }

    @Test fun valuesOutsideTheirRangeFallBackIntoIt() {
        val look = BarLook(round = Float.NaN, edgeDp = 90, gapDp = 0, bounce = 3f).bounded()
        assertEquals(BarLook(round = 1f, edgeDp = 28, gapDp = 2, bounce = 1f), look)
    }
}
