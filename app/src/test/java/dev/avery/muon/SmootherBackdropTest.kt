package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmootherBackdropTest {
    @Test fun androidsBatterySaverWinsOverTheSwitch() {
        assertFalse(smoothsBackdrop(smoother = true, powerSave = true))
        assertTrue(smoothsBackdrop(smoother = true, powerSave = false))
        assertFalse(smoothsBackdrop(smoother = false, powerSave = false))
    }

    @Test fun theLineUnderTheSwitchSaysWhatItCostsOrWhyItCannotBeUsed() {
        assertEquals("Album blur doesn't move", smootherBackdropNote(BackdropStyle.Static, smoother = true, powerSave = true))
        assertEquals("Android's Battery Saver is on", smootherBackdropNote(BackdropStyle.Hills, smoother = true, powerSave = true))
        assertEquals("Uses more battery", smootherBackdropNote(BackdropStyle.Hills, smoother = true, powerSave = false))
        assertNull(smootherBackdropNote(BackdropStyle.Hills, smoother = false, powerSave = false))
    }
}
