package dev.avery.muon

import android.app.Application
import android.os.Looper
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.AbstractApplier
import androidx.compose.runtime.BroadcastFrameClock
import androidx.compose.runtime.Composition
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Recomposer
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewModelScope
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.offline.Download
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PlaybackActionsTest {
    private object NoNodes : AbstractApplier<Unit>(Unit) {
        override fun insertTopDown(index: Int, instance: Unit) = Unit
        override fun insertBottomUp(index: Int, instance: Unit) = Unit
        override fun remove(index: Int, count: Int) = Unit
        override fun move(from: Int, to: Int, count: Int) = Unit
        override fun onClear() = Unit
    }

    @Test fun savedCopiesPlayWhenThePlayerConnectsAfterTheFirstComposition() {
        val app: Application = RuntimeEnvironment.getApplication()
        val native = ExoPlayer.Builder(app).build()
        val session = MediaSession.Builder(app, native)
            .setCallback(PlaybackSessionCallback(shufflePlayer = native)).build()
        val model = LibraryModel(app)
        val clock = BroadcastFrameClock()
        val scope = CoroutineScope(Dispatchers.Main.immediate + clock)
        val recomposer = Recomposer(scope.coroutineContext)
        val composition = Composition(NoNodes, recomposer)
        var controller: MediaController? = null
        try {
            scope.launch { recomposer.runRecomposeAndApplyChanges() }
            val notices = QueueNotices(scope, SnackbarHostState())
            var player by mutableStateOf<MediaController?>(null)
            lateinit var latest: PlaybackActions
            composition.setContent {
                CompositionLocalProvider(LocalContext provides app) {
                    latest = rememberPlaybackActions(model, player, emptyList(), notices)
                }
            }
            val beforeConnecting = latest

            val connection = MediaController.Builder(app, session.token).buildAsync()
            pump { connection.isDone }
            val connected = connection.get(1, TimeUnit.SECONDS).also { controller = it }
            player = connected
            pump {
                Snapshot.sendApplyNotifications()
                clock.sendFrame(System.nanoTime())
                latest !== beforeConnecting
            }

            val first = entry("saved/a")
            val second = entry("saved/b")
            for (actions in listOf(latest, beforeConnecting)) {
                connected.clearMediaItems()
                actions.playSaved(listOf(first, second), second)
                assertEquals(2, connected.mediaItemCount)
                assertEquals(second.ref.handle, connected.currentMediaItem?.mediaId)

                connected.clearMediaItems()
                actions.playAllSaved(listOf(first, second), false)
                assertEquals(2, connected.mediaItemCount)
                assertEquals(first.ref.handle, connected.currentMediaItem?.mediaId)
            }
        } finally {
            composition.dispose()
            recomposer.cancel()
            scope.cancel()
            model.viewModelScope.cancel()
            controller?.release()
            session.release()
            native.release()
        }
    }

    private fun entry(id: String) = SavedEntry(requireNotNull(SavedRef.download(SavedShelf.Phone, id, id)),
        TauonTrack(42, "Song", "Artist", "Album", 1000, true, false), "http://127.0.0.1:7814",
        Download.STATE_COMPLETED, SavedCoverage.Full, 4, false)

    private fun pump(done: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(1)
        } while (System.nanoTime() < until)
        fail("The controller or composition did not settle")
    }
}
