package dev.avery.muon

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkedTest {
    @Test fun aKeptListIsOutdatedOnceItsSongsAreAnotherList() {
        val songs = listOf("a", "b").toMutableList()
        val worked = Worked(listOf(songs, SongOrder.Added, null), "sorted")
        assertTrue(worked.madeFrom(listOf(songs, SongOrder.Added, null)))
        assertFalse("equal songs, but read again", worked.madeFrom(listOf(songs.toList(), SongOrder.Added, null)))
        assertFalse(worked.madeFrom(listOf(songs, SongOrder.Title, null)))
    }
}
