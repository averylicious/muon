package dev.avery.muon

import androidx.media3.exoplayer.offline.Download
import org.junit.Assert.assertEquals
import org.junit.Test

/** Pure rules of the saved songs. */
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
        assertEquals(listOf("b", "c", "a"), all.filter { SavedFilter.Downloads.includes(it) }.map { it.ref.key })
        assertEquals(listOf("${PLAYED_PREFIX}a", "${PLAYED_PREFIX}b"), all.filter { SavedFilter.Played.includes(it) }.map { it.ref.key })
    }

    @Test fun aCopysMenuTellsOfItsSaveOnlyWhenThatWentWrongOrIsUnderWay() {
        assertEquals(null, download("a").saveTrouble(null))
        assertEquals(null, download("b", shelf = SavedShelf.Card).saveTrouble(null))
        assertEquals("Downloading · 40%", download("c", complete = false).saveTrouble(ActiveDownloadProgress(40f, 100L)))
        assertEquals("Downloading…", download("d", complete = false).saveTrouble(null))
    }
}
