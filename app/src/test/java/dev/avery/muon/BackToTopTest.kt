package dev.avery.muon

import org.junit.Assert.*
import org.junit.Test

class BackToTopTest {
    @Test fun theButtonWaitsUntilAWholeScreenHasGoneBy() {
        assertFalse(farDown(first = 0, onScreen = 9))
        assertFalse(farDown(first = 9, onScreen = 9))
        assertTrue(farDown(first = 10, onScreen = 9))
        // Nothing measured yet.
        assertFalse(farDown(first = 0, onScreen = 0))
    }
}
