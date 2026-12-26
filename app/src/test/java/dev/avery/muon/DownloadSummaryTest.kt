package dev.avery.muon

import android.content.Context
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
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class DownloadSummaryTest {
    @get:Rule val folders = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val storeField = OfflineStore::class.java.getDeclaredField("store").apply { isAccessible = true }
    private val saverField = OfflineStore::class.java.getDeclaredField("saver").apply { isAccessible = true }
    private var previousStore: Any? = null
    private lateinit var database: StandaloneDatabaseProvider
    private lateinit var phoneCache: SimpleCache
    private lateinit var cardCache: SimpleCache
    private lateinit var cardIndex: CountingIndex
    private lateinit var cardManager: DownloadManager
    private lateinit var card: Shelf
    private lateinit var store: OfflineStore.Store
    private val removedArt = ArrayList<String>()
    private val removedLyrics = ArrayList<String>()

    private val unusedDownloader = DownloaderFactory {
        object : Downloader {
            override fun download(progressListener: Downloader.ProgressListener?) = error("unused")
            override fun cancel() = Unit
            override fun remove() = Unit
        }
    }

    @Before fun setUp() {
        database = StandaloneDatabaseProvider(app)
        phoneCache = SimpleCache(folders.newFolder("phone"), NoOpCacheEvictor(), database).apply { checkInitialization() }
        cardCache = SimpleCache(folders.newFolder("card"), NoOpCacheEvictor(), database).apply { checkInitialization() }
        cardIndex = CountingIndex(DefaultDownloadIndex(database, "summary_card"))
        cardManager = DownloadManager(app, cardIndex, unusedDownloader)
        card = Shelf(cardCache, cardManager, MuonCardDownloadService::class.java)

        val direct = Executor { it.run() }
        val artDir = folders.newFolder("art").canonicalFile
        val lyricsDir = folders.newFolder("lyrics").canonicalFile
        val extras = PlayedExtras(DownloadArt(folders.newFolder("played-art").canonicalFile),
            SavedLyrics(folders.newFolder("played-lyrics").canonicalFile, PLAYED_ENTRY_SALT), direct) { _, _ -> null }
        val ready = OfflineStore.PreparedStorage(
            context = app,
            prefs = app.getSharedPreferences("summary-test", Context.MODE_PRIVATE),
            database = database,
            limit = DEFAULT_CACHE_LIMIT,
            claims = PlayedClaims(),
            played = PlayedSongEvictor(DEFAULT_CACHE_LIMIT) {},
            phone = OfflineStore.PreparedShelf(phoneCache, "summary_phone", MuonDownloadService::class.java) { true },
            card = null,
            cardFolder = null,
            art = DownloadArt(artDir),
            artwork = DownloadArtworkWork(direct, { _, _ -> }, { removedArt += it }),
            lyrics = SavedLyrics(lyricsDir, SAVED_ENTRY_SALT),
            lyricsWork = DownloadArtworkWork(direct, { _, _ -> }, { removedLyrics += it }),
            extras = extras,
        )
        store = bindPreparedStorage(ready) { _, _, _ -> }
        store.card = card
        previousStore = storeField.get(null)
        storeField.set(null, store)
        (saverField.get(null) as ExecutorService).submit {}.get(10, TimeUnit.SECONDS)
        DownloadMarks.done = 0L
        DownloadMarks.bytes = 0L
    }

    @After fun tearDown() {
        try {
            (saverField.get(null) as ExecutorService).submit {}.get(10, TimeUnit.SECONDS)
        } finally {
            storeField.set(null, previousStore)
            store.phone.manager.release()
            cardManager.release()
            phoneCache.release()
            cardCache.release()
            database.close()
        }
    }

    @Test fun recordMaintainsRunningTotalAndSkipsDbReadsForUnfinishedRowsNotCompleted() {
        cardIndex.getCalls = 0
        for (i in 1..20) store.record(DownloadStatus("saved/$i", Download.STATE_COMPLETED, i * 1_000L))
        for (i in 21..40) store.record(DownloadStatus("saved/$i", Download.STATE_FAILED, 500L))
        assertEquals(20L, DownloadMarks.done)
        assertEquals(210_000L, DownloadMarks.bytes)
        assertEquals(0, cardIndex.getCalls)

        store.record(DownloadStatus("saved/1", Download.STATE_COMPLETED, 2_500L))
        assertEquals(20L, DownloadMarks.done)
        assertEquals(211_500L, DownloadMarks.bytes)
        assertEquals(0, cardIndex.getCalls)
    }

    @Test fun aSongSavedTwiceCountsOnceUntilItsLastCopyIsGone() {
        val song = SavedSongKey("http://127.0.0.1:7814", 7L, "Title", "Artist", "Album", "Artist", "1", 200_000L)
        store.record(DownloadStatus("saved/first", Download.STATE_COMPLETED, 3_000L, song))
        store.record(DownloadStatus("saved/second", Download.STATE_COMPLETED, 2_000L, song))
        store.record(DownloadStatus("saved/other", Download.STATE_COMPLETED, 1_000L, song.copy(title = "Title (Live)")))
        store.record(DownloadStatus("saved/second", Download.STATE_COMPLETED, 2_000L, song))
        assertEquals(2L, DownloadMarks.done)
        assertEquals(6_000L, DownloadMarks.bytes)

        store.removed(download("saved/first", Download.STATE_COMPLETED, 3_000L))
        assertEquals(2L, DownloadMarks.done)
        assertEquals(3_000L, DownloadMarks.bytes)

        store.removed(download("saved/second", Download.STATE_COMPLETED, 2_000L))
        assertEquals(1L, DownloadMarks.done)
        assertEquals(1_000L, DownloadMarks.bytes)
    }

    @Test fun aFinishedDownloadsStatusNamesItsSong() {
        val track = TauonTrack(7L, "Title", "Artist", "Album", 200_000L, playable = true, hasLyrics = false,
            albumArtist = "Artist", trackNumber = "1")
        val request = DownloadRequest.Builder("saved/first", Uri.parse("http://127.0.0.1:7814/api1/file/7"))
            .setData(encodeSong(track)).build()
        val status = DownloadStatus.of(Download(request, Download.STATE_COMPLETED, 1L, 1L, 1L,
            Download.STOP_REASON_NONE, Download.FAILURE_REASON_NONE))
        assertEquals(SavedSongKey.of("http://127.0.0.1:7814", track), status.song)
    }

    @Test fun removedReadsCardOnceAndProtectsSameIdAndUnreadableRows() {
        val sharedComplete = "saved/both-complete"
        val sharedUnfinished = "saved/card-unfinished"
        val onlyPhone = "saved/only-phone"
        val fragile = "saved/fragile"
        cardIndex.putDownload(download(sharedComplete, Download.STATE_COMPLETED, 5_000L))
        cardIndex.putDownload(download(sharedUnfinished, Download.STATE_STOPPED, 1_000L))

        store.record(DownloadStatus(sharedComplete, Download.STATE_COMPLETED, 5_000L))
        store.record(DownloadStatus(sharedUnfinished, Download.STATE_COMPLETED, 3_000L))
        store.record(DownloadStatus(onlyPhone, Download.STATE_COMPLETED, 2_000L))
        store.record(DownloadStatus(fragile, Download.STATE_COMPLETED, 4_000L))
        cardIndex.getCalls = 0

        // Still complete on card: read once, stays completed, cover/lyrics stay.
        store.removed(download(sharedComplete, Download.STATE_COMPLETED, 5_000L))
        assertEquals(1, cardIndex.getCalls)
        assertEquals(4L, DownloadMarks.done)
        assertEquals(14_000L, DownloadMarks.bytes)
        assertTrue(removedArt.isEmpty())
        assertTrue(removedLyrics.isEmpty())

        // Unfinished row still held on card: read once, count/bytes drop, cover/lyrics stay.
        store.removed(download(sharedUnfinished, Download.STATE_COMPLETED, 3_000L))
        assertEquals(2, cardIndex.getCalls)
        assertEquals(3L, DownloadMarks.done)
        assertEquals(11_000L, DownloadMarks.bytes)
        assertTrue(removedArt.isEmpty())
        assertTrue(removedLyrics.isEmpty())

        // Absent on both shelves: read once, count/bytes drop, cover/lyrics removed.
        store.removed(download(onlyPhone, Download.STATE_COMPLETED, 2_000L))
        assertEquals(3, cardIndex.getCalls)
        assertEquals(2L, DownloadMarks.done)
        assertEquals(9_000L, DownloadMarks.bytes)
        assertEquals(listOf(onlyPhone), removedArt)
        assertEquals(listOf(onlyPhone), removedLyrics)

        // Failed read on card counts as held: cover/lyrics are not deleted.
        cardIndex.throwOnGet = true
        store.removed(download(fragile, Download.STATE_COMPLETED, 4_000L))
        assertEquals(4, cardIndex.getCalls)
        assertEquals(1L, DownloadMarks.done)
        assertEquals(5_000L, DownloadMarks.bytes)
        assertEquals(listOf(onlyPhone), removedArt)
        assertEquals(listOf(onlyPhone), removedLyrics)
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
