package dev.avery.muon

import android.net.Uri
import androidx.media3.common.MediaItem
import androidx.media3.exoplayer.offline.Download
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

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

        val endpoint = ServerEndpoint.parse("http://192.168.1.10:7814")
        val items = List(12) { i ->
            TauonTrack(i.toLong(), "S$i", "A", "Al", 1000L, true, false).mediaItem(endpoint)
        }
        val (windowed, rebased) = windowQueue(items, index = 8, limit = 5)
        assertEquals(5, windowed.size)
        assertEquals(items[8].mediaId, windowed[rebased].mediaId)
    }

    @Test fun filterAdmittedQueueDropsMissingSavedCopiesAndAdjustsIndex() {
        val endpoint = ServerEndpoint.parse("http://192.168.1.10:7814")
        val live = TauonTrack(1L, "Live", "A", "Al", 1000L, true, false).mediaItem(endpoint)
        val goneRef = requireNotNull(SavedRef.download(SavedShelf.Phone, "saved/gone", "saved/gone"))
        val keptRef = requireNotNull(SavedRef.download(SavedShelf.Phone, "saved/kept", "saved/kept"))
        val gone = MediaItem.Builder().setMediaId(goneRef.handle).setUri(goneRef.handle).build().let(::queueOccurrence)
        val kept = MediaItem.Builder().setMediaId(keptRef.handle).setUri(keptRef.handle).build().let(::queueOccurrence)

        val shifted = requireNotNull(
            filterAdmittedQueue(PersistedQueue(listOf(gone, live, kept), index = 2, positionMs = 9_000L)) { it == keptRef }
        )
        assertEquals(listOf(live.mediaId, kept.mediaId), shifted.items.map { it.mediaId })
        assertEquals(1, shifted.index)
        assertEquals(9_000L, shifted.positionMs)

        val currentDropped = requireNotNull(
            filterAdmittedQueue(PersistedQueue(listOf(gone, live), index = 0, positionMs = 9_000L)) { false }
        )
        assertEquals(listOf(live.mediaId), currentDropped.items.map { it.mediaId })
        assertEquals(0, currentDropped.index)
        assertEquals(0L, currentDropped.positionMs)

        assertNull(filterAdmittedQueue(PersistedQueue(listOf(gone), index = 0, positionMs = 0L)) { false })
    }

    @Test fun miniPlayerExitAnimationIsDisabledWhenControllerReconnectsEmpty() {
        assertTrue(miniPlayerExitAnimated(snapHideOnReconnect = false))
        assertFalse(miniPlayerExitAnimated(snapHideOnReconnect = true))
    }
}
