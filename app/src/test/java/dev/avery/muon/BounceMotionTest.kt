package dev.avery.muon

import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.VectorConverter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class BounceMotionTest {
    private val bounces = listOf(0f, 0.6f, 0.9f, 1f)

    /** The art's own clock and the tabs' droplet must be the same spring. */
    @Test fun theArtMovesAsTheDropletDoes() {
        for (bounce in bounces) {
            val droplet = motionBounce<Float>(bounce).vectorize(Float.VectorConverter)
            for (ms in 0..800 step 20) {
                val at = droplet.getValueFromNanos(ms * 1_000_000L, AnimationVector1D(0f), AnimationVector1D(1f), AnimationVector1D(0f)).value
                assertEquals("bounce $bounce at $ms ms", at, bounceTravel(ms / 1000f, bounce), 0.005f)
            }
        }
    }

    @Test fun itHasSettledWhenItIsCalledDone() {
        for (bounce in bounces) for (n in 0..50)
            assertEquals(1f, bounceTravel(bounceSeconds(bounce) + n * 0.01f, bounce), 0.0015f)
    }

    @Test fun onlyBounceSwingsPast() {
        val furthest = { bounce: Float -> (0..200).maxOf { bounceTravel(it * 0.005f, bounce) } }
        assertTrue(furthest(0f) <= 1f)
        assertTrue(furthest(0.9f) in 1.1f..1.25f)
    }
}
