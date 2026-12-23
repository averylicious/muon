package dev.avery.muon

import org.junit.Assert.*
import org.junit.Test

class SearchCollectionTest {
    private fun songs(n: Int) = List(n) { TauonTrack(it.toLong(), "Song $it", "", "", 1, true, false) }
    private fun artist(name: String, songs: Int) = LibraryArtist("artist:${name.lowercase()}", name, songs(songs))
    private fun album(title: String, artist: String) = LibraryAlbum("album:$title:$artist", title, artist, songs(1))

    @Test fun artistsStartingWithTheQueryComeFirstThenTheBiggest() {
        val artists = listOf(artist("Seven Lions", 3), artist("Illenium", 40), artist("Dillon Francis", 9), artist("Illuminate", 1))
        assertEquals(listOf("Illenium", "Illuminate", "Dillon Francis"), searchArtists(artists, "ill").map { it.name })
    }

    @Test fun artistMatchesAreCappedAndIgnoreBlankQueries() {
        val artists = List(10) { artist("Band $it", it) }
        assertEquals(SEARCH_ARTIST_LIMIT, searchArtists(artists, "band").size)
        assertEquals(emptyList<LibraryArtist>(), searchArtists(artists, "  "))
    }

    @Test fun albumsMatchOnTitleOrArtistWithTitlesStartingWithTheQueryFirst() {
        val albums = listOf(album("Fallen Embers", "ILLENIUM"), album("Ascend", "ILLENIUM"), album("Ascension", "Someone"), album("Other", "X"))
        assertEquals(listOf("Ascend", "Ascension"), searchAlbums(albums, "ascen").map { it.title })
        assertEquals(listOf("Fallen Embers", "Ascend"), searchAlbums(albums, "illenium").map { it.title })
        assertEquals(emptyList<LibraryAlbum>(), searchAlbums(albums, ""))
    }

    @Test fun closenessGoesFromTheSameWordsToTheStartOfALaterOne() {
        assertEquals(listOf(4, 3, 2, 1, 0, 0), listOf("Faded", "Faded (Remix)", "Fadedness", "I'm Faded", "Unfaded", "Other").map { searchCloseness(it, "faded") })
        assertEquals(1, searchCloseness("Unsaid, said", "said"))
        assertEquals(0, searchCloseness("Faded", " "))
    }

    private fun song(title: String) = TauonTrack(99, title, "Someone", "", 1, true, false)

    @Test fun theBestMatchIsTheClosestAndAnArtistWhenEquallyClose() {
        val zedd = artist("Zedd", 4)
        assertEquals(SearchMatch.Artist(zedd), bestMatch("zedd", listOf(zedd), listOf(album("Zedd", "Zedd")), listOf(song("Zedd"))))
        assertEquals(SearchMatch.Song(song("Stay")), bestMatch("stay", listOf(artist("Stay Lucid", 9)), emptyList(), listOf(song("Stay the Night"), song("Stay"))))
    }

    @Test fun anAlbumOfOneSongGivesWayToTheSong() {
        val single = album("Faded", "Alan Walker")
        val long = LibraryAlbum("album:faded", "Faded", "Alan Walker", songs(3))
        assertEquals(SearchMatch.Song(song("Faded")), bestMatch("faded", emptyList(), listOf(single), listOf(song("Faded"))))
        assertEquals(SearchMatch.Album(long), bestMatch("faded", emptyList(), listOf(long), listOf(song("Faded"))))
    }

    @Test fun aLaterWordLeadsOnlyWhenItIsTheOnlyOne() {
        assertNull(bestMatch("remix", emptyList(), emptyList(), listOf(song("Stay (Remix)"), song("Hydroplane (Remix)"))))
        assertEquals(SearchMatch.Song(song("Stay (Remix)")), bestMatch("remix", emptyList(), emptyList(), listOf(song("Stay (Remix)"), song("Other"))))
        val garrix = artist("Martin Garrix", 42)
        assertEquals(SearchMatch.Artist(garrix), bestMatch("garrix", listOf(garrix), emptyList(), listOf(song("Animals (Garrix Edit)"), song("Lions (Garrix Edit)"))))
    }

    @Test fun nothingLeadsWhenNoWordStartsWithTheQuery() {
        assertNull(bestMatch("ade", listOf(artist("Fader", 1)), emptyList(), listOf(song("Faded"))))
        assertNull(bestMatch("", emptyList(), emptyList(), emptyList()))
    }
}
