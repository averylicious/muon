package dev.avery.muon

import androidx.media3.common.Player
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PlaybackStateTest {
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
}
