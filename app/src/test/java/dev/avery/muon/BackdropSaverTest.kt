package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class BackdropSaverTest {
    @Test fun androidsBatterySaverWinsOverTheSwitch() {
        assertTrue(savesBackdropPower(saver = false, powerSave = true))
        assertTrue(savesBackdropPower(saver = true, powerSave = false))
        assertFalse(savesBackdropPower(saver = false, powerSave = false))
    }

    @Test fun theLineUnderTheSwitchSaysWhyItCannotBeUsed() {
        assertEquals("Album blur doesn't move", backdropSaverNote(BackdropStyle.Static, saver = false, powerSave = true))
        assertEquals("Android's Battery Saver is on", backdropSaverNote(BackdropStyle.Hills, saver = false, powerSave = true))
        assertEquals("Runs at 60 fps", backdropSaverNote(BackdropStyle.Hills, saver = true, powerSave = false))
        assertEquals("Smoother, uses more battery", backdropSaverNote(BackdropStyle.Hills, saver = false, powerSave = false))
    }
}
