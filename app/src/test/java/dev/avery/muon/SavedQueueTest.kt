package dev.avery.muon

import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SavedQueueTest {
    @Test fun fullCompleteOrderAndSelectedIndexKeepDuplicateSongsAndAllDisplayFields() {
        val first = entry("saved/a")
        val second = entry("saved/b", shelf = SavedShelf.Card, cover = true)
        val incomplete = entry("saved/partial").copy(coverage = SavedCoverage.Partial)
        val queue = requireNotNull(prepareSavedQueue(listOf(incomplete, first, second), second.ref))
        assertEquals(1, queue.startIndex)
        assertEquals(listOf(first.ref.handle, second.ref.handle), queue.items.map { it.mediaId })
        for ((copy, item) in listOf(first, second).zip(queue.items)) {
            assertEquals(copy.ref.handle, item.localConfiguration?.uri.toString())
            assertEquals(copy.title(), item.mediaMetadata.title.toString())
            assertEquals("Artist", item.mediaMetadata.artist.toString())
            assertEquals(copy.ref.source.token, item.mediaMetadata.extras?.getString(SAVED_SOURCE_EXTRA))
            assertEquals(copy.ref.shelf.token, item.mediaMetadata.extras?.getString(SAVED_SHELF_EXTRA))
            assertEquals(copy.displaySong?.album, item.mediaMetadata.albumTitle.toString())
        }
        assertEquals(savedArtUrl(second.ref.requestId), queue.items[1].mediaMetadata.artworkUri.toString())
        assertNotEquals(queueOccurrenceKey(queue.items[0]), queueOccurrenceKey(queue.items[1]))
    }

    @Test fun absentOrIncompleteSelectionNeverFallsBackToAnotherCopy() {
        val good = entry("saved/a")
        val other = entry("saved/b").copy(coverage = SavedCoverage.Partial)
        assertNull(prepareSavedQueue(listOf(good, other), other.ref))
        assertNull(prepareSavedQueue(emptyList(), good.ref))
    }

    @Test fun repeatedLocatorsRemainSeparateOccurrencesAndFirstSelectionMatchesExistingBehavior() {
        val copy = entry("saved/a")
        val queue = requireNotNull(prepareSavedQueue(listOf(copy, copy), copy.ref))
        assertEquals(0, queue.startIndex)
        assertEquals(listOf(copy.ref.handle, copy.ref.handle), queue.items.map { it.mediaId })
        assertNotEquals(queueOccurrenceKey(queue.items[0]), queueOccurrenceKey(queue.items[1]))
    }

    @Test fun aLibraryOfThousandsQueuesEveryCompleteCopyInOrder() {
        val entries = List(5_000) { entry("saved/$it") }
        val queue = requireNotNull(prepareSavedQueue(entries, entries[4_321].ref))
        assertEquals(entries.map { it.ref.handle }, queue.items.map { it.mediaId })
        assertEquals(4_321, queue.startIndex)
    }

    private fun entry(id: String, title: String = "Same song", shelf: SavedShelf = SavedShelf.Phone, cover: Boolean = false): SavedEntry =
        SavedEntry(requireNotNull(SavedRef.download(shelf, id, id)), TauonTrack(42, title, "Artist", "Album", 1000, true, false),
            "http://127.0.0.1:7814", androidx.media3.exoplayer.offline.Download.STATE_COMPLETED, SavedCoverage.Full, 4, cover)
}
