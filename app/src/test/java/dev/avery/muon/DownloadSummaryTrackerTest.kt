package dev.avery.muon

import android.net.Uri
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.Downloader
import androidx.media3.exoplayer.offline.DownloaderFactory
import androidx.media3.exoplayer.offline.WritableDownloadIndex
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class DownloadSummaryTrackerTest {
    @get:Rule val folders = TemporaryFolder()
    private lateinit var database: StandaloneDatabaseProvider
    private lateinit var phoneCache: SimpleCache
    private lateinit var cardCache: SimpleCache
    private lateinit var phoneIndex: CountingIndex
    private lateinit var cardIndex: CountingIndex
    private lateinit var phoneManager: DownloadManager
    private lateinit var cardManager: DownloadManager
    private lateinit var phone: Shelf
    private lateinit var card: Shelf

    private val unusedDownloader = DownloaderFactory {
        object : Downloader {
            override fun download(progressListener: Downloader.ProgressListener?) = error("unused")
            override fun cancel() = Unit
            override fun remove() = Unit
        }
    }

    @Before fun setUp() {
        val app = RuntimeEnvironment.getApplication()
        database = StandaloneDatabaseProvider(app)
        phoneCache = SimpleCache(folders.newFolder("phone"), NoOpCacheEvictor(), database).apply { checkInitialization() }
        cardCache = SimpleCache(folders.newFolder("card"), NoOpCacheEvictor(), database).apply { checkInitialization() }
        phoneIndex = CountingIndex(DefaultDownloadIndex(database, "summary_phone"))
        cardIndex = CountingIndex(DefaultDownloadIndex(database, "summary_card"))
        phoneManager = DownloadManager(app, phoneIndex, unusedDownloader)
        cardManager = DownloadManager(app, cardIndex, unusedDownloader)
        phone = Shelf(phoneCache, phoneManager, MuonDownloadService::class.java)
        card = Shelf(cardCache, cardManager, MuonCardDownloadService::class.java)
    }

    @After fun tearDown() {
        phoneManager.release()
        cardManager.release()
        phoneCache.release()
        cardCache.release()
        database.close()
    }

    @Test fun startupBatchPublishesOnceWithRunningTotalAndZeroUnfinishedDbReads() {
        var publishes = 0
        var lastDone = -1L
        var lastBytes = -1L
        val tracker = DownloadSummaryTracker(
            phone = phone,
            otherCard = { null },
            removeOwnExtras = {},
            publishMarks = { done, bytes -> publishes++; lastDone = done; lastBytes = bytes },
        )
        phoneIndex.getCalls = 0
        val batch = buildList {
            for (i in 1..20) add(DownloadStatus("saved/$i", Download.STATE_COMPLETED, i * 1_000L))
            for (i in 21..40) add(DownloadStatus("saved/$i", Download.STATE_FAILED, 500L))
        }
        tracker.recordBatch(phone, batch)
        assertEquals(1, publishes)
        assertEquals(20L, lastDone)
        assertEquals(210_000L, lastBytes)
        assertEquals(0, phoneIndex.getCalls)

        // Updating an existing completed row adjusts the running total accurately.
        tracker.record(phone, DownloadStatus("saved/1", Download.STATE_COMPLETED, 2_500L))
        assertEquals(20L, lastDone)
        assertEquals(211_500L, lastBytes)
        assertEquals(0, phoneIndex.getCalls)
    }

    @Test fun phoneOnlyRemovalReadsNoIndexAndCleansOwnExtrasOnly() {
        val removedExtras = ArrayList<String>()
        var lastDone = -1L
        var lastBytes = -1L
        val tracker = DownloadSummaryTracker(
            phone = phone,
            otherCard = { null },
            removeOwnExtras = { removedExtras += it },
            publishMarks = { done, bytes -> lastDone = done; lastBytes = bytes },
        )
        tracker.recordBatch(phone, listOf(
            DownloadStatus("saved/own", Download.STATE_COMPLETED, 4_000L),
            DownloadStatus("http://192.168.1.2:7814/7", Download.STATE_COMPLETED, 6_000L),
        ))
        phoneIndex.getCalls = 0
        tracker.removed(phone, download("saved/own", Download.STATE_COMPLETED, 4_000L))
        assertEquals(listOf("saved/own"), removedExtras)
        assertEquals(1L, lastDone)
        assertEquals(6_000L, lastBytes)
        assertEquals(0, phoneIndex.getCalls)

        tracker.removed(phone, download("http://192.168.1.2:7814/7", Download.STATE_COMPLETED, 6_000L))
        assertEquals(listOf("saved/own"), removedExtras)
        assertEquals(0L, lastDone)
        assertEquals(0L, lastBytes)
        assertEquals(0, phoneIndex.getCalls)
    }

    @Test fun sameIdOnCardPreservesCompletedAndProtectsExtrasWithAtMostOneOtherShelfRead() {
        val removedExtras = ArrayList<String>()
        var lastDone = -1L
        var lastBytes = -1L
        val tracker = DownloadSummaryTracker(
            phone = phone,
            otherCard = { card },
            removeOwnExtras = { removedExtras += it },
            publishMarks = { done, bytes -> lastDone = done; lastBytes = bytes },
        )
        val sharedComplete = "saved/both-complete"
        val sharedUnfinished = "saved/card-unfinished"
        val onlyPhone = "saved/only-phone"
        cardIndex.putDownload(download(sharedComplete, Download.STATE_COMPLETED, 5_000L))
        cardIndex.putDownload(download(sharedUnfinished, Download.STATE_STOPPED, 1_000L))

        tracker.recordBatch(phone, listOf(
            DownloadStatus(sharedComplete, Download.STATE_COMPLETED, 5_000L),
            DownloadStatus(sharedUnfinished, Download.STATE_COMPLETED, 3_000L),
            DownloadStatus(onlyPhone, Download.STATE_COMPLETED, 2_000L),
        ))
        phoneIndex.getCalls = 0
        cardIndex.getCalls = 0

        // Unfinished status on phone for a row still completed on card keeps it completed (reading only card once).
        tracker.record(phone, DownloadStatus(sharedComplete, Download.STATE_STOPPED, 0L))
        assertEquals(0, phoneIndex.getCalls)
        assertEquals(1, cardIndex.getCalls)
        assertEquals(3L, lastDone)
        assertEquals(10_000L, lastBytes)

        // Removing sharedComplete on phone reads only card once and keeps it completed and extras intact.
        tracker.removed(phone, download(sharedComplete, Download.STATE_COMPLETED, 5_000L))
        assertEquals(0, phoneIndex.getCalls)
        assertEquals(2, cardIndex.getCalls)
        assertEquals(3L, lastDone)
        assertEquals(10_000L, lastBytes)
        assertTrue(removedExtras.isEmpty())

        // Removing sharedUnfinished on phone reads only card once; card still holds it so extras stay,
        // while completed count/bytes drop.
        tracker.removed(phone, download(sharedUnfinished, Download.STATE_COMPLETED, 3_000L))
        assertEquals(0, phoneIndex.getCalls)
        assertEquals(3, cardIndex.getCalls)
        assertEquals(2L, lastDone)
        assertEquals(7_000L, lastBytes)
        assertTrue(removedExtras.isEmpty())

        // Removing onlyPhone reads only card once, finds it absent, and cleans up extras.
        tracker.removed(phone, download(onlyPhone, Download.STATE_COMPLETED, 2_000L))
        assertEquals(0, phoneIndex.getCalls)
        assertEquals(4, cardIndex.getCalls)
        assertEquals(1L, lastDone)
        assertEquals(5_000L, lastBytes)
        assertEquals(listOf(onlyPhone), removedExtras)
    }

    @Test fun unreadableOtherShelfKeepsExtrasSafe() {
        val removedExtras = ArrayList<String>()
        val tracker = DownloadSummaryTracker(
            phone = phone,
            otherCard = { card },
            removeOwnExtras = { removedExtras += it },
            publishMarks = { _, _ -> },
        )
        tracker.record(phone, DownloadStatus("saved/fragile", Download.STATE_COMPLETED, 1_000L))
        cardIndex.throwOnGet = true
        tracker.removed(phone, download("saved/fragile", Download.STATE_COMPLETED, 1_000L))
        assertTrue("Unreadable other shelf must not delete cover/lyrics", removedExtras.isEmpty())
    }

    private fun download(id: String, state: Int, bytes: Long): Download {
        val req = DownloadRequest.Builder(id, Uri.parse("http://127.0.0.1:7814/api1/file/1"))
            .setCustomCacheKey(id).build()
        val progress = androidx.media3.exoplayer.offline.DownloadProgress().apply { bytesDownloaded = bytes }
        return Download(req, state, 1L, 1L, bytes, Download.STOP_REASON_NONE, Download.FAILURE_REASON_NONE, progress)
    }

    private class CountingIndex(private val actual: DefaultDownloadIndex) : WritableDownloadIndex by actual {
        var getCalls = 0
        var throwOnGet = false
        override fun getDownload(id: String): Download? {
            getCalls++
            if (throwOnGet) throw IOException("Injected read error")
            return actual.getDownload(id)
        }
    }
}
