package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WavySeekTest {
    @Test fun flatWhenStill() {
        assertEquals(0f, seekWaveY(13f, 36f, 0.4f, 0f), 0f)
    }

    @Test fun peaksAQuarterWaveAlong() {
        assertEquals(3f, seekWaveY(9f, 36f, 0f, 3f), 1e-4f)
        assertEquals(-3f, seekWaveY(27f, 36f, 0f, 3f), 1e-4f)
    }

    @Test fun rollingAWholeWaveComesBackToTheSameShape() {
        assertEquals(seekWaveY(5f, 36f, 0f, 3f), seekWaveY(5f, 36f, 1f, 3f), 1e-4f)
    }

    @Test fun trackMeshMatchesSeekWaveInLtrAndRtl() {
        val mesh = WavyTrackMesh()
        for (rtl in listOf(false, true)) {
            assertTrue(mesh.build(start = 6f, end = 413f, width = 900f, mid = 30f, wavelength = 96f,
                phase = 0.37f, amplitude = 8f, strokePx = 12f, rtl = rtl, argb = 0xFF336699.toInt()))
            val numVerts = mesh.vertFloatCount / 2
            assertTrue(mesh.colors.size >= mesh.vertFloatCount)
            assertEquals(if (rtl) 894f else 6f, mesh.startX, 1e-3f)
            assertEquals(30f + seekWaveY(6f, 96f, 0.37f, 8f), mesh.startY, 1e-3f)
            assertEquals(if (rtl) 487f else 413f, mesh.endX, 1e-3f)
            assertEquals(30f + seekWaveY(413f, 96f, 0.37f, 8f), mesh.endY, 1e-3f)
            assertEquals(0x00336699, mesh.colors[0])
            assertEquals(0xFF336699.toInt(), mesh.colors[1])
            for (k in 0 until mesh.indexCount) assertTrue(mesh.indices[k].toInt() in 0 until numVerts)
            // Midpoint of the ribbon at an interior sample matches seekWaveY within sub-pixel accuracy.
            val sampleIdx = 100
            val at = 6f + sampleIdx * 2f
            val base = sampleIdx * 8
            val avgY = (mesh.verts[base + 3] + mesh.verts[base + 5]) * 0.5f
            assertEquals(30f + seekWaveY(at, 96f, 0.37f, 8f), avgY, 0.02f)
        }
    }
}
