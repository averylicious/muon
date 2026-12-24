package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaylistPageTest {
    @Test fun theWallShowsEveryCoverBeforeRepeatingOne() {
        assertEquals((0..11).toList(), wallRow(12, 6, 0) + wallRow(12, 6, 1))
    }

    @Test fun noCoverEverStandsBesideOrUnderItself() {
        for (covers in 2..12) for (places in 5..12) {
            val rows = (0..3).map { wallRow(covers, places, it) }
            rows.forEach { row ->
                assertTrue(row.size >= places)
                (row + row.first()).zipWithNext { a, b -> assertNotEquals("$covers covers, $places places", a, b) }
            }
            rows.zipWithNext { a, b -> assertNotEquals("$covers covers, $places places", a.first(), b.first()) }
        }
    }

    @Test fun oneCoverStillFillsTheWall() {
        assertEquals(List(6) { 0 }, wallRow(1, 6, 2))
        assertEquals(emptyList<Int>(), wallRow(0, 6, 0))
    }
}
