package dev.avery.muon

import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.offline.Download
import androidx.media3.session.MediaController
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionError
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import java.io.File
import java.util.ArrayDeque
import java.util.Random
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit

/** Real Media3 session/controller swap tests; no audio decoding or network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class QueueSwapTest {
    private val origin = "http://192.168.100.69:7814"
    private val endpoint = ServerEndpoint.parse(origin)
    private lateinit var player: ExoPlayer
    private var session: MediaSession? = null
    private var controller: MediaController? = null
    private var pendingWorker: HeldAdmission? = null

    @Before fun setUp() {
        player = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
    }

    @After fun tearDown() {
        pendingWorker?.let { while (it.tasks.isNotEmpty()) it.next() }
        pendingWorker = null
        controller?.release()
        session?.release()
        player.release()
    }

    @Test fun shuffledQueueOf959ItemsKeepsOrderInEveryControllerTimelineDuringSwitchAndRestore() {
        val count = 959
        val tracks = List(count) { track(it + 1L) }
        val live = tracks.map { it.mediaItem(endpoint) }
        val copies = completeSavedBySong(tracks.map { savedEntry("saved/${it.id}", it) })
        val order = QueueShuffleOrder.startingWith(count, 479, Random(42L)).order()
        val startIndex = 479
        val startPosMs = 42_000L

        player.setMediaItems(live, startIndex, startPosMs)
        player.shuffleModeEnabled = true
        player.repeatMode = Player.REPEAT_MODE_ALL
        player.setShuffleOrder(QueueShuffleOrder.restored(order))

        val worker = HeldAdmission().also { pendingWorker = it }
        var admitCalls = 0
        var lastAdmittedCount = 0
        val p = connectController(PlaybackSessionCallback(
            admitSaved = { refs -> admitCalls++; lastAdmittedCount = refs.size; refs },
            background = worker,
            shufflePlayer = player,
        ))
        pumpUntil { p.mediaItemCount == count && queueShuffledOrder(p) == order }

        val observedOrders = ArrayList<List<Int>>()
        p.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                observedOrders += queueShuffledOrder(p)
            }
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_TIMELINE_CHANGED)) observedOrders += queueShuffledOrder(p)
            }
        })

        val beforeKeys = items(player).map(::queueOccurrenceKey)
        val plan = planQueueSwitchToSaved(items(p), copies)
        var currentSwitchedCount = 0
        val switchFuture = applyQueueSwitchToSaved(p, p.currentMediaItemIndex, startPosMs, plan) {
            currentSwitchedCount++
        }

        // Immediately after sending (before admission completes), controller must not mask unshuffled.
        assertEquals(order, queueShuffledOrder(p))
        pumpUntil { worker.tasks.size == 1 }
        assertEquals(order, queueShuffledOrder(p))

        worker.next()
        pumpUntil { switchFuture.isDone }
        val switchOutcome = requireNotNull(switchFuture.get(1, TimeUnit.SECONDS))
        pumpUntil { items(p).all { isSavedHandle(it.mediaId) } }

        assertTrue(switchOutcome.currentSwitched)
        assertEquals(1, currentSwitchedCount)
        assertEquals(count, switchOutcome.appliedKeys.size)
        assertEquals(1, admitCalls)
        assertEquals(count, lastAdmittedCount)
        assertTrue("Expected at least one timeline update", observedOrders.isNotEmpty())
        assertTrue("Controller reported an unshuffled timeline during switch", observedOrders.all { it == order })
        assertEquals(order, queueShuffledOrder(player))
        assertEquals(order, queueShuffledOrder(p))
        assertEquals(startIndex, player.currentMediaItemIndex)
        assertEquals(startPosMs, player.currentPosition)
        assertTrue(player.playWhenReady)
        assertEquals(Player.REPEAT_MODE_ALL, player.repeatMode)
        assertTrue(player.shuffleModeEnabled)
        assertEquals(beforeKeys, items(player).map(::queueOccurrenceKey))

        // Restore back to live streams over the same command, keeping current untouched mid-song.
        observedOrders.clear()
        val restorePlan = planQueueRestoreToStreams(items(p), p.currentMediaItemIndex, plan.originalsByOccurrence)
        assertEquals(count - 1, restorePlan.replacements.size)
        val restoreRequest = requireNotNull(QueueSwapRequest.capture(
            p, restorePlan.replacements, restartCurrent = false, anchorIndex = p.currentMediaItemIndex, anchorPositionMs = 0L,
        ))
        val restoreFuture = restoreRequest.sendOrApply(p)
        assertEquals(order, queueShuffledOrder(p))
        pumpUntil { restoreFuture.isDone }
        val restoreOutcome = requireNotNull(restoreFuture.get(1, TimeUnit.SECONDS))
        pumpUntil { items(p).count { isSavedHandle(it.mediaId) } == 1 }

        assertFalse(restoreOutcome.currentSwitched)
        assertEquals(count - 1, restoreOutcome.appliedKeys.size)
        assertTrue("Controller reported an unshuffled timeline during restore", observedOrders.all { it == order })
        assertEquals(order, queueShuffledOrder(player))
        assertEquals(order, queueShuffledOrder(p))
        assertTrue(isSavedHandle(player.getMediaItemAt(startIndex).mediaId))
        assertEquals(beforeKeys, items(player).map(::queueOccurrenceKey))

        // Once playback moves on, the last swapped item restores too without losing order.
        observedOrders.clear()
        val nextIndex = (startIndex + 1) % count
        player.seekToDefaultPosition(nextIndex)
        pumpUntil { p.currentMediaItemIndex == nextIndex }
        val finalPlan = planQueueRestoreToStreams(items(p), p.currentMediaItemIndex, restorePlan.remainingOriginals)
        val finalRequest = requireNotNull(QueueSwapRequest.capture(
            p, finalPlan.replacements, restartCurrent = false, anchorIndex = p.currentMediaItemIndex, anchorPositionMs = 0L,
        ))
        val finalFuture = finalRequest.sendOrApply(p)
        pumpUntil { finalFuture.isDone }
        assertNotNull(finalFuture.get(1, TimeUnit.SECONDS))
        pumpUntil { items(p).none { isSavedHandle(it.mediaId) } }
        assertTrue("Controller reported an unshuffled timeline during final restore", observedOrders.all { it == order })
        assertEquals(live.map { it.mediaId }, items(player).map { it.mediaId })
        assertArrayEquals(
            live[0].mediaMetadata.extras?.getByteArray(SONG_EXTRA),
            player.getMediaItemAt(0).mediaMetadata.extras?.getByteArray(SONG_EXTRA),
        )
    }

    @Test fun streaming959ShuffledCardSongsToTauonRespectsPlayWhenReadyAndKeepsOrder() {
        val count = 959
        val tracks = List(count) { track(it + 1L) }
        val cardEntries = tracks.map { savedEntry("saved/card-${it.id}", it, SavedShelf.Card) }
        val cardItems = cardEntries.map { it.mediaItem() }
        val onCard = cardEntries.associate { it.ref.requestId to SavedSongKey.of(requireNotNull(it.song)) }
        val bySong = tracks.associateBy(SavedSongKey::of)
        val order = QueueShuffleOrder.startingWith(count, 479, Random(99L)).order()
        val startIndex = 479
        val startPosMs = 28_000L

        player.setMediaItems(cardItems, startIndex, startPosMs)
        player.playWhenReady = false
        player.shuffleModeEnabled = true
        player.repeatMode = Player.REPEAT_MODE_ALL
        player.setShuffleOrder(QueueShuffleOrder.restored(order))

        val p = connectController(PlaybackSessionCallback(admitSaved = { it }, shufflePlayer = player))
        pumpUntil { p.mediaItemCount == count && queueShuffledOrder(p) == order }

        val beforeKeys = items(player).map(::queueOccurrenceKey)
        val plan = planCardToStreams(items(p), onCard, bySong, endpoint)
        assertEquals(count, plan.replacements.size)

        // A paused queue stays paused and untouched when onlyIfPlaying is set.
        val pausedFuture = applyQueueSwitchToSaved(p, startIndex, startPosMs, plan, onlyIfPlaying = true)
        pumpUntil { pausedFuture.isDone }
        assertNull(pausedFuture.get(1, TimeUnit.SECONDS))
        assertFalse(player.playWhenReady)
        assertTrue(items(player).all { isSavedHandle(it.mediaId) })

        // Once the user presses Play, all 959 card items switch to Tauon without unshuffling.
        player.playWhenReady = true
        pumpUntil { p.playWhenReady }
        val observedOrders = ArrayList<List<Int>>()
        p.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                observedOrders += queueShuffledOrder(p)
            }
            override fun onEvents(player: Player, events: Player.Events) {
                if (events.contains(Player.EVENT_TIMELINE_CHANGED)) observedOrders += queueShuffledOrder(p)
            }
        })

        val outcome = awaitSuspend {
            applyQueueSwitchToSaved(p, startIndex, startPosMs, plan, onlyIfPlaying = true).awaitOutcome()
        }
        pumpUntil { items(p).none { isSavedHandle(it.mediaId) } }

        assertNotNull(outcome)
        assertTrue(requireNotNull(outcome).currentSwitched)
        assertEquals(count, outcome.appliedKeys.size)
        assertTrue("Expected at least one timeline update", observedOrders.isNotEmpty())
        assertTrue("Controller reported an unshuffled timeline during card-out swap", observedOrders.all { it == order })
        assertEquals(order, queueShuffledOrder(player))
        assertEquals(order, queueShuffledOrder(p))
        assertEquals(startIndex, player.currentMediaItemIndex)
        assertEquals(startPosMs, player.currentPosition)
        assertTrue(player.playWhenReady)
        assertEquals(Player.REPEAT_MODE_ALL, player.repeatMode)
        assertEquals(beforeKeys, items(player).map(::queueOccurrenceKey))
    }

    @Test fun missingNonPlayingCopyIsSkippedWhileMissingCurrentCopyOrBadUriChangesNothing() {
        val tracks = List(5) { track(it + 1L) }
        val live = tracks.map { it.mediaItem(endpoint) }
        val entries = tracks.map { savedEntry("saved/${it.id}", it) }
        val order = listOf(2, 4, 0, 3, 1)
        player.setMediaItems(live, 2, 15_000L)
        player.shuffleModeEnabled = true
        player.repeatMode = Player.REPEAT_MODE_ONE
        player.setShuffleOrder(QueueShuffleOrder.restored(order))

        var missingRef = entries[2].ref // First test: playing song's own copy is gone.
        var admitCalls = 0
        val worker = HeldAdmission().also { pendingWorker = it }
        val p = connectController(PlaybackSessionCallback(
            admitSaved = { refs -> admitCalls++; refs.filterTo(HashSet()) { it != missingRef } },
            background = worker,
            shufflePlayer = player,
        ))
        pumpUntil { p.mediaItemCount == 5 && queueShuffledOrder(p) == order }

        // If the playing song's own copy is not admitted, nothing changes.
        val plan = planQueueSwitchToSaved(items(p), completeSavedBySong(entries))
        var currentSwitched = false
        val deniedFuture = applyQueueSwitchToSaved(p, p.currentMediaItemIndex, 15_000L, plan) {
            currentSwitched = true
        }
        pumpUntil { worker.tasks.size == 1 }
        worker.next()
        pumpUntil { deniedFuture.isDone }
        assertNull(deniedFuture.get(1, TimeUnit.SECONDS))
        assertFalse(currentSwitched)
        assertEquals(1, admitCalls)
        assertEquals(live.map { it.mediaId }, items(player).map { it.mediaId })
        assertEquals(order, queueShuffledOrder(player))
        assertEquals(2, player.currentMediaItemIndex)
        assertEquals(15_000L, player.currentPosition)
        assertEquals(Player.REPEAT_MODE_ONE, player.repeatMode)

        // Invalid URI fails before saved admission is even invoked.
        val badItem = MediaItem.Builder().setMediaId("bad").setUri("http://192.168.100.69:7814/api1/other/1").build()
        val badRequest = requireNotNull(QueueSwapRequest.capture(
            p, mapOf(0 to entries[0].mediaItem(), 1 to badItem), restartCurrent = true, anchorIndex = 2, anchorPositionMs = 15_000L,
        ))
        val badFuture = p.sendCustomCommand(SWAP_QUEUE_ITEMS, badRequest.toBundle())
        pumpUntil { badFuture.isDone }
        assertEquals(SessionError.ERROR_BAD_VALUE, badFuture.get(1, TimeUnit.SECONDS).resultCode)
        assertEquals(1, admitCalls)
        assertTrue(worker.tasks.isEmpty())
        assertEquals(live.map { it.mediaId }, items(player).map { it.mediaId })

        // Missing non-playing copy (index 3) is left out so the playing song and the rest still swap.
        missingRef = entries[3].ref
        val partialFuture = applyQueueSwitchToSaved(p, p.currentMediaItemIndex, 15_000L, plan) {
            currentSwitched = true
        }
        pumpUntil { worker.tasks.size == 1 }
        worker.next()
        pumpUntil { partialFuture.isDone }
        val partialOutcome = requireNotNull(partialFuture.get(1, TimeUnit.SECONDS))
        assertTrue(partialOutcome.currentSwitched)
        assertTrue(currentSwitched)
        assertEquals(4, partialOutcome.appliedKeys.size)
        assertFalse(queueOccurrenceKey(live[3]) in partialOutcome.appliedKeys)
        assertEquals(live[3].mediaId, player.getMediaItemAt(3).mediaId)
        for (i in listOf(0, 1, 2, 4)) assertTrue(isSavedHandle(player.getMediaItemAt(i).mediaId))
        assertEquals(order, queueShuffledOrder(player))
        assertEquals(2, player.currentMediaItemIndex)
        assertEquals(15_000L, player.currentPosition)
    }

    @Test fun queueChangedWhileSwapIsInFlightHandlesRemovalNextMoveInsertionAndNewQueue() {
        val tracks = List(6) { track(it + 1L) }
        val live = tracks.map { it.mediaItem(endpoint) }
        val copies = completeSavedBySong(tracks.map { savedEntry("saved/${it.id}", it) })
        val order = listOf(2, 0, 5, 1, 4, 3)

        val worker = HeldAdmission().also { pendingWorker = it }
        player.setMediaItems(live, 2, 33_000L)
        player.shuffleModeEnabled = true
        player.setShuffleOrder(QueueShuffleOrder.restored(order))
        val p = connectController(PlaybackSessionCallback(
            admitSaved = { it },
            background = worker,
            shufflePlayer = player,
        ))
        pumpUntil { p.mediaItemCount == 6 && queueShuffledOrder(p) == order }

        // 1. Removal, move, and append while saved admission is held.
        val plan1 = planQueueSwitchToSaved(items(p), copies)
        val removedKey = queueOccurrenceKey(live[1])
        val movedKey = queueOccurrenceKey(live[4])
        val extra = track(99L).mediaItem(endpoint)
        val future1 = applyQueueSwitchToSaved(p, p.currentMediaItemIndex, 33_000L, plan1)
        pumpUntil { worker.tasks.size == 1 }

        player.removeMediaItem(1) // live[2] shifts from index 2 -> 1; live[4] shifts from 4 -> 3.
        player.moveMediaItem(3, 4) // live[4] moves to index 4.
        player.addMediaItem(extra)
        val expectedOrderAfterEdits = queueShuffledOrder(player)

        worker.next()
        pumpUntil { future1.isDone }
        val outcome1 = requireNotNull(future1.get(1, TimeUnit.SECONDS))
        assertTrue(outcome1.currentSwitched)
        assertFalse(removedKey in outcome1.appliedKeys)
        assertTrue(movedKey in outcome1.appliedKeys)
        assertEquals(6, player.mediaItemCount)
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(33_000L, player.currentPosition)
        assertEquals(expectedOrderAfterEdits, queueShuffledOrder(player))
        assertTrue(isSavedHandle(player.getMediaItemAt(4).mediaId))
        assertEquals(movedKey, queueOccurrenceKey(player.getMediaItemAt(4)))
        assertEquals(extra.mediaId, player.getMediaItemAt(5).mediaId)
        assertFalse(items(player).any { queueOccurrenceKey(it) == removedKey })

        // 2. User presses Next while switch-to-saved is in flight: stays on new song at its position.
        val live2 = List(4) { track(it + 10L).mediaItem(endpoint) }
        val copies2 = completeSavedBySong(List(4) { savedEntry("saved/${it + 10}", track(it + 10L)) })
        player.setMediaItems(live2, 0, 42_000L)
        pumpUntil { p.mediaItemCount == 4 && p.currentMediaItemIndex == 0 }
        val plan2 = planQueueSwitchToSaved(items(p), copies2)
        val future2 = applyQueueSwitchToSaved(p, currentIdx = 0, positionMs = 42_000L, plan = plan2)
        pumpUntil { worker.tasks.size == 1 }

        player.seekTo(2, 5_000L)
        worker.next()
        pumpUntil { future2.isDone }
        val outcome2 = requireNotNull(future2.get(1, TimeUnit.SECONDS))
        assertTrue(outcome2.currentSwitched)
        assertEquals(2, player.currentMediaItemIndex)
        assertEquals(5_000L, player.currentPosition)
        assertTrue(items(player).all { isSavedHandle(it.mediaId) })

        // 3. Playback advances to another swapped song before restore runs: that song is skipped mid-song.
        pumpUntil { p.currentMediaItemIndex == 2 && items(p).all { isSavedHandle(it.mediaId) } }
        val restorePlan = planQueueRestoreToStreams(items(p), currentIndex = 2, plan2.originalsByOccurrence)
        val restoreReq = requireNotNull(QueueSwapRequest.capture(
            p, restorePlan.replacements, restartCurrent = false, anchorIndex = 2, anchorPositionMs = 0L,
        ))
        val newlyPlayingKey = queueOccurrenceKey(player.getMediaItemAt(3))
        player.seekToDefaultPosition(3)
        val restoreFuture = restoreReq.sendOrApply(p)
        pumpUntil { restoreFuture.isDone }
        val restoreOutcome = requireNotNull(restoreFuture.get(1, TimeUnit.SECONDS))
        assertFalse(newlyPlayingKey in restoreOutcome.appliedKeys)
        assertTrue("Newly playing song must stay saved mid-song", isSavedHandle(player.getMediaItemAt(3).mediaId))
        assertFalse(isSavedHandle(player.getMediaItemAt(0).mediaId))
        assertFalse(isSavedHandle(player.getMediaItemAt(1).mediaId))

        // 4. A brand-new queue of the same songs replaces the queue while swap is in flight: refused.
        val live3 = List(3) { track(it + 1L).mediaItem(endpoint) }
        val copies3 = completeSavedBySong(List(3) { savedEntry("saved/${it + 1}", track(it + 1L)) })
        player.setMediaItems(live3, 0, 10_000L)
        pumpUntil { p.mediaItemCount == 3 && queueOccurrenceKey(p.getMediaItemAt(0)) == queueOccurrenceKey(live3[0]) }
        val plan3 = planQueueSwitchToSaved(items(p), copies3)
        var switchedNewQueue = false
        val future3 = applyQueueSwitchToSaved(p, currentIdx = 0, positionMs = 10_000L, plan = plan3) {
            switchedNewQueue = true
        }
        pumpUntil { worker.tasks.size == 1 }

        val freshQueue = List(3) { track(it + 1L).mediaItem(endpoint) }
        player.setMediaItems(freshQueue, 1, 7_000L)
        worker.next()
        pumpUntil { future3.isDone }
        assertNull(future3.get(1, TimeUnit.SECONDS))
        assertFalse(switchedNewQueue)
        assertEquals(freshQueue.map(::queueOccurrenceKey), items(player).map(::queueOccurrenceKey))
        assertEquals(1, player.currentMediaItemIndex)
        assertEquals(7_000L, player.currentPosition)
        assertTrue(items(player).none { isSavedHandle(it.mediaId) })
    }

    @Test fun undoOfRemovalAndInsertionAndPersistedQueueWorkAcrossSwap() {
        val tracks = List(5) { track(it + 1L) }
        val live = tracks.map { it.mediaItem(endpoint) }
        val copies = completeSavedBySong(tracks.map { savedEntry("saved/${it.id}", it) })
        val order = listOf(0, 3, 1, 2)
        player.setMediaItems(live.take(4), 0, 0L)
        player.shuffleModeEnabled = true
        player.setShuffleOrder(QueueShuffleOrder.restored(order))

        val p = connectController(PlaybackSessionCallback(admitSaved = { it }, shufflePlayer = player))
        pumpUntil { p.mediaItemCount == 4 && queueShuffledOrder(p) == order }

        // Remove live[1], then swap surviving rows to saved, then Undo removal.
        val removeFuture = QueueRemovalUndo.remove(p, 1, p.getMediaItemAt(1))
        pumpUntil { removeFuture.isDone }
        val removal = requireNotNull(removeFuture.get(1, TimeUnit.SECONDS))
        pumpUntil { p.mediaItemCount == 3 }
        try {
            val swapPlan = planQueueSwitchToSaved(items(p), copies)
            val swapFuture = applyQueueSwitchToSaved(p, p.currentMediaItemIndex, 0L, swapPlan)
            pumpUntil { swapFuture.isDone }
            assertNotNull(swapFuture.get(1, TimeUnit.SECONDS))
            pumpUntil { items(p).all { isSavedHandle(it.mediaId) } }

            // Persisted queue round-trips the swapped saved items with keys intact.
            val queueFile = File.createTempFile("swap-queue", ".json")
            try {
                val store = PersistedQueueStore(queueFile)
                store.write(capturePersistedQueue(player))
                val restored = requireNotNull(store.read())
                assertEquals(items(player).map { it.mediaId }, restored.items.map { it.mediaId })
                assertEquals(items(player).map(::queueOccurrenceKey), restored.items.map(::queueOccurrenceKey))
            } finally { queueFile.delete() }

            val undoFuture = removal.undo()
            pumpUntil { undoFuture.isDone }
            assertTrue("Removal Undo must succeed across a live/saved swap", undoFuture.get(1, TimeUnit.SECONDS))
            assertEquals(order, queueShuffledOrder(player))
            assertEquals(live[1].mediaId, player.getMediaItemAt(1).mediaId)
        } finally { removal.close() }

        // Insert live[4], swap it to saved, then Undo the insertion.
        pumpUntil { p.mediaItemCount == 4 }
        val insertion = queueInsertion(live[4])
        val insertRequest = requireNotNull(QueueInsertionRequest.capture(p, insertion, next = true))
        assertTrue(awaitSuspend { insertRequest.confirm(p) })
        pumpUntil { p.mediaItemCount == 5 }

        val swapInsertedPlan = planQueueSwitchToSaved(items(p), copies)
        val swapInsertedFuture = applyQueueSwitchToSaved(p, p.currentMediaItemIndex, 0L, swapInsertedPlan)
        pumpUntil { swapInsertedFuture.isDone }
        assertNotNull(swapInsertedFuture.get(1, TimeUnit.SECONDS))
        pumpUntil { items(p).all { isSavedHandle(it.mediaId) } }

        assertTrue("Insertion Undo must still remove the swapped saved item", awaitSuspend { insertion.undo(p) })
        assertEquals(4, player.mediaItemCount)
    }

    @Test fun replacingLastSongInShuffleKeepsCurrentIndexAndPosition() {
        val tracks = List(6) { track(it + 1L) }
        val live = tracks.map { it.mediaItem(endpoint) }
        val copies = completeSavedBySong(tracks.map { savedEntry("saved/${it.id}", it) })
        val order = listOf(3, 1, 5, 0, 2, 4) // Index 4 is last in shuffle order.
        player.setMediaItems(live, 4, 55_000L)
        player.shuffleModeEnabled = true
        player.repeatMode = Player.REPEAT_MODE_OFF
        player.setShuffleOrder(QueueShuffleOrder.restored(order))

        val p = connectController(PlaybackSessionCallback(admitSaved = { it }, shufflePlayer = player))
        pumpUntil { p.mediaItemCount == 6 && queueShuffledOrder(p) == order }

        val observed = ArrayList<List<Int>>()
        p.addListener(object : Player.Listener {
            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                observed += queueShuffledOrder(p)
            }
        })
        val plan = planQueueSwitchToSaved(items(p), copies)
        val future = applyQueueSwitchToSaved(p, 4, 55_000L, plan)
        pumpUntil { future.isDone }
        assertNotNull(future.get(1, TimeUnit.SECONDS))
        pumpUntil { items(p).all { isSavedHandle(it.mediaId) } }

        assertEquals(4, player.currentMediaItemIndex)
        assertEquals(55_000L, player.currentPosition)
        assertEquals(order, queueShuffledOrder(player))
        assertTrue(observed.all { it == order })
    }

    private class HeldAdmission : Executor {
        val tasks = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { tasks.add(command) }
        fun next() { tasks.removeFirst().run() }
    }

    private fun connectController(callback: PlaybackSessionCallback): MediaController {
        val made = MediaSession.Builder(RuntimeEnvironment.getApplication(), player)
            .setCallback(callback).build().also { session = it }
        val future = MediaController.Builder(RuntimeEnvironment.getApplication(), made.token).buildAsync()
        pumpUntil { future.isDone }
        return future.get(1, TimeUnit.SECONDS).also { controller = it }
    }

    private fun <T> awaitSuspend(action: suspend () -> T): T {
        val deferred = CoroutineScope(Dispatchers.Main.immediate).async { action() }
        pumpUntil { deferred.isCompleted }
        return runBlocking { deferred.await() }
    }

    private fun pumpUntil(done: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(1)
        } while (System.nanoTime() < until)
        fail("Timed out waiting for Media3 controller/session state")
    }

    private fun items(p: Player) = List(p.mediaItemCount, p::getMediaItemAt)

    private fun track(id: Long) = TauonTrack(id, "Track $id", "Artist $id", "Album $id", 180_000L, playable = true, hasLyrics = false)

    private fun savedEntry(id: String, track: TauonTrack, shelf: SavedShelf = SavedShelf.Phone): SavedEntry {
        val ref = requireNotNull(SavedRef.download(shelf, id, id))
        return SavedEntry(
            ref = ref,
            song = track,
            from = savedOrigin("$origin/api1/fileopus/${track.id}"),
            state = Download.STATE_COMPLETED,
            coverage = SavedCoverage.Full,
            bytes = 1024L,
            ownCover = false,
            addedMs = 100L,
        )
    }
}
