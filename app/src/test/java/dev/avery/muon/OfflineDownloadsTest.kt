package dev.avery.muon

import org.junit.Assert.*
import org.junit.Test

class OfflineDownloadsTest {
    @Test fun aDownloadIsKeyedAsThePlayerKeysTheSong() {
        val endpoint = ServerEndpoint.parse("192.168.1.10")
        // TauonTrack.mediaItem sets its media ID to the origin, a slash and the track ID.
        assertEquals("http://192.168.1.10:7814/42", downloadId(endpoint.origin, 42))
    }

    @Test fun theEstimateIsEightyFourKilobitsPerSecond() {
        val fourMinutes = TauonTrack(1, "", "", "", 240_000, true, false)
        val threeMinutes = TauonTrack(2, "", "", "", 180_000, true, false)
        val unknown = TauonTrack(3, "", "", "", 0, true, false)
        assertEquals(0L, downloadEstimate(emptyList()))
        assertEquals(2_520_000L, downloadEstimate(listOf(fourMinutes, unknown)))
        assertEquals(4_410_000L, downloadEstimate(listOf(fourMinutes, threeMinutes)))
    }

    @Test fun theEstimatePreservesFractionalMillisecondsAcrossSongs() {
        fun tracks(vararg durations: Long) = durations.mapIndexed { index, duration ->
            TauonTrack(index.toLong(), "", "", "", duration, true, false)
        }
        assertEquals(0L, downloadEstimate(tracks(0, 0, -1)))
        assertEquals(10L, downloadEstimate(tracks(1)))
        assertEquals(21L, downloadEstimate(tracks(1, 1)))
        assertEquals(10_500L, downloadEstimate(tracks(999, 1)))
        assertEquals(2_520_000L, downloadEstimate(tracks(240_000, -1)))
    }

    @Test fun sizesReadAtAGlance() {
        assertEquals("900 kB", formatBytes(900_000))
        assertEquals("340 MB", formatBytes(340_200_000))
        assertEquals("1.1 GB", formatBytes(1_100_000_000))
    }

    @Test fun aDownloadRemembersItsSongForTheOfflineLibrary() {
        val song = TauonTrack(7, "Hold On (with Georgia Ku)", "ILLENIUM; Georgia Ku", "ASCEND", 235_000, true, false,
            albumArtist = "ILLENIUM", trackNumber = "2/15")
        assertEquals(song, decodeSong(encodeSong(song)))
    }

    @Test fun aRecordThisVersionCannotReadIsLeftOut() {
        assertNull(decodeSong("Hold On".toByteArray()))
        assertNull(decodeSong(ByteArray(0)))
    }
    @Test fun ordinaryRecordsKeepTheirOriginalBytesAndRemainReadable() {
        val song = TauonTrack(7, "Song", "Artist", "Album", 235000, true, false, "Album Artist", "2/15")
        val old = listOf("muon-song-1", "7", "Song", "Artist", "Album", "Album Artist", "235000", "2/15")
            .joinToString("\u0000").toByteArray(Charsets.UTF_8)
        assertArrayEquals(old, encodeSong(song))
        assertEquals(song, decodeSong(old))
    }

    @Test fun nulInAnyTextFieldRoundTripsWithoutChangingOtherMetadata() {
        val song = TauonTrack(7, "Song", "Artist", "Album", 235000, true, false, "Album Artist", "2/15")
        val variants = listOf(song.copy(title = "Song\u0000other"), song.copy(artist = "Artist\u0000other"),
            song.copy(album = "Album\u0000other"), song.copy(albumArtist = "Album Artist\u0000other"),
            song.copy(trackNumber = "2\u0000/15"))
        variants.forEach { actual ->
            assertEquals("muon-song-2", String(encodeSong(actual), Charsets.UTF_8).substringBefore('\u0000'))
            assertEquals(actual, decodeSong(encodeSong(actual)))
        }
    }

    @Test fun escapedUnicodeEmptyTextAndLiteralBase64ArePreserved() {
        val song = TauonTrack(7, "Björk\u0000宇多田ヒカル🎵", "", "U29uZw==", 0, true, false, "", "")
        assertEquals(song, decodeSong(encodeSong(song)))
    }

    @Test fun malformedEscapedAndUnknownRecordsAreIgnored() {
        fun record(version: String, title: String) = listOf(version, "7", title, "", "", "", "0", "")
            .joinToString("\u0000").toByteArray(Charsets.UTF_8)
        assertNull(decodeSong(record("muon-song-2", "%%%")))
        assertNull(decodeSong(record("muon-song-3", "")))
        assertNull(decodeSong(listOf("muon-song-1", "7", "Old\u0000ambiguous", "", "", "", "0", "")
            .joinToString("\u0000").toByteArray(Charsets.UTF_8)))
    }

}
