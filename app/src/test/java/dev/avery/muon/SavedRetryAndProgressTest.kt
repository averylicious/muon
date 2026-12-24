package dev.avery.muon

import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.media3.exoplayer.offline.Download
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SavedRetryAndProgressTest {
    private val endpoint = ServerEndpoint.parse("192.168.1.10:7814")
    private val song = TauonTrack(42, "Song", "Artist", "Album", 200_000, playable = true, hasLyrics = false,
        albumArtist = "Album Artist", trackNumber = "3")

    private fun entry(state: Int? = Download.STATE_FAILED, stopped: Boolean = false, coverage: SavedCoverage = SavedCoverage.Partial,
        saved: TauonTrack? = song, from: String? = endpoint.origin, id: String = "saved/one") =
        SavedEntry(requireNotNull(SavedRef.download(SavedShelf.Phone, id, id)), saved, from, state, coverage, 10, false,
            stoppedAfterRestart = stopped)

    @Test fun exactMatchOnTheSameServerIsRetried() {
        val live = song.copy()
        assertEquals(RetryMatch.Matched(live), matchRetryTrack(entry(), endpoint, listOf(song.copy(id = 7), live)))
        assertSame(live, (matchRetryTracks(listOf(entry()), endpoint, listOf(live)).single() as RetryMatch.Matched).track)
    }

    @Test fun noConnectionOrAnotherServerBlocksBeforeAnyMatching() {
        assertEquals(RetryMatch.Blocked.NeedsTauon, matchRetryTrack(entry(), null, listOf(song)))
        assertEquals("Retry needs Tauon", RetryMatch.Blocked.NeedsTauon.reason)
        val other = entry(from = ServerEndpoint.parse("192.168.1.11:7814").origin)
        assertEquals(RetryMatch.Blocked.OtherServer, matchRetryTrack(other, endpoint, listOf(song)))
        assertEquals("Saved from another Tauon server", RetryMatch.Blocked.OtherServer.reason)
    }

    @Test fun anyChangedDetailOrAnUnplayableSongIsChanged() {
        val changed = listOf(song.copy(id = 43), song.copy(title = "Other"), song.copy(artist = "Other"),
            song.copy(album = "Other"), song.copy(albumArtist = "Other"), song.copy(trackNumber = "4"),
            song.copy(durationMs = 200_001), song.copy(playable = false))
        for (live in changed) assertEquals(live.toString(), RetryMatch.Changed, matchRetryTrack(entry(), endpoint, listOf(live)))
        assertEquals(RetryMatch.Changed, matchRetryTrack(entry(), endpoint, emptyList()))
    }

    @Test fun unreadableTagsCanNotBeChecked() {
        assertEquals(RetryMatch.Changed, matchRetryTrack(entry(saved = null), endpoint, listOf(song)))
    }

    @Test fun batchMatchingKeepsEntryOrder() {
        val other = song.copy(id = 9, title = "Nine")
        val matches = matchRetryTracks(listOf(entry(saved = other, id = "saved/a"), entry(saved = song.copy(title = "Gone"), id = "saved/b"),
            entry(id = "saved/c")), endpoint, listOf(song, other))
        assertEquals(listOf(RetryMatch.Matched(other), RetryMatch.Changed, RetryMatch.Matched(song)), matches)
    }

    @Test fun onlyInterruptedOrFailedDownloadsCanRetry() {
        assertTrue(entry(state = Download.STATE_FAILED).canRetry)
        assertTrue(entry(state = Download.STATE_STOPPED, stopped = true).canRetry)
        assertFalse("A complete copy kept after restart plays as it is",
            entry(state = Download.STATE_STOPPED, stopped = true, coverage = SavedCoverage.Full).canRetry)
        assertFalse(entry(state = Download.STATE_DOWNLOADING).canRetry)
        assertFalse(entry(state = Download.STATE_COMPLETED, coverage = SavedCoverage.Full).canRetry)
        val played = SavedEntry(requireNotNull(SavedRef.played("${PLAYED_PREFIX}x")), song, null, null, SavedCoverage.Partial, 1, false)
        assertFalse(played.canRetry)
    }

    @Test fun blockersNameWhatRetryWaitsFor() {
        assertEquals("Retry needs Tauon", savedRetryBlocker(endpoint.origin, null, true))
        assertEquals("Saved from another Tauon server", savedRetryBlocker("http://192.168.1.11:7814", endpoint, true))
        assertEquals("Retry when your library finishes loading", savedRetryBlocker(endpoint.origin, endpoint, false))
        assertNull(savedRetryBlocker(endpoint.origin, endpoint, true))
        assertNull(savedRetryBlocker(null, endpoint, true))
    }

    @Test fun statusLinesStayShort() {
        assertEquals("Interrupted", entry(state = Download.STATE_STOPPED, stopped = true).statusText(null))
        assertEquals("Saving failed", entry(state = Download.STATE_FAILED).statusText(null))
        assertEquals("Waiting to save", entry(state = Download.STATE_QUEUED).statusText(null))
        val downloading = entry(state = Download.STATE_DOWNLOADING)
        assertEquals("Saving · 42%", downloading.statusText(null, ActiveDownloadProgress(42f, 1)))
        assertEquals("Saving · 2.1 MB", downloading.statusText(null, ActiveDownloadProgress(-1f, 2_100_000)))
        assertEquals("Saving…", downloading.statusText(null, ActiveDownloadProgress(-1f, 0)))
        assertEquals("Saving…", downloading.statusText(null))
        assertEquals("The manager is ahead of the listed state", "Saving · 5%",
            entry(state = Download.STATE_QUEUED).statusText(null, ActiveDownloadProgress(5f, 1)))
        assertEquals("Kept after restart",
            entry(state = Download.STATE_STOPPED, stopped = true, coverage = SavedCoverage.Full).statusText(null))
    }

    @Test fun onlyRowsBeingSavedShowARing() {
        assertTrue(entry(state = Download.STATE_DOWNLOADING).savingNow(null))
        assertFalse(entry(state = Download.STATE_QUEUED).savingNow(null))
        assertTrue(entry(state = Download.STATE_QUEUED).savingNow(ActiveDownloadProgress(1f, 1)))
        assertFalse(entry(state = Download.STATE_DOWNLOADING, stopped = true).savingNow(ActiveDownloadProgress(1f, 1)))
        assertFalse(entry(state = Download.STATE_COMPLETED, coverage = SavedCoverage.Full).savingNow(ActiveDownloadProgress(1f, 1)))
        assertTrue(entry(state = Download.STATE_QUEUED).mightBeSaving)
        assertFalse(entry(state = Download.STATE_FAILED).mightBeSaving)
    }

    @Test fun bannerNeedsTwoRetryableCopiesAndSaysWhy() {
        val stopped = entry(state = Download.STATE_STOPPED, stopped = true)
        assertNull(retryBannerText(listOf(stopped, entry(state = Download.STATE_COMPLETED, coverage = SavedCoverage.Full))))
        assertEquals("Muon stopped 2 unfinished saves when it restarted.", retryBannerText(listOf(stopped, stopped)))
        assertEquals("3 saves didn't finish.", retryBannerText(listOf(stopped, stopped, entry())))
    }

    @Test fun skippedAndChangedMessages() {
        assertEquals("", retrySkippedText(0))
        assertEquals(" 1 song changed in Tauon and wasn't retried.", retrySkippedText(1))
        assertEquals(" 2 songs changed in Tauon and weren't retried.", retrySkippedText(2))
        assertEquals("This song changed in Tauon, so it wasn't retried. Save it again from your library.", retryChangedMessage(1))
        assertEquals("Queued one saved copy. It's in On this device. 1 song changed in Tauon and wasn't retried.",
            saveDeliveryMessage(SaveDeliveryResult(1, 1, 0, 0)) + retrySkippedText(1))
    }

    @Test fun batchCountsOnlyAcceptedRequestsUntilEachSettles() {
        val published = ArrayList<ActiveSaveBatch?>()
        val tracker = SaveBatchTracker { published += it }
        tracker.accepted("album:a", "saved/1")
        tracker.accepted("album:a", "saved/2")
        tracker.settled("saved/1")
        tracker.settled("saved/other")
        val running = requireNotNull(tracker.batch)
        assertEquals(1, running.doneCount)
        assertEquals(2, running.totalCount)
        assertEquals(0.5f, running.progress, 0f)
        assertTrue(running.active)
        tracker.settled("saved/2")
        assertTrue("Still confirming requests: not finished yet", requireNotNull(tracker.batch).active)
        tracker.delivered("album:a")
        val done = requireNotNull(tracker.batch)
        assertTrue(done.justFinished)
        assertFalse(done.active)
        tracker.clear(done)
        assertNull(tracker.batch)
        assertNull(published.last())
    }

    @Test fun settlingTwiceCountsOnceAndAnotherPageReplacesTheBatch() {
        val tracker = SaveBatchTracker()
        tracker.accepted("album:a", "saved/1")
        tracker.settled("saved/1")
        tracker.settled("saved/1")
        assertEquals(1, requireNotNull(tracker.batch).doneCount)
        tracker.accepted("artist:b", "saved/2")
        assertEquals("artist:b", requireNotNull(tracker.batch).sourceKey)
        assertEquals(setOf("saved/2"), requireNotNull(tracker.batch).requestIds)
        tracker.delivered("album:a")
        assertTrue("Another page's delivery doesn't end it", requireNotNull(tracker.batch).delivering)
    }

    @Test fun aBatchClearedOnlyWhenItIsStillTheOneThatFinished() {
        val tracker = SaveBatchTracker()
        tracker.accepted("album:a", "saved/1")
        tracker.delivered("album:a")
        tracker.settled("saved/1")
        val finished = requireNotNull(tracker.batch)
        tracker.accepted("album:a", "saved/2")
        assertEquals("A finished batch isn't joined", setOf("saved/2"), requireNotNull(tracker.batch).requestIds)
        tracker.clear(finished)
        assertNotNull(tracker.batch)
    }

    @Test fun settledStates() {
        assertTrue(saveSettled(Download.STATE_COMPLETED))
        assertTrue(saveSettled(Download.STATE_FAILED))
        assertTrue(saveSettled(Download.STATE_STOPPED))
        assertFalse(saveSettled(Download.STATE_DOWNLOADING))
        assertFalse(saveSettled(Download.STATE_QUEUED))
    }

    @Test fun pillOnlyStandsInForAnOffScreenButton() {
        assertTrue(showGlobalPill(batchActive = true, contextualVisible = false, onSavedScreen = false))
        assertFalse(showGlobalPill(batchActive = true, contextualVisible = true, onSavedScreen = false))
        assertFalse(showGlobalPill(batchActive = true, contextualVisible = false, onSavedScreen = true))
        assertFalse(showGlobalPill(batchActive = false, contextualVisible = false, onSavedScreen = false))
    }

    @Test fun plannedTotalShowsFullSelectionAcrossWavesAndClearsIfAbortedEmpty() {
        val tracker = SaveBatchTracker()
        tracker.started("playlist:all", 959)
        assertEquals(959, requireNotNull(tracker.batch).totalCount)
        assertTrue(requireNotNull(tracker.batch).active)
        tracker.accepted("playlist:all", "saved/1")
        tracker.settled("saved/1")
        assertEquals(1, requireNotNull(tracker.batch).doneCount)
        assertEquals(959, requireNotNull(tracker.batch).totalCount)
        tracker.delivered("playlist:all")
        val done = requireNotNull(tracker.batch)
        assertEquals(1, done.totalCount)
        assertTrue(done.justFinished)

        val aborted = SaveBatchTracker()
        aborted.started("playlist:all", 959)
        aborted.delivered("playlist:all")
        assertNull(aborted.batch)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun savedProgressPollingStopsWhenLifecycleStopsAndResumesWhenStarted() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        Dispatchers.setMain(dispatcher)
        try {
            lateinit var registry: LifecycleRegistry
            val owner = object : LifecycleOwner {
                override val lifecycle: Lifecycle get() = registry
            }
            registry = LifecycleRegistry.createUnsafe(owner)
            registry.currentState = Lifecycle.State.STARTED

            var polls = 0
            val seen = ArrayList<Map<String, ActiveDownloadProgress>>()
            val job = launch {
                pollSavedProgressWhileStarted(
                    lifecycle = registry,
                    sample = {
                        polls++
                        mapOf("saved/1" to ActiveDownloadProgress(polls * 10f, polls * 100L))
                    },
                    onProgress = { seen += it },
                )
            }
            runCurrent()
            assertEquals(1, polls)
            advanceTimeBy(SAVE_PROGRESS_POLL_MS)
            runCurrent()
            assertEquals(2, polls)

            // Screen off / backgrounded: polling must stop completely.
            registry.currentState = Lifecycle.State.CREATED
            runCurrent()
            advanceTimeBy(SAVE_PROGRESS_POLL_MS * 10)
            runCurrent()
            assertEquals(2, polls)

            // Back on screen: polling resumes immediately.
            registry.currentState = Lifecycle.State.STARTED
            runCurrent()
            assertEquals(3, polls)
            assertEquals(3, seen.size)
            job.cancel()
        } finally {
            Dispatchers.resetMain()
        }
    }
}
