package dev.avery.muon

import androidx.media3.common.C
import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackStateTest {
    @Test fun aSongNotLoadedYetShowsTheLengthTheLibraryLists() {
        assertEquals(226_000, shownDuration(C.TIME_UNSET, 226_000))
        assertEquals("the stream knows better", 225_480, shownDuration(225_480, 226_000))
        assertEquals(0, shownDuration(C.TIME_UNSET, null))
        assertEquals(0, shownDuration(0, -1))
    }

    @Test fun playbackActiveStaysTrueThroughBufferingWhenPlayWhenReady() {
        assertTrue(playbackActive(true, Player.STATE_READY, Player.PLAYBACK_SUPPRESSION_REASON_NONE))
        assertTrue(playbackActive(true, Player.STATE_BUFFERING, Player.PLAYBACK_SUPPRESSION_REASON_NONE))
    }

    @Test fun playbackActiveIsFalseWhenPausedIdleEndedOrSuppressed() {
        assertFalse(playbackActive(false, Player.STATE_READY, Player.PLAYBACK_SUPPRESSION_REASON_NONE))
        assertFalse(playbackActive(false, Player.STATE_BUFFERING, Player.PLAYBACK_SUPPRESSION_REASON_NONE))
        assertFalse(playbackActive(true, Player.STATE_IDLE, Player.PLAYBACK_SUPPRESSION_REASON_NONE))
        assertFalse(playbackActive(true, Player.STATE_ENDED, Player.PLAYBACK_SUPPRESSION_REASON_NONE))
        assertFalse(playbackActive(true, Player.STATE_READY, Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS))
        assertFalse(playbackActive(true, Player.STATE_BUFFERING, Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS))
    }

    @Test fun movingFlattensOnlyWhenPausedOrStalled() {
        assertTrue(PlaybackUi(playing = true, buffering = false, stalled = false).moving)
        assertTrue(PlaybackUi(playing = true, buffering = true, stalled = false).moving)
        assertFalse(PlaybackUi(playing = true, buffering = true, stalled = true).moving)
        assertFalse(PlaybackUi(playing = false, buffering = false, stalled = false).moving)
        assertFalse(PlaybackUi(playing = false, buffering = true, stalled = true).moving)
    }

    @Test fun withoutPlayStateIsEqualAcrossPlayAndPauseButNotAcrossSongs() {
        val playing = PlaybackUi(playing = true, duration = 1_000, occurrenceKey = "a")
        val paused = playing.copy(playing = false)
        val stalled = playing.copy(stalled = true)
        assertEquals(playing.withoutPlayState(), paused.withoutPlayState())
        assertEquals(playing.withoutPlayState(), stalled.withoutPlayState())
        assertFalse(playing.withoutPlayState().moving)
        assertNotEquals(playing.withoutPlayState(), playing.copy(occurrenceKey = "b").withoutPlayState())
        assertNotEquals(playing.withoutPlayState(), playing.copy(shuffle = true).withoutPlayState())
    }

    @Test fun miniPlayerFreezesOnlyWhenNowPlayingFullyCoversIt() {
        assertTrue(miniPlayerFrozen(playerShown = true, sheetPosition = 0f))
        assertTrue(miniPlayerFrozen(playerShown = true, sheetPosition = -0.01f))
        assertFalse(miniPlayerFrozen(playerShown = true, sheetPosition = 0.05f))
        assertFalse(miniPlayerFrozen(playerShown = true, sheetPosition = 1f))
        assertFalse(miniPlayerFrozen(playerShown = false, sheetPosition = 0f))
    }
}
