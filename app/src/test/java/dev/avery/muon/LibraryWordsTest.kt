package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryWordsTest {
    private val widths = listOf(90f, 120f, 105f, 135f)

    @Test fun theChosenWordStandsAtItsFullWidthAndTheRestMakeRoom() {
        val albums = wordStarts(widths, chosen = 1, gap = 20f)
        assertEquals(listOf(0f, 80f, 220f, 310f), albums)
        assertEquals("before the chosen word nothing moves", albums[1], wordStarts(widths, chosen = 2, gap = 20f)[1], 0.01f)
    }

    @Test fun theRowIsAsWideAsItsLastWordReaches() {
        for (chosen in widths.indices) {
            val last = if (chosen == widths.lastIndex) widths.last() else widths.last() * WORD_SMALL
            assertEquals(wordStarts(widths, chosen, 20f).last() + last, wordsWidth(widths, chosen, 20f), 0.01f)
        }
    }

    @Test fun rowsComeInTopFirstAndEndInPlace() {
        for (row in 0..20) {
            assertEquals(0f, arrived(0f, row), 0f)
            assertEquals("row $row", 1f, arrived(ARRIVAL_MILLIS, row), 0.001f)
        }
        assertTrue(arrived(150f, 0) > arrived(150f, 2))
        assertEquals("a row scrolled off the top comes in with the first", arrived(150f, 0), arrived(150f, -3), 0f)
    }

    @Test fun aPageTakingAnothersPlaceBringsItsRowsInFromItsOwnEnd() {
        val offline = Arrival(LibraryView.Songs, null, from = 1f)
        assertEquals(1f, offline.side, 0f)
        assertFalse(offline.resting)
        assertEquals("unseen until the old rows are nearly gone", 0f, arrived(offline.millis, 0), 0f)
        assertTrue("a page shown from the start is in place", Arrival(LibraryView.Songs, null).resting)
    }

    @Test fun onlyTheRowsNextToTheOnePlayingRoundOff() {
        assertEquals(listOf(0, -1, 0, 1, 0), (0..4).map { besidePlaying(it, playing = 2) })
        assertEquals("nothing plays", listOf(0, 0), (0..1).map { besidePlaying(it, playing = -1) })
    }
}
