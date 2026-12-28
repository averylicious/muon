@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.File
import java.io.IOException
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowToast

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StorageIndependentPlaybackTest {
    @Test fun liveRequestStreamsWithoutOpeningOrReadingAnySavedStorage() {
        var routes = 0
        var network = 0
        val reader = OfflineDataSource(live = DataSource.Factory { network++; ByteArrayDataSource(byteArrayOf(2, 5, 8)) }) {
            routes++
            throw IOException("Offline storage unavailable")
        }
        try {
            assertEquals(3L, reader.open(DataSpec.Builder().setUri("http://127.0.0.1/fixture").build()))
            val bytes = ByteArray(3)
            assertEquals(3, reader.read(bytes, 0, 3))
            assertArrayEquals(byteArrayOf(2, 5, 8), bytes)
            assertEquals(0, routes)
            assertEquals(1, network)
        } finally {
            reader.close()
        }
    }

    @Test fun pendingSavedHandleIncludingMalformedHandleNeverFallsBackToLiveUpstream() {
        var network = 0
        var routes = 0
        val reader = OfflineDataSource(live = DataSource.Factory { network++; ByteArrayDataSource(byteArrayOf(9)) }) {
            routes++
            throw IOException("Saved storage still opening")
        }
        try {
            assertThrows(IOException::class.java) { reader.open(DataSpec.Builder().setUri("muon-saved:invalid").build()) }
            assertEquals(1, routes)
            assertEquals(0, network)
        } finally {
            reader.close()
        }
    }

    @Test fun publicCommandsWhileStorageIsUnavailableNotifyWithoutOpeningOrDeleting() {
        val app = RuntimeEnvironment.getApplication()
        assertNull(OfflineStore.current())
        val folder = File(app.filesDir, "downloads")
        val keptCover = File(app.filesDir, "downloads-art/kept").apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(1, 2)) }
        assertFalse(folder.exists())

        OfflineStore.add(app, ServerEndpoint.parse("http://127.0.0.1:7814"), emptyList())
        assertTrue(ShadowToast.getTextOfLatestToast().orEmpty().contains("Offline storage"))
        OfflineStore.removeSaved(app, requireNotNull(SavedRef.download(SavedShelf.Phone, "saved/1", "saved/1")))
        assertTrue(ShadowToast.getTextOfLatestToast().orEmpty().contains("Offline storage"))
        OfflineStore.removeAll(app)
        assertTrue(ShadowToast.getTextOfLatestToast().orEmpty().contains("Offline storage"))
        OfflineStore.setCacheLimit(app, 123)
        OfflineStore.clearPlayed(app)
        OfflineStore.setStoreOnCard(app, true)
        OfflineStore.copyPlayed(app, "http://127.0.0.1:7814/1", byteArrayOf(1))
        OfflineStore.resume(app)

        assertFalse(OfflineStore.cardAvailable())
        assertFalse(folder.exists())
        assertTrue(keptCover.exists())
        assertNull(OfflineStore.current())
        assertEquals(StorageAvailability.Opening, OfflineStore.availability.value)
    }
}
