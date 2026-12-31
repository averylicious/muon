package dev.avery.muon

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerHoldTest {
    private val cover = Rect(Offset(20f, 110f), Size(372f, 372f))
    private val titles = Rect(Offset(16f, 500f), Size(180f, 56f))
    private val mini = Rect(20f, 740f, 392f, 806f)
    private val miniCover = Rect(29f, 749f, 77f, 797f)

    private fun places(titles: Rect = this.titles, rtl: Boolean = false) =
        HoldPlaces(Size(412f, 915f), mini, miniCover, cover, titles.topLeft, titles.size, homeTop = 33f, homeBottom = 33f, dp = 1f, rtl = rtl,
            cardCover = cover.width * HELD_COVER, cardTitles = HELD_TITLES)

    private fun held(held: Float, closed: Float = 0f, side: Int = 1, drift: Float = 0f, places: HoldPlaces = places()) =
        heldCard(places, held, closed, side, drift)

    @Test fun nothingJumpsWhenTheGestureBegins() {
        val start = held(0f)
        assertEquals(Rect(0f, 0f, 412f, 915f), start.panel)
        assertEquals(cover, start.cover)
        assertEquals(titles.topLeft, start.titles)
        assertEquals(1f, start.titleScale, 0f)
        assertEquals(1f, start.scale, 0f)
        assertEquals(1f, start.controlsAlpha, 0f)
        assertEquals(0f, start.topCorner, 0f)
    }

    @Test fun aWholeGestureLeavesACardOfTheCoverAndTitles() {
        val card = held(1f)
        assertTrue(card.cover.left > card.panel.left && card.cover.right < card.panel.right)
        assertTrue(card.cover.top > card.panel.top && card.titles.y > card.cover.bottom)
        assertTrue(card.titles.y + titles.height * card.titleScale < card.panel.bottom)
        assertEquals(1f, card.titleAlpha, 0f)
        assertEquals(0f, card.controlsAlpha, 0f)
    }

    @Test fun theTitlesAreNeverCutOffOnTheWay() {
        for (step in 0..20) {
            val card = held(step / 20f)
            assertTrue("at $step", card.titles.y + titles.height * card.titleScale < card.panel.bottom)
        }
    }

    @Test fun lettingGoEndsAsTheMiniPlayer() {
        for (share in listOf(0.2f, 1f)) {
            val end = held(share, closed = 1f, drift = 90f)
            assertEquals(mini.left, end.panel.left, 0.01f)
            assertEquals(mini.bottom, end.panel.bottom, 0.01f)
            assertEquals(miniCover.left, end.cover.left, 0.01f)
            assertEquals(miniCover.bottom, end.cover.bottom, 0.01f)
            assertEquals(33f, end.topCorner, 0.01f)
            assertEquals(0f, end.titleAlpha, 0f)
        }
    }

    @Test fun itLeansTheWayTheFingerCameFromAndFollowsIt() {
        assertTrue(held(1f, side = 1).panel.left > held(1f, side = -1).panel.left)
        assertTrue(held(1f, drift = 100f).panel.top > held(1f).panel.top)
        assertEquals(held(1f, drift = 160f).panel, held(1f, drift = 900f).panel)
    }

    private val panel = Rect(629f, 36f, 899f, 380f)
    private val panelCover = Rect(641f, 48f, 807f, 214f)
    private val beside = HoldPlaces(Size(914f, 412f), panel, panelCover, Rect(Offset(70f, 40f), Size(334f, 334f)), Offset(426f, 90f), Size(300f, 56f),
        homeTop = 28f, homeBottom = 28f, dp = 1f, cardCover = 334f * HELD_COVER, cardTitles = HELD_TITLES)

    @Test fun sidewaysTheCardStaysOnTheScreenAndFull() {
        for (step in 0..20) for (drift in listOf(-300f, 0f, 300f)) {
            val card = held(step / 20f, drift = drift, places = beside)
            assertTrue("at $step, $drift", card.panel.top >= -0.01f && card.panel.bottom <= 412.01f)
            assertTrue("at $step, $drift", 412f * card.scale >= card.panel.height - 0.01f && 914f * card.scale + card.left >= card.panel.width)
        }
    }

    @Test fun sidewaysTheTitlesNeverCrossTheCover() {
        val start = held(0f, places = beside)
        assertEquals(Offset(426f, 90f), start.titles)
        assertEquals(1f, start.titleScale, 0f)
        assertEquals(1f, start.titleAlpha, 0f)
        for (step in 0..40) {
            val card = held(step / 40f, places = beside)
            if (card.titleAlpha == 0f) continue
            assertTrue("at $step", card.titles.x >= card.cover.right || card.titles.y >= card.cover.bottom)
            assertTrue("at $step", card.titles.y + 56f * card.titleScale <= card.panel.bottom + 0.01f)
        }
        assertEquals(1f, held(1f, places = beside).titleAlpha, 0f)
    }

    @Test fun sidewaysItLandsAsThePanelBesideTheList() {
        for (share in listOf(0.2f, 1f)) {
            val end = held(share, closed = 1f, drift = 90f, places = beside)
            assertEquals(panel.left, end.panel.left, 0.01f)
            assertEquals(panel.bottom, end.panel.bottom, 0.01f)
            assertEquals(panelCover.left, end.cover.left, 0.01f)
            assertEquals(panelCover.bottom, end.cover.bottom, 0.01f)
            for (step in 0..20) held(share, closed = step / 20f, places = beside).let { assertTrue("at $step", 412f * it.scale >= it.panel.height - 0.01f) }
        }
    }

    @Test fun whatWasScrolledAwayComesInOnTheCard() {
        val scrolled = HoldPlaces(Size(412f, 915f), mini, miniCover, cover = null, titlesAt = null, titles.size, homeTop = 20f, homeBottom = 20f,
            dp = 1f, cardCover = 250f, cardTitles = 0.62f)
        assertEquals(0f, held(0f, places = scrolled).coverAlpha, 0f)
        assertEquals(0f, held(0f, places = scrolled).titleAlpha, 0f)
        assertEquals(1f, held(1f, places = scrolled).coverAlpha, 0f)
        assertEquals(1f, held(1f, places = scrolled).titleAlpha, 0f)
        assertEquals("a quick Back still lands it", 1f, held(0.1f, closed = 1f, places = scrolled).coverAlpha, 0f)
    }

    @Test fun longTitlesStayInsideTheCard() {
        val long = Rect(titles.topLeft, Size(380f, 88f))
        for (rtl in listOf(false, true)) {
            val card = held(1f, places = places(long, rtl))
            assertTrue(card.titles.x >= card.panel.left)
            assertTrue(card.titles.x + long.width * card.titleScale <= card.panel.right)
        }
    }

    @Test fun theLibraryShowsAsThePlayerGivesWay() {
        assertEquals(0f, libraryPosition(0f, 0f), 0f)
        assertEquals(0.4f, libraryPosition(0.4f, 0f), 1e-6f)
        assertTrue(libraryPosition(0f, 1f) in 0.5f..0.99f)
        assertEquals(1f, libraryPosition(1f, 1f), 0f)
    }
}
