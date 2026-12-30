package dev.avery.muon

import android.os.Looper
import androidx.media3.common.Player
import androidx.media3.session.MediaSession
import kotlinx.coroutines.CompletableDeferred
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import java.io.File
import java.util.concurrent.TimeUnit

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

    @Test fun aCardThatIsOutKeepsItsSongsQueued() {
        val card = SavedEntry(requireNotNull(SavedRef.download(SavedShelf.Card, "saved/b", "saved/b")), track,
            "http://192.168.1.2:7814", null, SavedCoverage.Full, 1L, ownCover = false).mediaItem()
        PersistedQueueStore(file).write(PersistedQueue(listOf(saved, card), index = 1, positionMs = 42_000L))
        withPlayer(StorageOpen::class.java) { player ->
            pump("the stored queue") { player.mediaItemCount > 0 }
            assertEquals(card.mediaId, player.currentMediaItem?.mediaId)
            assertEquals(42_000L, player.currentPosition)
        }
        // The phone's copy is gone for good, so it is the only one dropped.
        assertEquals(listOf(card.mediaId), PersistedQueueStore(file).read()?.items?.map { it.mediaId })
    }

    @Test fun aShuffledQueueComesBackInTheSameOrder() {
        val songs = (1L..12L).map { track.copy(id = it).mediaItem(ServerEndpoint.parse("http://192.168.1.2:7814")) }
        var before = emptyList<Int>()
        withPlayer(StorageOpen::class.java) { player ->
            player.setMediaItems(songs, 4, 0L)
            player.shuffleModeEnabled = true
            player.seekToNextMediaItem()
            before = queueShuffledOrder(player)
            assertEquals(12, before.size)
        }
        repeat(2) {
            withPlayer(StorageOpen::class.java) { player ->
                assertTrue(player.shuffleModeEnabled)
                assertEquals(before, queueShuffledOrder(player))
                assertEquals(before[1], player.currentMediaItemIndex)
            }
        }
    }

    @Test fun anOrderDrawnOnReturnIsStoredAtOnce() {
        withPlayer(StorageOpen::class.java) { it.shuffleModeEnabled = true }
        val songs = (1L..12L).map { track.copy(id = it).mediaItem(ServerEndpoint.parse("http://192.168.1.2:7814")) }
        PersistedQueueStore(file).write(PersistedQueue(songs, index = 0, positionMs = 0L))
        withPlayer(StorageOpen::class.java) { player ->
            pump("the stored order") { PersistedQueueStore(file).read()?.places != null }
            val places = requireNotNull(PersistedQueueStore(file).read()?.places)
            assertEquals(queueShuffledOrder(player), songs.indices.sortedBy(places::get))
        }
    }

    @Test fun nextPlaysOnAfterASongThatCouldNotPlay() = withPlayer(StorageOpen::class.java) { player ->
        player.setMediaItems(listOf(saved, live))
        player.prepare(); player.play()
        pump("the missing copy's error") { player.playerError != null }
        assertEquals(Player.STATE_IDLE, player.playbackState)
        player.seekToNextMediaItem()
        pump("the next song") { player.playbackState != Player.STATE_IDLE }
        assertEquals(live.mediaId, player.currentMediaItem?.mediaId)
        assertTrue(player.playWhenReady)
    }

    private fun withPlayer(service: Class<out PlaybackService>, use: (Player) -> Unit) {
        val controller = Robolectric.buildService(service).create()
        try {
            val session = PlaybackService::class.java.getDeclaredField("session")
                .apply { isAccessible = true }.get(controller.get()) as MediaSession
            use(session.player)
        } finally { controller.destroy() }
    }

    private fun pump(what: String, done: () -> Boolean) {
        val until = System.nanoTime() + 20_000_000_000L
        while (System.nanoTime() < until) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(5)
            // The player's own retry waits run on Robolectric's clock.
            ShadowSystemClock.advanceBy(20, TimeUnit.MILLISECONDS)
        }
        fail("No $what")
    }

    class StorageOpen : PlaybackService() {
        override suspend fun awaitStorage() = Unit
    }

    class StorageStillOpening : PlaybackService() {
        override suspend fun awaitStorage() = opened.await()
    }

    private companion object { val opened = CompletableDeferred<Unit>() }
}
