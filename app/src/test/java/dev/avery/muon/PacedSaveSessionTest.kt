package dev.avery.muon

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.offline.Downloader
import androidx.media3.exoplayer.offline.DownloaderFactory
import androidx.media3.exoplayer.scheduler.Requirements
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowToast
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class PacedSaveSessionTest {
    @get:Rule val folders = TemporaryFolder()
    private lateinit var database: StandaloneDatabaseProvider
    private lateinit var phone: Shelf
    private lateinit var store: OfflineStore.Store
    private val services = mutableListOf<ServiceController<MuonDownloadService>>()
    private val storeField = OfflineStore::class.java.getDeclaredField("store").apply { isAccessible = true }
    private var previousStore: Any? = null
    private val app get() = RuntimeEnvironment.getApplication()
    private val payload = ByteArray(1024) { (it % 251).toByte() }
    private val failDownloads = AtomicBoolean(false)
    private val completedCovers = AtomicInteger(0)
    private val completedLyrics = AtomicInteger(0)
    @Volatile private var holdDownload: CountDownLatch? = null

    @Before fun setUp() {
        DownloadService.clearDownloadManagerHelpers()
        database = StandaloneDatabaseProvider(app)
        val cache = SimpleCache(folders.newFolder("phone"), NoOpCacheEvictor(), database)
        cache.checkInitialization()
        val downloaders = DownloaderFactory { request ->
            object : Downloader {
                override fun download(progressListener: Downloader.ProgressListener?) {
                    holdDownload?.await(10, TimeUnit.SECONDS)
                    if (failDownloads.get()) throw IOException("Simulated offline server")
                    val key = request.customCacheKey ?: request.id
                    val hole = requireNotNull(cache.startReadWrite(key, 0, payload.size.toLong()))
                    try {
                        val file = cache.startFile(key, 0, payload.size.toLong())
                        file.writeBytes(payload)
                        cache.commitFile(file, payload.size.toLong())
                    } finally { cache.releaseHoleSpan(hole) }
                    cache.applyContentMetadataMutations(key,
                        ContentMetadataMutations.setContentLength(ContentMetadataMutations(), payload.size.toLong()))
                }
                override fun cancel() = Unit
                override fun remove() { cache.removeResource(request.customCacheKey ?: request.id) }
            }
        }
        val manager = DownloadManager(app, DefaultDownloadIndex(database, "paced"), downloaders)
        manager.maxParallelDownloads = 2
        manager.minRetryCount = 0
        manager.requirements = Requirements(0)
        manager.resumeDownloads()
        phone = Shelf(cache, manager, MuonDownloadService::class.java)
        val direct = Executor { it.run() }
        val artwork = DownloadArtworkWork(direct, { _, _ -> completedCovers.incrementAndGet() }, {})
        val lyrics = DownloadArtworkWork(direct, { _, _ -> completedLyrics.incrementAndGet() }, {})
        store = OfflineStore.Store(
            phone = phone,
            art = DownloadArt(folders.newFolder("art")),
            played = PlayedSongEvictor(DEFAULT_CACHE_LIMIT) {},
            prefs = app.getSharedPreferences("paced-save-fixture", Context.MODE_PRIVATE),
            database = database,
            record = {},
            removed = {},
            artwork = artwork,
            lyricsWork = lyrics,
        )
        previousStore = storeField.get(null)
        storeField.set(null, store)
        watchShelf(phone, store, Handler(Looper.getMainLooper()))
        awaitSettledAndDrain(phone.manager)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (store.bootstrapPending > 0 && System.nanoTime() < deadline) {
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(0, store.bootstrapPending)
    }

    @After fun tearDown() {
        try {
            holdDownload?.countDown()
            store.cancelActiveSave?.invoke()
            awaitSaver()
            shadowOf(Looper.getMainLooper()).idle()
            services.asReversed().forEach { it.destroy() }
            storeField.set(null, previousStore)
            phone.manager.release()
            phone.cache.release()
            DownloadService.clearDownloadManagerHelpers()
            SaveBatches.batch?.let { SaveBatches.clear(it) }
        } finally { database.close() }
    }

    @Test fun fullLibrarySelectionOver128CompletesAcrossWavesAndClearsInOnePass() {
        val total = DOWNLOAD_COMMAND_COUNT + 22 // 150 > 128
        val service = service()
        drain()
        val tracks = (1..total).map { i ->
            TauonTrack(i.toLong(), "Song $i", "Artist", "Album", 120_000, playable = true, hasLyrics = true)
        }
        OfflineStore.add(app, ServerEndpoint.parse("192.168.1.20"), tracks, batchKey = "playlist:all")
        assertEquals(total, SaveBatches.batch?.totalCount)

        val waveSizes = ArrayList<Int>()
        var startId = 1
        while (true) {
            awaitSaver()
            shadowOf(Looper.getMainLooper()).idle()
            val sent = drain().filter { it.action == DownloadService.ACTION_ADD_DOWNLOAD }
            if (sent.isEmpty()) {
                if (!store.savePreparation.get()) break
                awaitSettledAndDrain(phone.manager)
                continue
            }
            check(waveSizes.size < 20) { "Save waves never ended" }
            assertTrue("Each wave stays within SAVE_WINDOW_COUNT", sent.size <= SAVE_WINDOW_COUNT)
            waveSizes += sent.size
            for (intent in sent) service.get().onStartCommand(intent, 0, startId++)
            awaitSettledAndDrain(phone.manager)
        }

        assertTrue("Multiple waves used", waveSizes.size >= 5)
        assertEquals(total, waveSizes.sum())
        assertEquals(total, completedCovers.get())
        assertEquals(total, completedLyrics.get())
        assertFalse(store.savePreparation.get())
        assertEquals(total, countDownloads(Download.STATE_COMPLETED))
        assertEquals(total, SaveBatches.batch?.doneCount)
        assertTrue(SaveBatches.batch?.justFinished == true)
        assertTrue(ShadowToast.getTextOfLatestToast().orEmpty().contains("Queued $total saved copies"))

        // Clear downloads removes all 150 rows in one pass (paced in windows of DOWNLOAD_REMOVAL_COUNT).
        val plan = OfflineStore.removeAllNow(app)
        assertEquals(OfflineStore.RemoveAllPlan(total, 0), plan)
        var removalWindows = 0
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            val removals = drain().filter { it.action == DownloadService.ACTION_REMOVE_DOWNLOAD }
            if (removals.isEmpty()) break
            check(++removalWindows < 60) { "Removal windows never ended" }
            assertTrue(removals.size <= DOWNLOAD_REMOVAL_COUNT)
            for (intent in removals) service.get().onStartCommand(intent, 0, startId++)
            awaitSettledAndDrain(phone.manager)
        }
        assertEquals(0, countDownloads())
        assertFalse(store.removalDelivery.busy)
    }

    @Test fun repeatedFailuresStopQueuingFurtherWaves() {
        failDownloads.set(true)
        val total = SAVE_WINDOW_COUNT * 3
        val service = service()
        drain()
        val tracks = (1..total).map { i -> TauonTrack(i.toLong(), "Song $i", "Artist", "Album", 120_000, true, false) }
        OfflineStore.add(app, ServerEndpoint.parse("192.168.1.20"), tracks, batchKey = "playlist:fail")

        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()
        val firstWave = drain().filter { it.action == DownloadService.ACTION_ADD_DOWNLOAD }
        assertEquals(SAVE_WINDOW_COUNT, firstWave.size)
        firstWave.forEachIndexed { i, intent -> service.get().onStartCommand(intent, 0, i + 1) }
        awaitSettledAndDrain(phone.manager)
        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue("No second wave after repeated failures", drain().filter { it.action == DownloadService.ACTION_ADD_DOWNLOAD }.isEmpty())
        assertFalse(store.savePreparation.get())
        assertEquals(SAVE_WINDOW_COUNT, countDownloads(Download.STATE_FAILED))
        assertTrue(ShadowToast.getTextOfLatestToast().orEmpty().contains("Stopped saving after repeated download failures"))
    }

    @Test fun clearDownloadsCancelsPendingMultiWaveSave() {
        val hold = CountDownLatch(1)
        holdDownload = hold
        val service = service()
        drain()
        val tracks = (1..(SAVE_WINDOW_COUNT * 2)).map { i -> TauonTrack(i.toLong(), "Song $i", "Artist", "Album", 120_000, true, false) }
        OfflineStore.add(app, ServerEndpoint.parse("192.168.1.20"), tracks, batchKey = "playlist:cancel")

        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()
        val firstWave = drain().filter { it.action == DownloadService.ACTION_ADD_DOWNLOAD }
        assertEquals(SAVE_WINDOW_COUNT, firstWave.size)
        firstWave.forEachIndexed { i, intent -> service.get().onStartCommand(intent, 0, i + 1) }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("Multi-wave save stays reserved between waves", store.savePreparation.get())

        OfflineStore.removeAll(app)
        assertFalse("Cancel hook releases savePreparation immediately between waves", store.savePreparation.get())
        hold.countDown()
        awaitSettledAndDrain(phone.manager)
        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue("No second wave is queued after Clear downloads", drain().filter { it.action == DownloadService.ACTION_ADD_DOWNLOAD }.isEmpty())
    }

    @Test fun savesStillOnTheirWayWhenDownloadsAreClearedAddNothing() {
        val service = service()
        drain()
        val tracks = (1..(SAVE_WINDOW_COUNT * 2)).map { i -> TauonTrack(i.toLong(), "Song $i", "Artist", "Album", 120_000, true, false) }
        OfflineStore.add(app, ServerEndpoint.parse("192.168.1.20"), tracks, batchKey = "playlist:late")
        awaitSaver()
        val firstWave = drain().filter { it.action == DownloadService.ACTION_ADD_DOWNLOAD }
        assertEquals(SAVE_WINDOW_COUNT, firstWave.size)
        val (early, late) = firstWave.withIndex().partition { it.index < 2 }
        early.forEach { (i, intent) -> service.get().onStartCommand(intent, 0, i + 1) }

        OfflineStore.removeAll(app)
        awaitSaver()
        late.forEach { (i, intent) -> service.get().onStartCommand(intent, 0, i + 1) }
        awaitSettledAndDrain(phone.manager)
        awaitSaver()

        assertTrue("${countDownloads()} rows", countDownloads() <= early.size)
        assertFalse(store.savePreparation.get())
        assertFalse(store.saveDelivery.busy)
        assertTrue("No second wave", drain().none { it.action == DownloadService.ACTION_ADD_DOWNLOAD })
    }

    @Test fun pausedManagerIdleDoesNotFloodNextWaveUntilDownloadsResume() {
        val service = service()
        phone.manager.pauseDownloads()
        awaitSettledAndDrain(phone.manager)
        drain()
        val tracks = (1..(SAVE_WINDOW_COUNT * 2)).map { i -> TauonTrack(i.toLong(), "Song $i", "Artist", "Album", 120_000, true, false) }
        OfflineStore.add(app, ServerEndpoint.parse("192.168.1.20"), tracks, batchKey = "playlist:paused")

        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()
        val firstWave = drain().filter { it.action == DownloadService.ACTION_ADD_DOWNLOAD }
        assertEquals(SAVE_WINDOW_COUNT, firstWave.size)
        firstWave.forEachIndexed { i, intent -> service.get().onStartCommand(intent, 0, i + 1) }
        awaitSettledAndDrain(phone.manager)
        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()

        assertTrue("Paused manager idle must not queue wave 2 while wave 1 is still QUEUED",
            drain().filter { it.action == DownloadService.ACTION_ADD_DOWNLOAD }.isEmpty())

        phone.manager.resumeDownloads()
        awaitSettledAndDrain(phone.manager)
        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()
        val secondWave = drain().filter { it.action == DownloadService.ACTION_ADD_DOWNLOAD }
        assertEquals(SAVE_WINDOW_COUNT, secondWave.size)
        secondWave.forEachIndexed { i, intent -> service.get().onStartCommand(intent, 0, SAVE_WINDOW_COUNT + i + 1) }
        awaitSettledAndDrain(phone.manager)
        assertEquals(SAVE_WINDOW_COUNT * 2, countDownloads(Download.STATE_COMPLETED))
    }

    private fun countDownloads(state: Int? = null): Int {
        var n = 0
        val cursor = if (state == null) phone.manager.downloadIndex.getDownloads()
            else phone.manager.downloadIndex.getDownloads(state)
        cursor.use { while (it.moveToNext()) n++ }
        return n
    }

    private fun service(): ServiceController<MuonDownloadService> =
        Robolectric.buildService(MuonDownloadService::class.java).create().also(services::add)

    private fun drain(): List<Intent> = buildList {
        val shadow = shadowOf(app)
        while (true) add(shadow.nextStartedService ?: break)
    }

    private fun awaitSettledAndDrain(manager: DownloadManager) {
        awaitSettled(manager)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun awaitSaver() {
        val executor = OfflineStore::class.java.getDeclaredField("saver").apply { isAccessible = true }
            .get(null) as ExecutorService
        val done = CountDownLatch(1)
        executor.execute { done.countDown() }
        assertTrue(done.await(15, TimeUnit.SECONDS))
    }
}
