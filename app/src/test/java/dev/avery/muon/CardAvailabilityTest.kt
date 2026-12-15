package dev.avery.muon

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File

/** Fakes stand in for shelves: these check which shelf each decision picks, not what Media3 or a real mount does. */
class CardAvailabilityTest {
    @get:Rule val folders = TemporaryFolder()

    private class FakeShelf(val name: String, var present: Boolean = true,
        val finished: Set<String> = emptySet(), val queued: Set<String> = emptySet()) : ShelfState {
        override fun available() = present
        override fun completed(id: String) = id in finished
        override fun holds(id: String) = id in finished || id in queued
        override fun toString() = name
    }

    private val phone = FakeShelf("phone", finished = setOf("p"))
    private val card = FakeShelf("card", finished = setOf("c", "both"), queued = setOf("q"))

    // Listing and resuming skip an unavailable card; a saved copy plays from the shelf its own handle names.
    @Test fun anUnavailableCardIsLeftOutOfTheAvailableShelves() {
        assertEquals(listOf(phone, card), availableShelves(listOf(phone, card)))
        card.present = false
        assertEquals(listOf(phone), availableShelves(listOf(phone, card)))
    }

    @Test fun choosingAnUnavailableCardIsRefusedNotSentToThePhone() {
        assertEquals(DownloadTarget.Phone, downloadTarget(card, onCard = false))
        assertEquals(DownloadTarget.Card, downloadTarget(card, onCard = true))
        card.present = false
        assertEquals(DownloadTarget.CardUnavailable, downloadTarget(card, onCard = true))
        // The card chosen, but none found when Muon opened: still not the phone.
        assertEquals(DownloadTarget.CardUnavailable, downloadTarget(null, onCard = true))
        assertEquals(DownloadTarget.Phone, downloadTarget(null, onCard = false))
    }

    // Removal with the card away is refused per saved copy, against real indexes, in CardAvailabilityRouteTest.

    @Test fun anAbsentFolderIsNotCreatedToFindOut() {
        // Plain JVM: android.os.Environment is a stub that throws, so this only shows the check fails
        // closed and creates nothing. Mount states are checked in CardAvailabilityRouteTest.
        val missing = File(folders.root, "card/Android/data/dev.avery.muon/files")
        assertFalse(cardPresent(missing))
        assertFalse(missing.exists())
        assertFalse(missing.parentFile!!.exists())
    }
}
