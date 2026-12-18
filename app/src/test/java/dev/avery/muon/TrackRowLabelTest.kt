package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Test

class TrackRowLabelTest {
    @Test fun readsTitleThenSecondLineThenLength() {
        assertEquals("Nova, Ahrix, Nova EP, 3:46", trackRowLabel("Nova", "Ahrix · Nova EP", 226_000))
    }

    @Test fun anUntaggedSongIsUntitledWithNoEmptyPart() {
        assertEquals("Untitled, 0:09", trackRowLabel(" ", "", 9_000))
    }
}
