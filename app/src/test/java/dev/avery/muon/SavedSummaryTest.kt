package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Test

class SavedSummaryTest {
    @Test fun songSizesKeepOneDecimal() {
        assertEquals("9.4 MB", songSize(9_400_000))
        assertEquals("1.0 MB", songSize(1_000_000))
        assertEquals("120 MB", songSize(120_000_000))
        assertEquals("800 kB", songSize(800_000))
    }
}
