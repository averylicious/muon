@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import androidx.media3.exoplayer.offline.Download
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OfflineSearchTest {
    // Every copy claims the same track number, as Tauon may reuse one.
    private fun copy(id: String, title: String?, artist: String = "Artist", album: String = "Album", added: Long = 0L, cover: Boolean = false) =
        SavedEntry(requireNotNull(SavedRef.download(SavedShelf.Phone, id, id)),
            title?.let { TauonTrack(1, it, artist, album, 1000, true, false) }, null, Download.STATE_COMPLETED,
            SavedCoverage.Full, 10L, cover, addedMs = added)

    private val items = listOf(copy("c", "Stay", "Zedd", "Stay", added = 3, cover = true), copy("a", "Clarity", "Zedd", "Clarity", added = 1),
        copy("b", "Animals", "Martin Garrix", "Gold", added = 2, cover = true))
    private val catalog = savedCatalog(items)

    @Test fun eachTrackLeadsBackToItsOwnCopyAndCover() {
        assertEquals(listOf("a", "b", "c"), catalog.copies.map { it.ref.requestId })
        for (track in catalog.tracks) assertEquals(track.title, catalog.copiesOf(listOf(track)).single().title())
        assertEquals(listOf(null, savedArtUrl("b"), savedArtUrl("c")), catalog.tracks.map(catalog::cover))
    }

    @Test fun aSearchFindsArtistsAlbumsAndSongsAmongTheCopies() {
        val found = findSaved(catalog, " zedd ")
        assertEquals("zedd", found.completed)
        assertEquals("Zedd", (found.best as SearchMatch.Artist).artist.name)
        assertEquals("in the order shown", listOf("Clarity", "Stay"), found.songs.map { it.title() })
        assertEquals(setOf("Clarity", "Stay"), found.catalog.copiesOf((found.best as SearchMatch.Artist).artist.tracks).map { it.title() }.toSet())
    }

    @Test fun aSongFoundIsTheCopyItNames() {
        val best = findSaved(catalog, "animals").best as SearchMatch.Song
        assertEquals("b", catalog.copiesOf(listOf(best.track)).single().ref.requestId)
    }

    @Test fun nothingFoundIsEmptyAndACopyWithoutTagsStillHasATitle() {
        val none = findSaved(catalog, "zzqxv")
        assertNull(none.best)
        assertTrue(none.songs.isEmpty() && none.artists.isEmpty() && none.albums.isEmpty())
        val bare = savedCatalog(listOf(copy("x", null)))
        assertEquals(bare.copies.single().title(), bare.tracks.single().title)
    }

    @Test fun theNoteKeepsItsFewWordsUnlessThereIsMoreToSay() {
        assertEquals("Tauon isn't answering", offlineReason(null))
        assertEquals("Tauon isn't answering", offlineReason(OFFLINE_NOTE))
        assertEquals("The library is too large.", offlineReason("The library is too large."))
    }
}
