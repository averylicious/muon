package dev.avery.muon

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PageFlightTest {
    @Test fun thePageBeneathCanBeUsedOnlyOnceTheOneInHandIsLetGoOf() {
        val flight = PageFlight(CoroutineScope(Job()))
        val album = LibraryPage.Album("album")
        flight.start(album, LibraryPage.Top)
        assertTrue(flight.isUnder(LibraryPage.Top))
        assertNull(flight.landing)
        assertFalse(flight.landsOn(LibraryPage.Top))
        flight.commit()
        assertEquals(LibraryPage.Top, flight.landing)
        assertTrue(flight.landsOn(LibraryPage.Top))
        assertFalse(flight.landsOn(album))
        flight.end()
        assertNull(flight.landing)
        assertFalse(flight.landsOn(LibraryPage.Top))
    }
}
