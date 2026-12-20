package dev.avery.muon

import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.session.MediaSession
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** The real service and player with a queued but unprepared song: no audio, network or saved storage. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackServiceLoudnessTest {
    @Test fun choosingALevelMovesTheCurrentSongsVolumeWithoutATrackChange() {
        val saved = SavedRef.download(SavedShelf.Phone, "saved-request", "saved-key")!!.handle
        val prefs = RuntimeEnvironment.getApplication()
            .getSharedPreferences(ReplayGainSettings.FILE, Context.MODE_PRIVATE)
        prefs.edit().clear().putBoolean(ReplayGainSettings.KEY_ENABLED, true).putFloat("gain:$saved", -12f).commit()
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        try {
            val session = PlaybackService::class.java.getDeclaredField("session")
                .apply { isAccessible = true }.get(controller.get()) as MediaSession
            val player = session.player
            player.setMediaItem(MediaItem.Builder().setMediaId(saved).setUri(Uri.parse(saved)).build())
            fun assertVolume(gainDb: Float) {
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(volumeForGain(gainDb), player.volume, 0.00001f)
            }
            assertVolume(-5f)
            val ui = ReplayGainSettings(prefs)
            ui.chooseTarget(LoudnessTarget.Quiet)
            assertVolume(-12f)
            ui.chooseTarget(LoudnessTarget.Normal)
            assertVolume(-8f)
            ui.choose(false)
            assertVolume(0f)
        } finally { controller.destroy() }
    }
}
