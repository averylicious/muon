package dev.avery.muon

import org.junit.Assert.*
import org.junit.Test

class ArtistPageTest {
    private fun track(id: Long, artist: String = "A") = TauonTrack(id, "Song $id", artist, "Album", 200_000, true, false)
    private fun album(title: String, vararg tracks: TauonTrack) = LibraryAlbum("album:$title", title, "X", tracks.toList())

    @Test fun theArtistsAlbumsAreThoseHoldingTheirSongsNewestFirst() {
        val mine = listOf(track(1), track(5), track(9))
        val artist = LibraryArtist("artist:a", "A", mine)
        val albums = listOf(
            album("Debut", mine[0], track(2, "B")),
            album("Someone else's", track(3, "B"), track(4, "B")),
            album("Guest spot", track(8, "C"), mine[2]),
            album("Second", mine[1]),
        )
        assertEquals(listOf("Guest spot", "Second", "Debut"), artistAlbums(artist, albums).map { it.title })
    }

    @Test fun anArtistWithNoAlbumsHasAnEmptyRow() {
        assertEquals(emptyList<LibraryAlbum>(), artistAlbums(LibraryArtist("artist:a", "A", listOf(track(1))), emptyList()))
    }

    @Test fun theSummaryCountsAlbumsThenSongs() {
        assertEquals("1 album, 14 songs", artistSummary(1, 14))
        assertEquals("3 albums, 1 song", artistSummary(3, 1))
        assertEquals("2 songs", artistSummary(0, 2))
    }

    @Test fun anAlbumOpenedFromAnArtistIsALevelBelowIt() {
        val artist = libraryPage(null, true, "artist:a")
        val album = libraryPage(null, true, "artist:a", albumPage = true, albumKey = "album:x")
        assertEquals(LibraryPage.Album("album:x", fromArtist = "artist:a"), album)
        assertEquals(LibraryMotion.Forward, libraryMotion(artist, album))
        assertEquals(LibraryMotion.Back, libraryMotion(album, artist))
        // The same album from the Albums grid is one level down, and keeps its page identity.
        val fromGrid = libraryPage(null, false, null, albumPage = true, albumKey = "album:x")
        assertEquals(LibraryPage.Album("album:x"), fromGrid)
        assertEquals(album.key, fromGrid.key)
        assertEquals(LibraryMotion.Back, libraryMotion(fromGrid, LibraryPage.Top))
    }

    @Test fun thePictureRunsOffTheTopCornerAndTheNameStandsClearBelowIt() {
        for ((width, above) in listOf(360f to 24f, 412f to 48f, 800f to 24f)) {
            val corner = cornerPicture(width, above)
            assertTrue(corner.top < -above)
            assertTrue(corner.past > 0f)
            // Its start edge leaves room for Back, and the name begins under its lowest point.
            assertTrue(width + corner.past - corner.side > 56f)
            assertTrue(corner.nameTop > corner.top + corner.side)
        }
    }

    @Test fun theStatusBarDoesNotMoveThePictureInTheWindow() {
        val low = cornerPicture(412f, 24f)
        val high = cornerPicture(412f, 48f)
        assertEquals(low.top + 24f, high.top + 48f, 0.01f)
        assertEquals(low.side, high.side, 0f)
    }

    @Test fun searchsHeaderCountsWhatIsKnownSoFar() {
        assertEquals("959 songs, 890 albums, 1141 artists", libraryCounts(959, 890, 1141))
        assertEquals("1 song", libraryCounts(1, null, null))
        assertNull(libraryCounts(0, 0, 0))
    }
}
