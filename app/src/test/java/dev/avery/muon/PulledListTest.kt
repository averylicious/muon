package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Test

class PulledListTest {
    @Test fun aTitleFilesUnderItsFirstLetterUppercasedWithoutAccents() {
        assertEquals("A", sectionLetter("angels"))
        assertEquals("B", sectionLetter("Bright Side"))
        assertEquals("E", sectionLetter("élan"))
        assertEquals("O", sectionLetter("Ökologie"))
        assertEquals("A", sectionLetter("  astronomia"))
    }

    @Test fun digitsSymbolsAndBlanksFileUnderHash() {
        assertEquals("#", sectionLetter("12 Feet Deep"))
        assertEquals("#", sectionLetter("(hed) Chaos"))
        assertEquals("#", sectionLetter(""))
        assertEquals("#", sectionLetter("   "))
    }

    @Test fun scriptsWithoutCaseGiveTheirFirstCharacter() {
        assertEquals("坂", sectionLetter("坂本龍一"))
        assertEquals("Ж", sectionLetter("жизнь"))
    }

    @Test fun uppercasingDoesNotDependOnTheDeviceLocale() {
        // In a Turkish locale "i" would become a dotted capital İ.
        assertEquals("I", sectionLetter("istanbul"))
    }

    @Test fun theThumbPositionPointsAtARowInTheList() {
        assertEquals(0f, pulledTo(0f, 962, 12f), 0f)
        assertEquals(475f, pulledTo(0.5f, 962, 12f), 0f)
        // Between two rows, so a short list of tall rows moves with the finger.
        assertEquals(1.5f, pulledTo(0.25f, 10, 4f), 0f)
        // The very end, however far off the estimate of what fits on screen is.
        assertEquals(961f, pulledTo(1f, 962, 12f), 0f)
        assertEquals(9f, pulledTo(1.7f, 10, 4f), 0f)
        assertEquals(0f, pulledTo(-0.2f, 10, 4f), 0f)
        assertEquals(0f, pulledTo(0.5f, 0, 4f), 0f)
        assertEquals(0f, pulledTo(1f, 0, 4f), 0f)
    }

    @Test fun aViewportShorterThanTheHandleOrBubbleHasNoNegativeClampRange() {
        for (element in listOf(48f, 56f)) {
            assertEquals(0f, scrollerOffset(24f, element, 0f), 0f)
            assertEquals(0f, scrollerOffset(24f, element, 20f), 0f)
            assertEquals(0f, scrollerOffset(100f, element, element), 0f)
        }
    }

    @Test fun normalViewportOffsetsFollowTheCenterAndStayInsideBothEdges() {
        assertEquals(76f, scrollerOffset(100f, 48f, 400f), 0f)
        assertEquals(0f, scrollerOffset(-10f, 48f, 400f), 0f)
        assertEquals(352f, scrollerOffset(450f, 48f, 400f), 0f)
        assertEquals(344f, scrollerOffset(450f, 56f, 400f), 0f)
    }
}
