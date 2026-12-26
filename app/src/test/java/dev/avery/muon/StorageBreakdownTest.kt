package dev.avery.muon

import androidx.media3.exoplayer.offline.Download
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** What Settings says about storage: how much of the library is here, and what it takes up where. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class StorageBreakdownTest {
    private val origin = "http://192.168.1.20:7814"

    private fun track(id: Long, playable: Boolean = true) =
        TauonTrack(id, "Song $id", "Artist", "Album", 120_000, playable = playable, hasLyrics = false)

    private fun download(id: Long, state: Int = Download.STATE_COMPLETED, shelf: SavedShelf = SavedShelf.Phone,
        from: String = origin, song: TauonTrack = track(id)) =
        SavedEntry(requireNotNull(SavedRef.download(shelf, "saved/d$id", "saved/d$id")), song, from, state,
            if (state == Download.STATE_COMPLETED) SavedCoverage.Full else SavedCoverage.Partial, 100L, false)

    private fun played(id: Long) = SavedEntry(requireNotNull(SavedRef.played("${PLAYED_PREFIX}saved/p$id")), track(id),
        origin, null, SavedCoverage.Full, 10L, false)

    @Test fun songsOfTheLibraryCountOnceByTheirListedCopy() {
        val library = (1L..10L).map { track(it) }
        val items = savedLibraryReady(listOf(download(1), played(1), download(2), played(3))).items
        assertEquals(LibraryShare(downloads = 2, played = 1, total = 10), libraryShare(items, library, origin))
    }

    @Test fun onlyFinishedCopiesOfTheSameSongFromThisServerCount() {
        val library = listOf(track(1), track(2), track(3), track(4))
        val items = listOf(download(1, Download.STATE_FAILED), download(2, from = "http://192.168.1.30:7814"),
            download(3, song = track(3).copy(title = "Another song")), download(4))
        assertEquals(LibraryShare(1, 0, 4), libraryShare(items, library, origin))
    }

    @Test fun songsThatCannotBeSavedDoNotKeepTheLibraryFromBeingComplete() {
        val share = libraryShare(listOf(download(1), download(2)), listOf(track(1), track(2), track(3, playable = false)), origin)
        assertEquals("All 2 songs saved", savedHeadline(share, 2))
    }

    @Test fun withoutTheLibraryThereIsNothingToCompareWith() {
        assertNull(libraryShare(listOf(download(1)), emptyList(), origin))
        assertEquals("1 song saved", savedHeadline(null, 1))
        assertEquals("125 songs saved", savedHeadline(null, 125))
        assertEquals("No songs saved yet", savedHeadline(null, 0))
    }

    @Test fun theHeadlineSaysHowMuchOfTheLibraryIsSaved() {
        assertEquals("125 of 959 songs saved", savedHeadline(LibraryShare(49, 76, 959), 125))
        assertEquals("All 959 songs saved", savedHeadline(LibraryShare(959, 0, 959), 959))
        assertEquals("No songs saved yet", savedHeadline(LibraryShare(0, 0, 959), 0))
        assertEquals("1 of 1 song saved", savedHeadline(LibraryShare(1, 0, 1), 1))
        // Saved, but from another server or no longer in the library.
        assertEquals("0 of 959 songs saved", savedHeadline(LibraryShare(0, 0, 959), 3))
    }

    @Test fun eachPlaceIsGivenWhatItHoldsAndTheyAddUpToTheTotal() {
        val ready = savedLibraryReady(listOf(download(1, shelf = SavedShelf.Card), download(2, shelf = SavedShelf.Card),
            download(1), played(3)))
        assertEquals(200L, ready.cardBytes)
        val use = StorageUse(ready.downloadBytes, ready.playedBytes, extras = 7L, card = ready.cardBytes)
        assertEquals(317L, use.total)
        assertEquals(117L, use.phone)
    }

    @Test fun coversAndLyricsAreCountedWhereverTheyAreKeptAndPlayedSongsOwnAreNot() {
        val app = RuntimeEnvironment.getApplication()
        assertEquals(0L, coverAndLyricsBytes(app))
        fun write(folder: File, bytes: Int) = File(folder.apply { mkdirs() }, "file").writeBytes(ByteArray(bytes))
        write(File(app.filesDir, "downloads-art"), 1)
        write(File(app.filesDir, "downloads-lyrics"), 20)
        write(File(app.cacheDir, "artwork"), 300)
        write(File(app.cacheDir, "synced-lyrics"), 4_000)
        write(File(app.filesDir, "played-art"), 50_000)
        assertEquals(4_321L, coverAndLyricsBytes(app))
    }
}
