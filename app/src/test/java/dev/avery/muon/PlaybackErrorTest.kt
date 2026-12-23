package dev.avery.muon

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.offline.Download
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class PlaybackErrorTest {

    @Test fun mapsByErrorCodeEvenAfterBinderRoundTrip() {
        val rawCause = IOException(
            "java.util.concurrent.ExecutionException: java.net.SocketTimeoutException: failed to connect to /192.168.100.69 (port 7814) after 5000ms"
        )
        val timeout = PlaybackException.fromBundle(
            PlaybackException("Source error", rawCause, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED).toBundle()
        )
        val net = playbackErrorInfo(timeout)
        assertEquals(PlaybackErrorKind.Network, net.kind)
        assertEquals("Can't reach Tauon", net.title)
        assertTrue(net.supporting.orEmpty().isNotBlank())
        assertTrue(net.details.contains("ERROR_CODE_IO_NETWORK_CONNECTION_FAILED"))
        assertFalse(net.title.contains("SocketTimeoutException"))

        val notFound = PlaybackException.fromBundle(
            PlaybackException("404", IOException("HTTP 404"), PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS).toBundle()
        )
        assertEquals(PlaybackErrorKind.NotFound, playbackErrorInfo(notFound).kind)
        assertEquals("Song not found on Tauon", playbackErrorInfo(notFound).title)

        val decoding = PlaybackException.fromBundle(
            PlaybackException("decode", null, PlaybackException.ERROR_CODE_DECODING_FAILED).toBundle()
        )
        assertEquals(PlaybackErrorKind.Unreadable, playbackErrorInfo(decoding).kind)
        assertEquals(UNREADABLE_AUDIO_FILE, playbackErrorInfo(decoding).title)

        val other = PlaybackException.fromBundle(
            PlaybackException("mystery", IOException("internal"), PlaybackException.ERROR_CODE_REMOTE_ERROR).toBundle()
        )
        assertEquals(PlaybackErrorKind.Other, playbackErrorInfo(other).kind)
        assertEquals("Couldn't play this song", playbackErrorInfo(other).title)
    }

    @Test fun bannerHoldsVisibleErrorForFourSecondsThenShowsRecoveredAndAutoDismisses() {
        var now = 10_000L
        val tracker = PlaybackBannerTracker { now }
        val info = PlaybackErrorInfo(PlaybackErrorKind.Network, "Can't reach Tauon", "Your computer may be asleep.", "raw")

        assertEquals(PlaybackBannerState.Error(info, 10_000L), tracker.onPlayerError(info, nowPlayingVisible = true))
        now = 11_200L
        val remaining = tracker.onAutoRecovered()
        assertEquals(2_800L, remaining)
        assertTrue(tracker.awaitingRecoveryTransition)
        assertEquals(PlaybackBannerState.Error(info, 10_000L), tracker.state)

        // Still inside 4 s hold.
        now = 13_999L
        assertEquals(PlaybackBannerState.Error(info, 10_000L), tracker.advance())

        // At 4 s, switches to tonal Back on Tauon recovery banner.
        now = 14_000L
        assertEquals(PlaybackBannerState.Recovered(14_000L), tracker.advance())
        assertFalse(tracker.awaitingRecoveryTransition)

        // Auto-dismisses after RECOVERY_BANNER_DISMISS_MS.
        now = 14_000L + RECOVERY_BANNER_DISMISS_MS
        assertEquals(PlaybackBannerState.Hidden, tracker.advance())
    }

    @Test fun recoveryBeforeErrorWasShownOnNowPlayingNeverFlashesABanner() {
        var now = 5_000L
        val tracker = PlaybackBannerTracker { now }
        val info = PlaybackErrorInfo(PlaybackErrorKind.Network, "Can't reach Tauon", null, "raw")

        assertEquals(PlaybackBannerState.Hidden, tracker.onPlayerError(info, nowPlayingVisible = false))
        now = 6_000L
        assertNull(tracker.onAutoRecovered())
        assertEquals(PlaybackBannerState.Hidden, tracker.state)
        assertEquals(PlaybackBannerState.Hidden, tracker.onNowPlayingVisible())
    }

    @Test fun savedCopySwitchReplacesWholeQueueAndRestoresStreamsOnlyAtSongBoundary() {
        val origin = "http://192.168.100.69:7814"
        val endpoint = ServerEndpoint.parse(origin)
        val (live0, live1, live2) = List(3) { track(it + 1L).mediaItem(endpoint) }

        val dlEntry = savedEntry("saved/dl-1", origin, track(1), SavedSource.Download, complete = true, addedMs = 100L)
        val playedDuplicate = savedEntry("played:1", origin, track(1), SavedSource.Played, complete = true, addedMs = 200L)
        val partialEntry = savedEntry("saved/p-2", origin, track(2), SavedSource.Download, complete = false, addedMs = 300L)
        val playedEntry3 = savedEntry("played:3", origin, track(3), SavedSource.Played, complete = true, addedMs = 400L)

        val byOrigin = completeSavedByLiveId(listOf(playedDuplicate, dlEntry, partialEntry, playedEntry3))
        assertEquals(setOf(live0.mediaId, live2.mediaId), byOrigin.keys)
        assertEquals(dlEntry, byOrigin.copyOf(live0))
        assertNull(byOrigin.copyOf(live1))

        val switchPlan = planQueueSwitchToSaved(listOf(live0, live1, live2), byOrigin)
        assertEquals(setOf(0, 2), switchPlan.replacements.keys)
        assertTrue(isSavedHandle(switchPlan.replacements[0]!!.mediaId))
        assertTrue(isSavedHandle(switchPlan.replacements[2]!!.mediaId))

        val switchedQueue = listOf(switchPlan.replacements[0]!!, live1, switchPlan.replacements[2]!!)
        // Tauon returns while index 0 is playing: index 2 restores immediately, index 0 stays untouched mid-song!
        val restoreWhilePlaying0 = planQueueRestoreToStreams(switchedQueue, currentIndex = 0, switchPlan.originalsByOccurrence)
        assertEquals(mapOf(2 to live2), restoreWhilePlaying0.replacements)
        assertEquals(1, restoreWhilePlaying0.remainingOriginals.size)

        // Once playback advances to index 1, index 0 restores cleanly too.
        val queueAfterFirstRestore = listOf(switchedQueue[0], live1, live2)
        val restoreAfterBoundary = planQueueRestoreToStreams(queueAfterFirstRestore, currentIndex = 1, restoreWhilePlaying0.remainingOriginals)
        assertEquals(mapOf(0 to live0), restoreAfterBoundary.replacements)
        assertTrue(restoreAfterBoundary.remainingOriginals.isEmpty())
    }

    @Test fun aSavedCopyNeverStandsInForAnotherSongUnderItsReusedNumber() {
        val origin = "http://192.168.100.69:7814"
        val live = track(1).copy(title = "Another song").mediaItem(ServerEndpoint.parse(origin))
        val old = savedEntry("saved/old", origin, track(1), SavedSource.Download, complete = true, addedMs = 900L)
        assertNull(completeSavedByLiveId(listOf(old)).copyOf(live))
        val right = savedEntry("played:new", origin, track(1).copy(title = "Another song"), SavedSource.Played, complete = true, addedMs = 1L)
        assertEquals(right, completeSavedByLiveId(listOf(old, right)).copyOf(live))
        assertNull("another server", completeSavedByLiveId(listOf(right.copy(from = "http://192.168.100.70:7814"))).copyOf(live))
    }

    @Test fun reachabilityProbeVerifiesVersion1AndBackoffIsBounded() {
        assertEquals(3_000L, probeBackoffMs(0))
        assertEquals(6_000L, probeBackoffMs(1))
        assertEquals(30_000L, probeBackoffMs(99))

        val okClient = fakeClient(200, """{"version":1}""")
        val badClient = fakeClient(503, "")
        val endpoint = ServerEndpoint.parse("http://192.168.100.69:7814")
        runBlocking {
            assertTrue(probeTauonReachable(endpoint, okClient))
            assertFalse(probeTauonReachable(endpoint, badClient))
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun retriesBackOffUntilANetworkChangeWakesThemAndStopListeningWhenDone() = runTest {
        val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val askedAt = mutableListOf<Long>()
        var up = false
        val retrying = launch { retryOnNetworkChanges(changes) { askedAt.add(currentTime); up } }
        advanceTimeBy(9_001L)
        assertEquals(listOf(3_000L, 9_000L), askedAt)

        up = true
        changes.tryEmit(Unit)
        runCurrent()
        assertEquals(listOf(3_000L, 9_000L, 9_001L), askedAt)
        assertTrue(retrying.isCompleted)
        assertEquals(0, changes.subscriptionCount.value)
    }

    private fun fakeClient(code: Int, body: String): OkHttpClient = OkHttpClient.Builder().addInterceptor { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(code).message("")
            .body(body.toResponseBody("application/json".toMediaType())).build()
    }.build()

    private fun track(id: Long) = TauonTrack(id, "Track $id", "Artist", "Album", 180_000L, playable = true, hasLyrics = false)

    // [SavedEntry.from] as the inventory gives it, from the address the copy was fetched from.
    private fun savedEntry(id: String, origin: String, track: TauonTrack, source: SavedSource, complete: Boolean, addedMs: Long): SavedEntry {
        val ref = requireNotNull(
            if (source == SavedSource.Download) SavedRef.download(SavedShelf.Phone, id, id)
            else SavedRef.played(id)
        )
        return SavedEntry(
            ref = ref,
            song = track,
            from = savedOrigin("$origin/api1/fileopus/${track.id}"),
            state = if (source == SavedSource.Download) Download.STATE_COMPLETED else null,
            coverage = if (complete) SavedCoverage.Full else SavedCoverage.Partial,
            bytes = 1024L,
            ownCover = false,
            addedMs = addedMs,
        )
    }
}
