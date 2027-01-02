package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlayerLyricsTest {
    @Test fun aTapMovesTheLyricBetweenTheTrayAndTheCoverNeverBoth() {
        for (closed in ClosedLyrics.entries) for (tapped in listOf(false, true)) {
            assertFalse("$closed $tapped", closed.onCover(tapped) && closed.inTray(tapped))
        }
        assertTrue(ClosedLyrics.Tap.inTray(tapped = false))
        assertTrue(ClosedLyrics.Tap.onCover(tapped = true))
    }

    @Test fun sidewaysATapBringsTheTraysLyricsOntoTheCover() {
        assertTrue(ClosedLyrics.Tray.tapsCover(sideways = true))
        assertTrue(ClosedLyrics.Tray.onCover(tapped = true, sideways = true))
        assertFalse(ClosedLyrics.Tray.onCover(tapped = false, sideways = true))
        assertFalse(ClosedLyrics.Tray.tapsCover(sideways = false))
        assertFalse(ClosedLyrics.Tray.onCover(tapped = true, sideways = false))
        assertFalse(ClosedLyrics.Off.tapsCover(sideways = true))
    }

    // Text that is [length] wide at 1 sp, in a tray 300 wide and [room] tall.
    private fun tray(length: Float, room: Float = 56f) = wrappedText(19f, 14f, room, rowHeight = { it * 26f / 19f }, rowsAt = { kotlin.math.ceil(length * it / 300f).toInt() })

    @Test fun aLongLyricTakesTheNextLinesRowBeforeItGetsSmaller() {
        assertEquals(WrappedText(19f, 1), tray(length = 15f))
        assertEquals(WrappedText(19f, 2), tray(length = 30f))
        assertEquals(WrappedText(16f, 2), tray(length = 37f))
        // Too long at any size: two rows of the smallest, cut short.
        assertEquals(WrappedText(14f, 2), tray(length = 90f))
    }

    @Test fun aLyricStaysOnOneRowWhereTwoDoNotFit() {
        assertEquals(WrappedText(19f, 1), tray(length = 30f, room = 36f))
    }

    @Test fun aFlyingLyricKeepsTheTraysRowsAtFirstAndLandsInItsOwn() {
        assertEquals(0f, openWrapping(0f), 0f)
        assertEquals(0f, openWrapping(0.3f), 0f)
        assertTrue(openWrapping(0.5f) in 0.4f..0.7f)
        assertEquals(1f, openWrapping(0.7f), 0f)
        assertEquals(1f, openWrapping(1f), 0f)
    }

    @Test fun theLastLineRestsOnTheBottomHoweverShort() {
        assertEquals(listOf(26f, 0f), lyricRises(listOf(54f, 20f), gap = 6f))
        assertEquals(listOf(46f, 0f), lyricRises(listOf(27f, 40f), gap = 6f))
        assertEquals(listOf(0f), lyricRises(listOf(27f), gap = 6f))
    }

    @Test fun theSungLineStandsOutFromTheRest() {
        for (look in LyricsLook.entries) with(look.open) {
            assertEquals("$look", 1f, alpha(0), 0f)
            assertEquals("$look", 1f, scale(0) * flatten(0), 0f)
            for (away in 1..6) assertTrue("$look $away", alpha(away) < 1f && alpha(away) >= alpha(away + 1) && alpha(-away) < alpha(away))
        }
    }

    @Test fun aClosingEmptyLineIsPastTheLastWords() {
        fun song(vararg text: String) = text.mapIndexed { i, t -> LyricLine(i * 1000L, t) }
        assertEquals(2, lastWords(song("One", "", "Two", "")))
        assertEquals(1, lastWords(song("One", "Two")))
        assertEquals(-1, lastWords(song("", "")))
    }
}
