package dev.avery.muon

import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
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
import org.robolectric.RuntimeEnvironment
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
        assertEquals(TAUON_AWAY, net.title)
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
        val info = PlaybackErrorInfo(PlaybackErrorKind.Network, TAUON_AWAY, "Your computer may be asleep.", "raw")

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

    @Test fun streamingInsteadOfTheCardIsSaidForAWhileAndThenLeaves() {
        var now = 1_000L
        val tracker = PlaybackBannerTracker { now }
        tracker.onPlayerError(PlaybackErrorInfo(PlaybackErrorKind.CardOut, CARD_OUT, null, "raw"), nowPlayingVisible = true)
        assertEquals(PlaybackBannerState.Streaming(1_000L), tracker.onStreamedInstead())
        now += RECOVERY_BANNER_DISMISS_MS - 1
        assertEquals(PlaybackBannerState.Streaming(1_000L), tracker.advance())
        now += 1
        assertEquals(PlaybackBannerState.Hidden, tracker.advance())
        assertEquals("The error doesn't come back with Now Playing", PlaybackBannerState.Hidden, tracker.onNowPlayingVisible())
    }

    @Test fun onlyACopyOnAMissingCardIsCalledThat() {
        val error = PlaybackException("gone", IOException("Storage became unavailable before opening"), PlaybackException.ERROR_CODE_IO_UNSPECIFIED)
        fun item(shelf: SavedShelf) = requireNotNull(SavedRef.download(shelf, "saved/a", "saved/a")).handle
            .let { MediaItem.Builder().setMediaId(it).setUri(it).build() }
        assertEquals(PlaybackErrorKind.CardOut, cardOutError(item(SavedShelf.Card), error)?.kind)
        assertNull(cardOutError(item(SavedShelf.Phone), error))
        assertNull(cardOutError(track(1).mediaItem(ServerEndpoint.parse("http://192.168.100.69:7814")), error))
        assertNull(cardOutError(null, error))
    }

    @Test fun songsOnAMissingCardPlayFromTauonOnlyWhenItHasTheSameSong() {
        val endpoint = ServerEndpoint.parse("http://192.168.100.69:7814")
        fun saved(shelf: SavedShelf, id: String) = requireNotNull(SavedRef.download(shelf, id, id)).handle
            .let { MediaItem.Builder().setMediaId(it).setUri(it).build() }
        val items = listOf(saved(SavedShelf.Card, "saved/1"), saved(SavedShelf.Phone, "saved/2"), track(3).mediaItem(endpoint),
            saved(SavedShelf.Card, "saved/4"), saved(SavedShelf.Card, "saved/unlisted"))
        val onCard = mapOf("saved/1" to SavedSongKey.of(track(1)), "saved/2" to SavedSongKey.of(track(2)), "saved/4" to SavedSongKey.of(track(4)))
        // Number 4 is another song on Tauon by now.
        val live = listOf(track(1), track(2), track(4).copy(title = "Another song")).associateBy(SavedSongKey::of)

        val plan = planCardToStreams(items, onCard, live, endpoint)
        assertEquals(setOf(0), plan.replacements.keys)
        assertEquals(track(1).mediaItem(endpoint).mediaId, plan.replacements.getValue(0).mediaId)
    }

    @Test fun recoveryBeforeErrorWasShownOnNowPlayingNeverFlashesABanner() {
        var now = 5_000L
        val tracker = PlaybackBannerTracker { now }
        val info = PlaybackErrorInfo(PlaybackErrorKind.Network, TAUON_AWAY, null, "raw")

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

        val bySong = completeSavedBySong(listOf(playedDuplicate, dlEntry, partialEntry, playedEntry3))
        assertEquals(setOf(track(1), track(3)).map(SavedSongKey::of).toSet(), bySong.keys)
        assertEquals(dlEntry, bySong.copyOf(live0))
        assertNull(bySong.copyOf(live1))

        val switchPlan = planQueueSwitchToSaved(listOf(live0, live1, live2), bySong)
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

    @Test fun savedCopiesAndStreamsTakeTheSamePlacesInTheShuffle() {
        val origin = "http://192.168.100.69:7814"
        val tracks = List(8) { track(it + 1L) }
        // The playing song is the last in the list, and two songs have no copy.
        val copies = completeSavedBySong(tracks.filter { it.id !in setOf(3L, 6L) }
            .map { savedEntry("saved/${it.id}", origin, it, SavedSource.Download, complete = true, addedMs = 1L) })
        val order = listOf(3, 6, 1, 7, 0, 5, 2, 4)
        val player = androidx.media3.exoplayer.ExoPlayer.Builder(org.robolectric.RuntimeEnvironment.getApplication()).build()
        try {
            player.setMediaItems(tracks.map { it.mediaItem(ServerEndpoint.parse(origin)) }, 7, 0L)
            player.shuffleModeEnabled = true
            player.setShuffleOrder(QueueShuffleOrder.restored(order))
            fun items() = List(player.mediaItemCount) { player.getMediaItemAt(it) }

            val plan = planQueueSwitchToSaved(items(), copies)
            applyQueueSwitchToSaved(player, player.currentMediaItemIndex, 0L, plan)
            assertEquals("The same song plays on", 7, player.currentMediaItemIndex)
            assertEquals(6, items().count { isSavedHandle(it.mediaId) })
            assertEquals(order, queueShuffledOrder(player))

            val back = planQueueRestoreToStreams(items(), player.currentMediaItemIndex, plan.originalsByOccurrence)
            applyQueueReplacementBatches(player, batchQueueReplacements(back.replacements))
            assertEquals(1, items().count { isSavedHandle(it.mediaId) })
            assertEquals(order, queueShuffledOrder(player))
        } finally { player.release() }
    }

    @Test fun aSavedCopyNeverStandsInForAnotherSongUnderItsReusedNumber() {
        val origin = "http://192.168.100.69:7814"
        val live = track(1).copy(title = "Another song").mediaItem(ServerEndpoint.parse(origin))
        val old = savedEntry("saved/old", origin, track(1), SavedSource.Download, complete = true, addedMs = 900L)
        assertNull(completeSavedBySong(listOf(old)).copyOf(live))
        val right = savedEntry("played:new", origin, track(1).copy(title = "Another song"), SavedSource.Played, complete = true, addedMs = 1L)
        assertEquals(right, completeSavedBySong(listOf(old, right)).copyOf(live))
        val savedElsewhere = right.copy(from = "http://100.64.0.2:7814")
        assertEquals("the same Tauon over another network", savedElsewhere, completeSavedBySong(listOf(savedElsewhere)).copyOf(live))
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

    @Test fun batchQueueReplacementsGroupsContiguousRunsAndExcludesCurrent() {
        val endpoint = ServerEndpoint.parse("http://192.168.100.69:7814")
        val items = (0..6).associateWith { track(it.toLong() + 1L).mediaItem(endpoint) }
        val batches = batchQueueReplacements(
            mapOf(
                5 to items.getValue(5),
                1 to items.getValue(1),
                0 to items.getValue(0),
                2 to items.getValue(2),
                4 to items.getValue(4),
                6 to items.getValue(6),
            ),
            excludeIndex = 2,
        )
        assertEquals(2, batches.size)
        assertEquals(0, batches[0].fromIndex)
        assertEquals(2, batches[0].toIndex)
        assertEquals(listOf(items.getValue(0), items.getValue(1)), batches[0].items)
        assertEquals(4, batches[1].fromIndex)
        assertEquals(7, batches[1].toIndex)
        assertEquals(listOf(items.getValue(4), items.getValue(5), items.getValue(6)), batches[1].items)
    }

    @OptIn(UnstableApi::class)
    @Test fun switchQueueToSavedReplacesPlayingSongFirstThenBatchesNeighbours() {
        val origin = "http://192.168.100.69:7814"
        val endpoint = ServerEndpoint.parse(origin)
        val live = List(5) { track(it + 1L).mediaItem(endpoint) }
        val entries = List(5) { savedEntry("saved/dl-${it + 1}", origin, track(it + 1L), SavedSource.Download, complete = true, addedMs = 100L) }
        val plan = planQueueSwitchToSaved(live, completeSavedBySong(entries))

        val backing = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        try {
            backing.setMediaItems(live, 2, 0L)
            val calls = ArrayList<String>()
            val recording = object : ForwardingPlayer(backing) {
                override fun replaceMediaItem(index: Int, mediaItem: MediaItem) {
                    calls += "one:$index"
                    super.replaceMediaItem(index, mediaItem)
                }
                override fun replaceMediaItems(fromIndex: Int, toIndex: Int, mediaItems: List<MediaItem>) {
                    calls += "range:$fromIndex..$toIndex:${mediaItems.size}"
                    super.replaceMediaItems(fromIndex, toIndex, mediaItems)
                }
                override fun seekTo(mediaItemIndex: Int, positionMs: Long) {
                    calls += "seek:$mediaItemIndex:$positionMs"
                    super.seekTo(mediaItemIndex, positionMs)
                }
                override fun prepare() {
                    calls += "prepare"
                    super.prepare()
                }
                override fun play() {
                    calls += "play"
                    super.play()
                }
            }
            applyQueueSwitchToSaved(recording, currentIdx = 2, positionMs = 15_000L, plan = plan) {
                calls += "clearBanner"
            }
            assertEquals(
                listOf("one:2", "seek:2:15000", "prepare", "play", "range:0..2:2", "range:3..5:2", "clearBanner"),
                calls,
            )
            assertEquals(
                (0 until 5).map { plan.replacements.getValue(it).mediaId },
                (0 until backing.mediaItemCount).map { backing.getMediaItemAt(it).mediaId },
            )

            // Restore skips current index 2 and batches [0, 2) and [3, 5).
            calls.clear()
            val switched = (0 until backing.mediaItemCount).map(backing::getMediaItemAt)
            val restore = planQueueRestoreToStreams(switched, currentIndex = 2, plan.originalsByOccurrence)
            applyQueueReplacementBatches(recording, batchQueueReplacements(restore.replacements))
            assertEquals(listOf("range:0..2:2", "range:3..5:2"), calls)
            assertEquals(
                listOf(live[0].mediaId, live[1].mediaId, plan.replacements.getValue(2).mediaId, live[3].mediaId, live[4].mediaId),
                (0 until backing.mediaItemCount).map { backing.getMediaItemAt(it).mediaId },
            )
        } finally {
            backing.release()
        }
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
