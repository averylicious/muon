package dev.avery.muon

import android.net.Uri
import androidx.annotation.OptIn
import androidx.media3.common.ForwardingPlayer
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.offline.Download
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import java.io.File
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class QueuePersistenceTest {
    @get:Rule val folder = TemporaryFolder()

    @Test fun roundTripPreservesItemsMetadataExtrasOccurrenceKeysIndexAndPosition() {
        val store = PersistedQueueStore(File(folder.root, "playback-queue.json"))
        val endpoint = ServerEndpoint.parse("http://192.168.100.69:7814")
        val trackA = TauonTrack(10L, "DEMON'S SHOT", "Aiobahn +81, DEMONDICE", "DEMON'S SHOT", 255_000L, true, true)
        val trackB = TauonTrack(11L, "Blinding Lights", "The Weeknd", "After Hours", 200_000L, true, false)
        val liveA = trackA.mediaItem(endpoint)
        val liveB = trackB.mediaItem(endpoint)
        val savedRef = requireNotNull(SavedRef.download(SavedShelf.Phone, "saved/uuid-1", "saved/uuid-1"))
        val savedEntry = SavedEntry(
            ref = savedRef,
            song = trackA,
            from = "${endpoint.origin}/10",
            state = Download.STATE_COMPLETED,
            coverage = SavedCoverage.Full,
            bytes = 4096L,
            ownCover = true,
        )
        val savedItem = savedEntry.mediaItem()

        store.write(PersistedQueue(listOf(liveA, liveB, savedItem), index = 1, positionMs = 42_500L))
        val restored = requireNotNull(store.read())

        assertEquals(3, restored.items.size)
        assertEquals(1, restored.index)
        assertEquals(42_500L, restored.positionMs)

        assertEquals(liveA.mediaId, restored.items[0].mediaId)
        assertEquals(liveA.localConfiguration?.uri, restored.items[0].localConfiguration?.uri)
        assertEquals(queueOccurrenceKey(liveA), queueOccurrenceKey(restored.items[0]))
        assertEquals("DEMON'S SHOT", restored.items[0].mediaMetadata.title?.toString())
        assertEquals(255_000L, restored.items[0].mediaMetadata.durationMs)
        assertTrue(restored.items[0].mediaMetadata.extras?.getBoolean(LYRICS_EXTRA) == true)
        assertNotNull(restored.items[0].mediaMetadata.extras?.getByteArray(SONG_EXTRA))

        assertEquals(queueOccurrenceKey(liveB), queueOccurrenceKey(restored.items[1]))
        assertEquals(savedItem.mediaId, restored.items[2].mediaId)
        assertEquals(queueOccurrenceKey(savedItem), queueOccurrenceKey(restored.items[2]))
        assertEquals(SavedSource.Download.token, restored.items[2].mediaMetadata.extras?.getString(SAVED_SOURCE_EXTRA))
        assertEquals(SavedShelf.Phone.token, restored.items[2].mediaMetadata.extras?.getString(SAVED_SHELF_EXTRA))
    }

    @Test fun clearingOrWritingEmptyDeletesPersistedFileAndCorruptFilesReadNull() {
        val file = File(folder.root, "playback-queue.json")
        val store = PersistedQueueStore(file)
        val endpoint = ServerEndpoint.parse("http://192.168.100.69:7814")
        val item = TauonTrack(1L, "Song", "Artist", "Album", 1000L, true, false).mediaItem(endpoint)

        store.write(PersistedQueue(listOf(item), 0, 500L))
        assertTrue(file.isFile)
        store.write(null)
        assertFalse(file.exists())

        file.writeText("{not valid json")
        assertNull(store.read())

        file.writeText("""{"version":99,"index":0,"positionMs":0,"items":[]}""")
        assertNull(store.read())
    }

    @Test fun invalidUrisAreRejectedAndLargeQueuesWindowAroundCurrentIndex() {
        assertFalse(isValidPersistedUri("http://example.com/1", Uri.parse("http://example.com/api1/file/1")))
        assertFalse(isValidPersistedUri("http://192.168.1.10:7814/1", Uri.parse("http://192.168.1.10:7814/api1/file/1?x=1")))
        assertTrue(isValidPersistedUri("http://192.168.1.10:7814/1", Uri.parse("http://192.168.1.10:7814/api1/file/1")))

        assertEquals(QueueWindow(start = 6, count = 5, index = 2), queueWindow(totalCount = 12, index = 8, limit = 5))
    }

    @Test fun filterAdmittedQueueDropsMissingSavedCopiesAndAdjustsIndex() {
        val endpoint = ServerEndpoint.parse("http://192.168.1.10:7814")
        val live = TauonTrack(1L, "Live", "A", "Al", 1000L, true, false).mediaItem(endpoint)
        val goneRef = requireNotNull(SavedRef.download(SavedShelf.Phone, "saved/gone", "saved/gone"))
        val keptRef = requireNotNull(SavedRef.download(SavedShelf.Phone, "saved/kept", "saved/kept"))
        val gone = MediaItem.Builder().setMediaId(goneRef.handle).setUri(goneRef.handle).build().let(::queueOccurrence)
        val kept = MediaItem.Builder().setMediaId(keptRef.handle).setUri(keptRef.handle).build().let(::queueOccurrence)

        val batches = ArrayList<Set<SavedRef>>()
        val shifted = requireNotNull(
            filterAdmittedQueue(PersistedQueue(listOf(gone, live, kept, kept), index = 2, positionMs = 9_000L)) { refs ->
                batches += refs
                refs.filterTo(HashSet()) { it == keptRef }
            }
        )
        assertEquals(listOf(setOf(goneRef, keptRef)), batches)
        assertEquals(listOf(live.mediaId, kept.mediaId, kept.mediaId), shifted.items.map { it.mediaId })
        assertEquals(1, shifted.index)
        assertEquals(9_000L, shifted.positionMs)

        val currentDropped = requireNotNull(
            filterAdmittedQueue(PersistedQueue(listOf(gone, live), index = 0, positionMs = 9_000L)) { emptySet() }
        )
        assertEquals(listOf(live.mediaId), currentDropped.items.map { it.mediaId })
        assertEquals(0, currentDropped.index)
        assertEquals(0L, currentDropped.positionMs)

        assertNull(filterAdmittedQueue(PersistedQueue(listOf(gone), index = 0, positionMs = 0L)) { emptySet() })
    }

    @Test fun shuffledPlacesAreSavedAndOutliveADroppedCopy() {
        val store = PersistedQueueStore(File(folder.root, "playback-queue.json"))
        val endpoint = ServerEndpoint.parse("http://192.168.1.10:7814")
        val live = (1L..3L).map { TauonTrack(it, "Live $it", "A", "Al", 1000L, true, false).mediaItem(endpoint) }
        val goneRef = requireNotNull(SavedRef.download(SavedShelf.Phone, "saved/gone", "saved/gone"))
        val gone = MediaItem.Builder().setMediaId(goneRef.handle).setUri(goneRef.handle).build().let(::queueOccurrence)

        store.write(PersistedQueue(listOf(live[0], gone, live[1], live[2]), index = 2, positionMs = 0L, places = listOf(3, 0, 1, 2)))
        val stored = requireNotNull(store.read())
        assertEquals(listOf(3, 0, 1, 2), stored.places)
        assertEquals(listOf(3, 1, 2), requireNotNull(filterAdmittedQueue(stored) { emptySet() }).places)

        store.write(PersistedQueue(live, index = 0, positionMs = 0L))
        assertNull(requireNotNull(store.read()).places)
    }

    @Test fun miniPlayerExitAnimationIsDisabledWhenControllerReconnectsEmpty() {
        assertTrue(miniPlayerExitAnimated(snapHideOnReconnect = false))
        assertFalse(miniPlayerExitAnimated(snapHideOnReconnect = true))
    }

    @OptIn(UnstableApi::class)
    @Test fun capturePersistedQueueReadsOnlyTheSavedWindow() {
        val endpoint = ServerEndpoint.parse("http://192.168.1.10:7814")
        val backing = ExoPlayer.Builder(RuntimeEnvironment.getApplication()).build()
        try {
            val readIndices = ArrayList<Int>()
            val recording = object : ForwardingPlayer(backing) {
                override fun getMediaItemCount(): Int = 1_500
                override fun getCurrentMediaItemIndex(): Int = 800
                override fun getCurrentPosition(): Long = 12_345L
                override fun getMediaItemAt(index: Int): MediaItem {
                    readIndices += index
                    return TauonTrack(index.toLong(), "S$index", "A", "Al", 1000L, true, false).mediaItem(endpoint)
                }
            }
            val captured = requireNotNull(capturePersistedQueue(recording))
            assertEquals(MAX_PERSISTED_QUEUE_ITEMS, captured.items.size)
            assertEquals(500, captured.index)
            assertEquals(12_345L, captured.positionMs)
            assertEquals((300 until 1_300).toList(), readIndices)
            assertEquals(downloadId(endpoint.origin, 800L), captured.items[captured.index].mediaId)
        } finally {
            backing.release()
        }
    }

    @Test fun latestQueueWriterCoalescesIntermediateSnapshotsAndPreservesFinalClear() {
        val endpoint = ServerEndpoint.parse("http://192.168.1.10:7814")
        fun snapshot(id: Long) = PersistedQueue(
            listOf(TauonTrack(id, "S$id", "A", "Al", 1000L, true, false).mediaItem(endpoint)),
            index = 0,
            positionMs = id * 1_000L,
        )

        val firstStarted = CountDownLatch(1)
        val releaseFirst = CountDownLatch(1)
        val written = CopyOnWriteArrayList<Long?>()
        val writer = LatestQueueWriter({ queue ->
            val marker = queue?.positionMs
            written += marker
            if (marker == 1_000L) {
                firstStarted.countDown()
                releaseFirst.await(5, TimeUnit.SECONDS)
            }
        })
        writer.submit(snapshot(1))
        assertTrue(firstStarted.await(5, TimeUnit.SECONDS))
        writer.submit(snapshot(2))
        writer.submit(snapshot(3))
        writer.submit(snapshot(4))
        releaseFirst.countDown()
        writer.close()
        assertEquals(listOf<Long?>(1_000L, 4_000L), written.toList())

        val clearStarted = CountDownLatch(1)
        val releaseClear = CountDownLatch(1)
        val cleared = CopyOnWriteArrayList<Long?>()
        val clearWriter = LatestQueueWriter({ queue ->
            val marker = queue?.positionMs
            cleared += marker
            if (marker == 1_000L) {
                clearStarted.countDown()
                releaseClear.await(5, TimeUnit.SECONDS)
            }
        })
        clearWriter.submit(snapshot(1))
        assertTrue(clearStarted.await(5, TimeUnit.SECONDS))
        clearWriter.submit(snapshot(2))
        clearWriter.submit(null)
        releaseClear.countDown()
        clearWriter.close()
        assertEquals(listOf<Long?>(1_000L, null), cleared.toList())
    }

    @Test fun precompiledLivePathRegexMatchesExactNumericFilePathsOnly() {
        assertTrue(isValidPersistedUri("http://192.168.1.10:7814/0", Uri.parse("http://192.168.1.10:7814/api1/file/0")))
        assertFalse(isValidPersistedUri("http://192.168.1.10:7814/1", Uri.parse("http://192.168.1.10:7814/api1/file/")))
        assertFalse(isValidPersistedUri("http://192.168.1.10:7814/1", Uri.parse("http://192.168.1.10:7814/api1/file/12a")))
        assertFalse(isValidPersistedUri("http://192.168.1.10:7814/1", Uri.parse("http://192.168.1.10:7814/api1/file/12/extra")))
    }
}
