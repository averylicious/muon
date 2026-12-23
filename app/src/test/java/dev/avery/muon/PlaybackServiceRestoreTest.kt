package dev.avery.muon

import android.os.Looper
import androidx.media3.session.MediaSession
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

/** The real service starting with a stored queue: no audio and no network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackServiceRestoreTest {
    private val file get() = File(RuntimeEnvironment.getApplication().filesDir, "playback-queue.json")
    private val track = TauonTrack(10L, "Title", "Artist", "Album", 200_000L, playable = true, hasLyrics = false)
    private val live = track.mediaItem(ServerEndpoint.parse("http://192.168.1.2:7814"))
    private val saved = SavedEntry(requireNotNull(SavedRef.download(SavedShelf.Phone, "saved/a", "saved/a")), track,
        "http://192.168.1.2:7814", null, SavedCoverage.Full, 1L, ownCover = false).mediaItem()

    @Test fun stoppingBeforeSavedStorageOpensKeepsTheStoredQueue() {
        PersistedQueueStore(file).write(PersistedQueue(listOf(saved, live), index = 1, positionMs = 42_000L))
        val kept = try {
            Robolectric.buildService(StorageStillOpening::class.java).create().destroy()
            requireNotNull(PersistedQueueStore(file).read())
        } finally { opened.complete(Unit) }
        assertEquals(listOf(saved.mediaId, live.mediaId), kept.items.map { it.mediaId })
        assertEquals(42_000L, kept.positionMs)
    }

    @Test fun aLiveQueueComesBackPausedAtOnce() {
        PersistedQueueStore(file).write(PersistedQueue(listOf(live), index = 0, positionMs = 42_000L))
        val controller = Robolectric.buildService(PlaybackService::class.java).create()
        try {
            val session = PlaybackService::class.java.getDeclaredField("session")
                .apply { isAccessible = true }.get(controller.get()) as MediaSession
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(live.mediaId, session.player.currentMediaItem?.mediaId)
            assertEquals(42_000L, session.player.currentPosition)
            assertTrue(!session.player.playWhenReady)
        } finally { controller.destroy() }
        assertNotNull(PersistedQueueStore(file).read())
    }

    class StorageStillOpening : PlaybackService() {
        override suspend fun awaitStorage() = opened.await()
    }

    private companion object { val opened = CompletableDeferred<Unit>() }
}
