package dev.avery.muon

import androidx.compose.ui.geometry.Rect
import org.junit.Assert.assertEquals
import org.junit.Test

class ScreenFaultsTest {
    private val window = Rect(0f, 0f, 914f, 411f)
    private var made = 0

    private fun button(name: String, left: Float, top: Float, width: Float, height: Float, inList: Boolean = false, seen: Rect? = null, parents: Set<Int> = emptySet()): Piece {
        val whole = Rect(left, top, left + width, top + height)
        return Piece(++made, name, whole, seen ?: whole, whole.inflate(4f), parents, tappable = true, icon = true, inList = inList)
    }
    private fun words(vararg lines: String, cut: Boolean = false) = Piece(++made, lines.joinToString(""), Rect(0f, 0f, 60f, 20f), lines = lines.toList(), textCut = cut)
    private fun found(vararg pieces: Piece) = faults(window, pieces.toList())

    @Test fun aSwitchThatJustMissesTheButtonUnderItIsFound() {
        val shuffle = button("Shuffle all", left = 510f, top = 80f, width = 44f, height = 40f, inList = true)
        assertEquals(listOf("“Offline songs only” and “Shuffle all” are almost in line, 4 dp off"),
            found(button("Offline songs only", left = 506f, top = 28f, width = 40f, height = 40f), shuffle))
        assertEquals(emptyList<String>(), found(button("Offline songs only", left = 510f, top = 28f, width = 44f, height = 40f), shuffle))
    }

    @Test fun buttonsOfDifferentWidthsLineUpByAnEdgeOrTheirMiddle() {
        val wide = button("Sort", left = 20f, top = 80f, width = 80f, height = 40f)
        assertEquals(emptyList<String>(), found(wide, button("Left", left = 20f, top = 28f, width = 40f, height = 40f)))
        assertEquals(emptyList<String>(), found(wide, button("Middle", left = 40f, top = 28f, width = 40f, height = 40f)))
    }

    @Test fun aWordBrokenInTwoIsFoundAndAWrappedLineIsNot() {
        assertEquals(listOf("“Shuffle” breaks inside a word: “Shu | ffle”"), found(words("Shu", "ffle")))
        assertEquals(emptyList<String>(), found(words("Good\n", "morning."), words("The Long Way ", "Around")))
    }

    @Test fun textWithNoRoomIsFound() {
        assertEquals(listOf("“Play” doesn't fit its place"), found(words("Play", cut = true)))
    }

    @Test fun buttonsOnEachOtherOrCutOffAreFound() {
        val play = button("Play", left = 400f, top = 380f, width = 56f, height = 56f, seen = Rect(400f, 380f, 456f, 411f))
        assertEquals(listOf("“Play” is cut off"), found(play))
        assertEquals(listOf("“Lyrics” and “Up next” are on top of each other"),
            found(button("Lyrics", left = 100f, top = 100f, width = 90f, height = 48f), button("Up next", left = 170f, top = 100f, width = 120f, height = 48f)))
    }

    @Test fun whatIsMeantToOverlapIsLeftAlone() {
        val card = button("Mini player", left = 30f, top = 300f, width = 350f, height = 66f)
        assertEquals(emptyList<String>(), found(card, button("Next track", left = 330f, top = 313f, width = 48f, height = 40f, parents = setOf(card.id))))
        assertEquals("A row under the floating bar", emptyList<String>(), found(button("Mini player", 30f, 300f, 350f, 66f), button("Ember", 0f, 320f, 411f, 72f, inList = true)))
        assertEquals("A row's button that scrolled to just over the floating bar's", emptyList<String>(),
            found(button("More options", 335f, 240f, 48f, 48f, inList = true), button("Next track", 331f, 300f, 48f, 48f)))
        assertEquals("The shade behind a sheet", emptyList<String>(), found(button("Close sheet", 0f, 0f, 914f, 411f), button("Play next", 20f, 200f, 300f, 56f)))
    }

    @Test fun aTargetTooSmallForAFingerIsFound() {
        val whole = Rect(20f, 20f, 50f, 50f)
        assertEquals(listOf("“Clear” is hard to hit, at 30 by 30 dp"), found(Piece(1, "Clear", whole, touch = whole, tappable = true)))
    }
}
