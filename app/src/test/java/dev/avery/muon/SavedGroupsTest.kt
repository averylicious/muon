@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import androidx.media3.exoplayer.offline.Download
import java.util.Locale
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SavedGroupsTest {
    private val collator = libraryCollator(Locale.US)

    // Every copy claims the same track number, as Tauon may reuse one.
    private fun copy(id: String, title: String?, artist: String = "Artist", album: String = "Album", added: Long = 0L, cover: Boolean = false) =
        SavedEntry(requireNotNull(SavedRef.download(SavedShelf.Phone, id, id)),
            title?.let { TauonTrack(1, it, artist, album, 1000, true, false) }, null, Download.STATE_COMPLETED,
            SavedCoverage.Full, 10L, cover, addedMs = added)

    private fun group(items: List<SavedEntry>, albums: AlbumOrder = AlbumOrder.Title, artists: ArtistOrder = ArtistOrder.MostSongs): SavedGroups {
        val catalog = savedCatalog(items)
        return SavedGroups(sortSavedAlbums(catalog, albums, collator), sortSavedArtists(catalog, artists, collator))
    }

    private fun titles(group: SavedGroup) = group.copies.map { it.title() }

    @Test fun copiesUnderOneTrackNumberAllStay() {
        val groups = group(listOf(copy("a", "Same"), copy("b", "Same"), copy("c", "Other")))
        assertEquals(listOf("Same", "Same", "Other"), titles(groups.albums.single()))
        assertEquals(3, groups.artists.single().copies.size)
    }

    @Test fun anAlbumKeepsTheOrderItWasSavedIn() {
        val groups = group(listOf(copy("z", "Third", added = 3), copy("a", "First", added = 1), copy("m", "Second", added = 2)))
        assertEquals(listOf("First", "Second", "Third"), titles(groups.albums.single()))
    }

    @Test fun recentlyAddedPutsTheAlbumSavedLastFirst() {
        val items = listOf(copy("a", "One", album = "Alpha", added = 9), copy("b", "Two", album = "Beta", added = 1))
        assertEquals(listOf("Alpha", "Beta"), group(items, AlbumOrder.Added).albums.map { it.name })
        assertEquals(listOf("Alpha", "Beta"), group(items, AlbumOrder.Title).albums.map { it.name })
        assertEquals(listOf("Beta", "Alpha"), group(items.map { it.copy(addedMs = 10 - it.addedMs) }, AlbumOrder.Added).albums.map { it.name })
    }

    @Test fun eachCreditedArtistGetsTheCopy() {
        val groups = group(listOf(copy("a", "Duet", artist = "Ann; Bob"), copy("b", "Solo", artist = "Bob")))
        assertEquals(listOf("Bob" to 2, "Ann" to 1), groups.artists.map { it.name to it.copies.size })
    }

    @Test fun anArtistShowsOneNewestCoverFromEachAlbum() {
        val artist = group(listOf(copy("a", "One", album = "Old", added = 1, cover = true), copy("b", "Two", album = "New", added = 2, cover = true),
            copy("c", "Three", album = "New", added = 3, cover = true), copy("d", "Four", album = "Bare", added = 4))).artists.single()
        assertEquals(listOf(savedArtUrl("c"), savedArtUrl("a")), artist.covers(4))
        assertEquals(listOf(savedArtUrl("c")), artist.covers(1))
    }

    @Test fun aCopyWithoutTagsIsStillListed() {
        val groups = group(listOf(copy("a", null)))
        assertEquals("", groups.albums.single().name)
        assertEquals("", groups.artists.single().name)
        assertTrue(groups.artists.single().playable)
    }

    @Test fun aKeyFindsItsAlbumOrArtist() {
        val groups = group(listOf(copy("a", "One")))
        for (wanted in groups.albums + groups.artists) assertEquals(wanted, groups.find(wanted.key))
        assertTrue(isArtistGroup(groups.artists.single().key))
        assertEquals(false, isArtistGroup(groups.albums.single().key))
        assertNull(groups.find("album:gone"))
        assertNull(groups.find(null))
    }

    @Test fun playlistsShowSongsOffline() {
        assertEquals(LibraryView.Songs, offlineView(LibraryView.Playlists))
        for (view in OFFLINE_VIEWS) assertEquals(view, offlineView(view))
    }

    @Test fun theHeaderCountsWhatIsHere() {
        assertEquals("126 songs saved", savedSubtitle(126, away = false, cardOut = false))
        assertEquals("Offline · 1 song saved", savedSubtitle(1, away = true, cardOut = false))
        assertEquals("Offline · 94 songs on this phone", savedSubtitle(94, away = true, cardOut = true))
    }
}
