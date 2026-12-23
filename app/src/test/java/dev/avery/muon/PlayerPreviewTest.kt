package dev.avery.muon

import androidx.compose.ui.unit.IntSize
import org.junit.Assert.assertEquals
import org.junit.Test

class PlayerPreviewTest {
    @Test fun thePhoneStaysUprightWhenTurned() {
        assertEquals(IntSize(1080, 2400), upright(IntSize(2400, 1080)))
        assertEquals(IntSize(1080, 2400), upright(IntSize(1080, 2400)))
    }

    @Test fun thePlayerFitsBothWays() {
        val phone = IntSize(1000, 2000)
        assertEquals(0.5f, fitting(phone, IntSize(900, 1000)), 0.001f)
        assertEquals(0.3f, fitting(phone, IntSize(300, 1000)), 0.001f)
    }
}
