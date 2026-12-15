package dev.avery.muon

import androidx.media3.exoplayer.offline.Download
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/** Pure rules of the On this device screen. */
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SavedScreenPresentationTest {
    private fun download(id: String, complete: Boolean = true, shelf: SavedShelf = SavedShelf.Phone) =
        SavedEntry(requireNotNull(SavedRef.download(shelf, id, id)), null, null,
            if (complete) Download.STATE_COMPLETED else Download.STATE_DOWNLOADING,
            if (complete) SavedCoverage.Full else SavedCoverage.Partial, 1000L, ownCover = true)

    private fun played(id: String) =
        SavedEntry(requireNotNull(SavedRef.played("${PLAYED_PREFIX}$id")), null, null, null,
            SavedCoverage.Full, 1000L, ownCover = false)

    @Test fun theFilterSplitsBySourceKeepingEveryCopyIncludingIncompleteAndCardRows() {
        val all = listOf(download("b"), played("a"), download("c", complete = false), played("b"),
            download("a", shelf = SavedShelf.Card))
        assertEquals(all, all.filter { SavedFilter.All.includes(it) })
        assertEquals(listOf("b", "c", "a"), all.filter { SavedFilter.Downloads.includes(it) }.map { it.ref.key })
        assertEquals(listOf("${PLAYED_PREFIX}a", "${PLAYED_PREFIX}b"), all.filter { SavedFilter.Played.includes(it) }.map { it.ref.key })
    }

    @Test fun labelsAreShortEnoughForThreeEqualSegments() {
        assertEquals(listOf("All", "Downloads", "Cached"), SavedFilter.entries.map { it.label })
        assertEquals(listOf("A–Z", "Artist", "Recently added"), SavedSort.entries.map { it.label })
        assertTrue(SavedFilter.entries.all { it.label.length <= 9 })
    }

    @Test fun theCountSaysHowManyOfTheWholeLibraryAreShown() {
        assertEquals("1 song", savedCountLine(1, 1))
        assertEquals("120 songs", savedCountLine(120, 120))
        assertEquals("0 of 120 songs", savedCountLine(0, 120))
        assertEquals("7 of 120 songs", savedCountLine(7, 120))
    }
}
