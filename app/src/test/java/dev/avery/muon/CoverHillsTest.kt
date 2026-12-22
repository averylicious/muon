package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CoverHillsTest {
    private fun track(title: String, album: String, artist: String = "Ann;Bob", albumArtist: String = "Ann;Bob") =
        TauonTrack(1, title, artist, album, 1000, true, false, albumArtist)

    /** The player's copy of a song spells its credits for reading, and the library's as they are tagged. */
    @Test fun anAlbumsSongsShareItsHillsWhereverTheyShow() {
        val album = coverSeed("Night Drive", "Ann;Bob")
        assertEquals(album, track("One", "Night Drive").coverSeed())
        assertEquals(album, track("Two", " night drive ", artist = "Someone else").coverSeed())
        assertEquals(album, coverSeed("Night Drive", displayCredits("Ann;Bob"), "One"))
    }

    @Test fun songsWithoutAnAlbumEachHaveTheirOwn() {
        assertNotEquals(track("One", "").coverSeed(), track("Two", "").coverSeed())
        assertEquals(coverSeed(null, null), coverSeed("", ""))
    }

    @Test fun likeNamesSpreadOverEveryHillAndTone() {
        val picks = (1..400).map { hillPick(coverSeed("Volume $it", "Ann")) }
        val kinds = HILL_LOBES.size * HILL_CORNERS.size * 3
        assertEquals(kinds, picks.toSet().size)
        assertTrue(picks.groupingBy { it }.eachCount().values.max() < 400 / kinds * 3)
    }

    @Test fun aNegativeSeedStillPicks() {
        for (seed in listOf(Int.MIN_VALUE, -1, 0, Int.MAX_VALUE)) with(hillPick(seed)) {
            assertTrue(lobes in HILL_LOBES.indices && corner in HILL_CORNERS.indices && tone in 0..2)
        }
    }

    @Test fun noLineTouchesTheHill() {
        for (corner in HILL_CORNERS) {
            val trough = hillLineRadius(0, corner.radius) - 2 * 0.07f * corner.radius
            assertTrue(trough - 0.009f > corner.radius)
        }
    }
}
