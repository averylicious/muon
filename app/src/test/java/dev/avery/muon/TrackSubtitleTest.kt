package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Test

class TrackSubtitleTest {
    @Test fun aFullyTaggedTrackReadsArtistThenAlbum() {
        assertEquals("Ahrix · Nova", trackSubtitle("Ahrix", "Nova", playable = true))
    }

    @Test fun aMissingTagTakesItsSeparatorWithIt() {
        assertEquals("Ahrix", trackSubtitle("Ahrix", "", playable = true))
        assertEquals("Nova", trackSubtitle("", "Nova", playable = true))
    }

    /** Never a solitary separator dot. */
    @Test fun anUntaggedTrackHasNoSecondLineAtAll() {
        assertEquals("", trackSubtitle("", "", playable = true))
        assertEquals("", trackSubtitle("   ", "\n\t", playable = true))
    }

    @Test fun whitespaceCountsAsMissing() {
        assertEquals("Ahrix", trackSubtitle("  Ahrix  ", "   ", playable = true))
    }

    @Test fun anUnstreamableTrackSaysSoAndKeepsItsArtist() {
        assertEquals("Can't stream · Ahrix",
            trackSubtitle("Ahrix", "Nova", playable = false))
    }

    /** With no artist either, the reason stands alone rather than trailing a separator. */
    @Test fun anUnstreamableUntaggedTrackStillExplainsItself() {
        assertEquals("Can't stream", trackSubtitle("", "", playable = false))
        assertEquals("Can't stream", trackSubtitle(" ", "Nova", playable = false))
    }
}
