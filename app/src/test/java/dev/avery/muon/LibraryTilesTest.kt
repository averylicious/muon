package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class LibraryTilesTest {
    private fun kinds(count: Int, columns: Int) = mixedRows(List(count) { it }, columns).map { it.kind to it.items.size }

    @Test fun bigAlbumsAlternateSidesWithAPlainRowBetween() {
        assertEquals(listOf(TileRowKind.BigStart to 3, TileRowKind.Plain to 3, TileRowKind.BigEnd to 3, TileRowKind.Plain to 3,
            TileRowKind.BigStart to 3), kinds(15, 3))
        assertEquals(listOf(TileRowKind.BigStart to 5, TileRowKind.Plain to 4, TileRowKind.BigEnd to 5), kinds(14, 4))
        assertEquals("two across, a big one has the row", listOf(TileRowKind.BigStart to 1, TileRowKind.Plain to 2), kinds(3, 2))
    }

    @Test fun everyAlbumAppearsOnceInOrderAndNoBigRowHasHoles() {
        for (columns in 2..7) for (count in 0..40) {
            val rows = mixedRows(List(count) { it }, columns)
            assertEquals(List(count) { it }, rows.flatMap { it.items })
            assertTrue(rows.all { if (it.kind == TileRowKind.Plain) it.items.size in 1..columns else it.items.size == bigRowSize(columns) })
            assertTrue("only the last rows may be short", rows.dropLast(2).none { it.kind == TileRowKind.Plain && it.items.size < columns })
        }
    }

    @Test fun phonesGetTheDrawnColumnsAndLargeTextGetsFewer() {
        for (width in listOf(360f, 393f, 412f)) {
            assertEquals(ArtistColumns(2, 3, 4), artistColumns(width - 10, 1f))
            assertEquals(3, albumColumns(width - 10, 1f))
            assertEquals(3, albumColumns(width - 10, 1.3f))
            assertEquals(2, albumColumns(width - 10, 2f))
            assertEquals(2, playlistColumns(width - 12, 1.3f))
            assertEquals(1, playlistColumns(width - 12, 2f))
        }
        assertEquals(ArtistColumns(2, 2, 2), artistColumns(383f, 2f))
        assertTrue(albumColumns(840f, 1f) > 3)
    }

    @Test fun onlyTheRankedOrderHasAPodium() {
        val columns = ArtistColumns(2, 3, 4)
        assertEquals(listOf(2, 3, 4, 4, 1), artistTiers(List(14) { it }, podium = true, columns).map { it.size })
        assertEquals(listOf(3, 3, 1), artistTiers(List(7) { it }, podium = false, columns).map { it.size })
        assertEquals(listOf(listOf(0)), artistTiers(listOf(0), podium = true, columns))
        assertEquals(List(14) { it }, artistTiers(List(14) { it }, podium = true, columns).flatten())
    }

    @Test fun aRowIsFoundByAnyItemItHolds() {
        val starts = rowStarts(listOf(3, 3, 5))
        assertEquals(listOf(0, 3, 6), starts.toList())
        assertEquals(listOf(0, 0, 0, 1, 1, 1, 2, 2), (0..7).map(starts::rowOf))
        assertEquals(0, rowStarts(emptyList()).rowOf(4))
    }
}
