package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.hypot
import kotlin.math.sin
import kotlin.math.cos

class SongLooksTest {
    private val turns = List(360) { (it * PI / 180).toFloat() }

    @Test fun aSongAtRestKeepsItsRowsCorners() {
        assertEquals(1f, coverEdge(0f, corner = 0.2f, share = 0f), 1e-4f)
        // A rounded corner's own point on the diagonal, from its circle's center.
        val from = 1f - 0.2f
        assertEquals(hypot(from, from) + 0.2f, coverEdge((PI / 4).toFloat(), corner = 0.2f, share = 0f), 1e-4f)
        for (turn in turns) {
            val edge = coverEdge(turn, corner = 0.7f, share = 0f)
            assertTrue(maxOf(edge * sin(turn), edge * cos(turn)) <= 1.0001f)
        }
    }

    @Test fun thePlayingCoverIsTheSameCookieWhateverCornersItHad() {
        for (turn in turns) assertEquals(coverEdge(turn, corner = 0.2f, share = 1f), coverEdge(turn, corner = 0.7f, share = 1f), 1e-4f)
        assertEquals(9, turns.indices.count { i ->
            val edge = coverEdge(turns[i], 0.2f, 1f)
            edge > coverEdge(turns[(i + 359) % 360], 0.2f, 1f) && edge >= coverEdge(turns[(i + 1) % 360], 0.2f, 1f)
        })
    }
}
