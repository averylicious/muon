package dev.avery.muon

import androidx.compose.ui.unit.IntRect
import org.junit.Assert.assertEquals
import org.junit.Test

class ArtworkCropTest {
    @Test fun aSquarePictureInASquareCoverKeepsAllOfIt() {
        assertEquals(IntRect(0, 0, 256, 256), centerCrop(256, 256, 137, 137))
    }

    @Test fun aWidePictureLosesItsSidesEvenly() {
        assertEquals(IntRect(50, 0, 150, 100), centerCrop(200, 100, 50, 50))
    }

    @Test fun aTallPictureLosesItsTopAndBottomEvenly() {
        assertEquals(IntRect(0, 100, 100, 200), centerCrop(100, 300, 60, 60))
    }

    @Test fun aWideCoverCropsASquarePictureTopAndBottom() {
        assertEquals(IntRect(0, 64, 256, 192), centerCrop(256, 256, 200, 100))
    }

    @Test fun nothingToDrawIntoKeepsThePictureWhole() {
        assertEquals(IntRect(0, 0, 40, 30), centerCrop(40, 30, 0, 0))
    }
}
