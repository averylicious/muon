package dev.avery.muon

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadCursor
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.offline.Downloader
import androidx.media3.exoplayer.offline.DownloaderFactory
import androidx.media3.exoplayer.offline.WritableDownloadIndex
import androidx.media3.exoplayer.scheduler.Requirements
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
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
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class DirectDownloadsTest {
    @get:Rule val folders = TemporaryFolder()
    private lateinit var database: StandaloneDatabaseProvider
    private lateinit var rawPhoneIndex: DefaultDownloadIndex
    private lateinit var rawCardIndex: DefaultDownloadIndex
    private lateinit var phoneIndex: FaultyIndex
    private lateinit var cardIndex: FaultyIndex
    private lateinit var phone: Shelf
    private lateinit var card: Shelf
    private lateinit var store: OfflineStore.Store
    private val services = mutableListOf<ServiceController<*>>()
    private val storeField = OfflineStore::class.java.getDeclaredField("store").apply { isAccessible = true }
    private var previousStore: Any? = null
    private val app get() = RuntimeEnvironment.getApplication()
    private val endpoint = ServerEndpoint.parse("192.168.1.20")
    private val payload = ByteArray(64) { (it % 251).toByte() }
    private val fetchedCovers = CopyOnWriteArrayList<String>()
    private val askedCovers = CopyOnWriteArrayList<String>()
    private val askedLyrics = CopyOnWriteArrayList<String>()
    private val removedCovers = CopyOnWriteArrayList<String>()
    private val fetchedLyrics = CopyOnWriteArrayList<String>()
    private val removedLyrics = CopyOnWriteArrayList<String>()
    @Volatile private var cardAvailable = true
    @Volatile private var holdDownload: CountDownLatch? = null
    @Volatile private var downloadRule: (DownloadRequest) -> Unit = {}

    @Before fun setUp() {
        DownloadService.clearDownloadManagerHelpers()
        database = StandaloneDatabaseProvider(app)
        rawPhoneIndex = DefaultDownloadIndex(database, "direct_phone")
        rawCardIndex = DefaultDownloadIndex(database, "direct_card")
        phoneIndex = FaultyIndex(rawPhoneIndex)
        cardIndex = FaultyIndex(rawCardIndex)
        phone = shelf("phone", phoneIndex, MuonDownloadService::class.java) { true }
        card = shelf("card", cardIndex, MuonCardDownloadService::class.java) { cardAvailable }
        val direct = Executor { it.run() }
        val artwork = DownloadArtworkWork(direct, { id, from -> fetchedCovers += id; askedCovers += from }, { id -> removedCovers += id })
        val lyricsWork = DownloadArtworkWork(direct, { id, from -> fetchedLyrics += id; askedLyrics += from }, { id -> removedLyrics += id })
        val prefs = app.getSharedPreferences("direct-downloads-fixture", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        store = OfflineStore.Store(
            phone = phone,
            art = DownloadArt(folders.newFolder("art")),
            played = PlayedSongEvictor(DEFAULT_CACHE_LIMIT) {},
            prefs = prefs,
            database = database,
            record = {},
            removed = { download ->
                val id = download.request.id
                if (id.startsWith(NEW_SAVE_PREFIX)) {
                    artwork.remove(id)
                    lyricsWork.remove(id)
                }
            },
            artwork = artwork,
            lyricsWork = lyricsWork,
            notify = { OfflineStore.notice(app, it) },
        )
        store.card = card
        previousStore = storeField.get(null)
        storeField.set(null, store)
        val main = Handler(Looper.getMainLooper())
        watchShelf(phone, store, main)
        watchShelf(card, store, main)
        awaitSettledAndDrain(phone.manager)
        awaitSettledAndDrain(card.manager)
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (store.bootstrapPending > 0 && System.nanoTime() < deadline) {
            Thread.sleep(5)
            shadowOf(Looper.getMainLooper()).idle()
        }
        assertEquals(0, store.bootstrapPending)
        drainStartedServices()
    }

    @After fun tearDown() {
        try {
            holdDownload?.countDown()
            awaitSaver()
            shadowOf(Looper.getMainLooper()).idle()
            services.asReversed().forEach { it.destroy() }
            storeField.set(null, previousStore)
            phone.manager.release()
            card.manager.release()
            card.cache.release()
            phone.cache.release()
            DownloadService.clearDownloadManagerHelpers()
            SaveBatches.batch?.let { SaveBatches.clear(it) }
        } finally { database.close() }
    }

    @Test fun savingOneSongAndAnAlbumListsSeparateCopiesWithOwnIdsCoversAndLyrics() {
        OfflineStore.add(app, endpoint, listOf(track(1)))
        awaitAll()
        assertEquals("Saving “${track(1).title}”", ShadowToast.getTextOfLatestToast())
        val started = drainStartedServices()
        assertTrue(started.isNotEmpty())
        assertTrue(started.all { it.action == DownloadService.ACTION_INIT })

        // Two quick taps run in order on saver without any busy refusal; track 1 is already saved and skipped.
        OfflineStore.add(app, endpoint, listOf(track(1), track(2), track(3)), batchKey = "album:a")
        OfflineStore.add(app, endpoint, listOf(track(4)), batchKey = "album:a")
        awaitAll()

        val entries = OfflineStore.savedEntries(app)
        assertEquals(4, entries.size)
        assertTrue(entries.all { it.complete })
        val ids = entries.map { it.ref.requestId }
        assertEquals(4, ids.toSet().size)
        assertTrue(ids.all { it.startsWith(NEW_SAVE_PREFIX) })
        assertTrue(entries.all { it.ref.key == it.ref.requestId })
        assertEquals(ids.toSet(), fetchedCovers.toSet())
        assertEquals(ids.toSet(), fetchedLyrics.toSet())
        assertEquals(3, SaveBatches.batch?.totalCount)
        assertEquals(3, SaveBatches.batch?.doneCount)
        assertTrue(SaveBatches.batch?.justFinished == true)
    }

    @Test fun undoTakesBackOnlyTheSaveItCameWithAndMuonSaysItWhileOnScreen() {
        OfflineStore.add(app, endpoint, listOf(track(1)))
        awaitAll()
        val before = OfflineStore.savedEntries(app).map { it.ref }
        val toasts = ShadowToast.shownToastCount()
        val heard = ArrayList<StoreNotice>()
        val screen = CoroutineScope(Dispatchers.Unconfined).launch { OfflineStore.notices.collect { heard += it } }
        try {
            OfflineStore.add(app, endpoint, listOf(track(1), track(2), track(3)))
            awaitAll()
            assertEquals("Saving 2 songs. 1 was already saved.", heard.single().text)
            assertEquals(toasts, ShadowToast.shownToastCount())
            assertEquals(3, OfflineStore.savedEntries(app).size)
            requireNotNull(heard.single().undo)()
            awaitAll()
            assertEquals(before, OfflineStore.savedEntries(app).map { it.ref })
        } finally { screen.cancel() }
    }

    @Test fun coversAndLyricsAreAskedForOnceTheSongIsHere() {
        val hold = CountDownLatch(1)
        holdDownload = hold
        OfflineStore.add(app, endpoint, listOf(track(1)))
        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(fetchedCovers.isEmpty() && fetchedLyrics.isEmpty())
        hold.countDown()
        awaitAll()
        val id = OfflineStore.savedEntries(app).single().ref.requestId
        assertEquals(listOf(id to "${endpoint.origin}/api1/pic/medium/1"), fetchedCovers.zip(askedCovers))
        assertEquals(listOf(id to "${endpoint.origin}/1"), fetchedLyrics.zip(askedLyrics))
    }

    @Test fun savingWholeLibraryOf1000TracksCompletesEveryCopyCoverLyricsAndProgress() {
        val total = 1_000
        val library = (1..total).map { track(it.toLong()) }
        OfflineStore.add(app, endpoint, library, batchKey = "playlist:all")
        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Saving $total songs", ShadowToast.getTextOfLatestToast())
        assertEquals(total, SaveBatches.batch?.totalCount)

        awaitSettledLong(phone.manager, 60)
        val entries = OfflineStore.savedEntries(app)
        assertEquals(total, entries.size)
        assertTrue(entries.all { it.complete })
        assertEquals(total, entries.map { it.ref.requestId }.toSet().size)
        assertEquals(total, fetchedCovers.size)
        assertEquals(total, fetchedLyrics.size)
        assertEquals(total, SaveBatches.batch?.doneCount)
        assertTrue(SaveBatches.batch?.justFinished == true)
    }

    @Test fun clearingDownloadsRightAfterStartingABigSaveLeavesNothingBehind() {
        val total = 100
        // Case A: Clear downloads queued before the save's main-thread handover has even run.
        val holdFirst = CountDownLatch(1)
        holdDownload = holdFirst
        OfflineStore.add(app, endpoint, (1..total).map { track(it.toLong()) }, batchKey = "playlist:clear-early")
        OfflineStore.removeAll(app)
        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("Removing $total saved copies.", ShadowToast.getTextOfLatestToast())
        holdFirst.countDown()
        awaitSettledLong(phone.manager, 60)
        assertEquals(0, countDownloads(rawPhoneIndex))
        assertTrue(phone.cache.keys.isEmpty())
        assertTrue(OfflineStore.savedEntries(app).isEmpty())
        assertTrue(SaveBatches.batch?.justFinished == true)

        // Case B: Clear downloads called right after addDownload ran on main while downloads are still in flight.
        val holdSecond = CountDownLatch(1)
        holdDownload = holdSecond
        OfflineStore.add(app, endpoint, (1..total).map { track(it.toLong()) }, batchKey = "playlist:clear-mid")
        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()
        OfflineStore.removeAll(app)
        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()
        holdSecond.countDown()
        awaitSettledLong(phone.manager, 60)
        assertEquals(0, countDownloads(rawPhoneIndex))
        assertTrue(phone.cache.keys.isEmpty())
        assertTrue(OfflineStore.savedEntries(app).isEmpty())
        assertTrue(SaveBatches.batch?.justFinished == true)
    }

    @Test fun deletingOneCopyRemovesItSilentlyAndDeletingAllRemovesEverySoleOwnedCopy() {
        OfflineStore.add(app, endpoint, listOf(track(1), track(2), track(3)))
        awaitAll()
        val entries = OfflineStore.savedEntries(app)
        assertEquals(3, entries.size)
        val toastsBefore = ShadowToast.shownToastCount()

        OfflineStore.removeSaved(app, entries.first().ref)
        awaitAll()
        assertEquals("Single delete that works shows no notice", toastsBefore, ShadowToast.shownToastCount())
        assertEquals(2, OfflineStore.savedEntries(app).size)
        assertNull(rawPhoneIndex.getDownload(entries.first().ref.requestId))
        assertTrue(phone.cache.getCachedSpans(entries.first().ref.key).isEmpty())
        assertTrue(entries.first().ref.requestId in removedCovers)
        assertTrue(entries.first().ref.requestId in removedLyrics)

        OfflineStore.removeAll(app)
        awaitAll()
        assertEquals("Removing 2 saved copies.", ShadowToast.getTextOfLatestToast())
        assertTrue(OfflineStore.savedEntries(app).isEmpty())
        assertTrue(phone.cache.keys.isEmpty())
    }

    @Test fun deletingTheSongThatIsPlayingRemovesItWithoutBreakingTheActiveReader() {
        OfflineStore.add(app, endpoint, listOf(track(7)))
        awaitAll()
        val entry = OfflineStore.savedEntries(app).single()

        val source = OfflineDataSource { routeOfflineRequest(it, phone, card) }
        val read = ByteArray(payload.size)
        source.open(DataSpec.Builder().setUri(Uri.parse(entry.ref.handle)).build())
        try {
            val firstHalf = source.read(read, 0, 16)
            assertTrue(firstHalf > 0)
            OfflineStore.removeSaved(app, entry.ref)
            awaitSaver()
            shadowOf(Looper.getMainLooper()).idle()
            var offset = firstHalf
            while (offset < read.size) {
                val n = source.read(read, offset, read.size - offset)
                if (n <= 0) break
                offset += n
            }
            assertEquals(payload.size, offset)
            assertArrayEquals(payload, read)
        } finally {
            source.close()
        }
        awaitSettledAndDrain(phone.manager)
        assertNull(rawPhoneIndex.getDownload(entry.ref.requestId))
        assertTrue(OfflineStore.savedEntries(app).isEmpty())
    }

    @Test fun aliasedRowSharingAudioIsKeptOnSingleDeleteAndClearWithMessage() {
        val sharedId = "saved/shared"
        seedCompleted(phone, rawPhoneIndex, sharedId, track(5))
        val alias = DownloadRequest.Builder("hidden/" + "x".repeat(1200),
            Uri.parse(endpoint.url("/api1/fileopus/5"))).setCustomCacheKey(sharedId).build()
        rawPhoneIndex.putDownload(Download(alias, Download.STATE_FAILED, 1, 1, 0,
            Download.STOP_REASON_NONE, Download.FAILURE_REASON_UNKNOWN))

        val ref = requireNotNull(SavedRef.download(SavedShelf.Phone, sharedId, sharedId))
        OfflineStore.removeSaved(app, ref)
        awaitAll()
        assertEquals("Muon can't tell that copy's bytes belong to it alone, so it was kept.",
            ShadowToast.getTextOfLatestToast())
        assertNotNull(rawPhoneIndex.getDownload(sharedId))
        assertNotNull(rawPhoneIndex.getDownload(alias.id))
        assertTrue(phone.cache.isCached(sharedId, 0, payload.size.toLong()))

        OfflineStore.removeAll(app)
        awaitAll()
        assertEquals("2 saved copies were kept: Muon can't safely remove them in their current state.",
            ShadowToast.getTextOfLatestToast())
        assertNotNull(rawPhoneIndex.getDownload(sharedId))
        assertNotNull(rawPhoneIndex.getDownload(alias.id))
        assertTrue(phone.cache.isCached(sharedId, 0, payload.size.toLong()))
    }

    @Test fun eightConsecutiveFailuresStopQueuedRowsWithRetainedStopReasonForRetry() {
        downloadRule = failThenHang(8) { throw IOException("Tauon closed") }
        OfflineStore.add(app, endpoint, (1..15).map { track(it.toLong()) }, batchKey = "album:fail")
        awaitAll()

        val rows = allRows(rawPhoneIndex)
        assertEquals(15, rows.size)
        val failed = rows.filter { it.state == Download.STATE_FAILED }
        val stopped = rows.filter { it.state == Download.STATE_STOPPED && it.stopReason == RETAINED_STOP_REASON }
        assertEquals(8, failed.size)
        assertEquals(7, stopped.size)

        val entries = OfflineStore.savedEntries(app)
        assertEquals(15, entries.size)
        assertTrue(entries.all { it.canRetry })
        assertTrue(SaveBatches.batch?.justFinished == true)
        assertEquals("Stopped saving after repeated download failures.", ShadowToast.getTextOfLatestToast())
    }

    @Test fun oneCompletedDownloadResetsTheConsecutiveFailureCount() {
        phone.manager.maxParallelDownloads = 1
        val attempts = AtomicInteger(0)
        downloadRule = { if (attempts.incrementAndGet() != 8) throw IOException("Transient failure") }
        OfflineStore.add(app, endpoint, (1..15).map { track(it.toLong()) })
        awaitAll()

        val rows = allRows(rawPhoneIndex)
        assertEquals(15, rows.size)
        assertEquals(1, rows.count { it.state == Download.STATE_COMPLETED })
        assertEquals(14, rows.count { it.state == Download.STATE_FAILED })
        assertEquals(0, rows.count { it.state == Download.STATE_STOPPED })
    }

    @Test fun cardRemovedMidSaveStopsQueuedRowsAndSaysCardUnavailable() {
        card.manager.maxParallelDownloads = 1
        OfflineStore.setStoreOnCard(app, true)
        downloadRule = failThenHang(1) {
            cardAvailable = false
            throw IOException("Card removed")
        }
        OfflineStore.add(app, endpoint, (1..10).map { track(it.toLong()) })
        awaitAll()

        val rows = allRows(rawCardIndex)
        assertEquals(10, rows.size)
        assertEquals(1, rows.count { it.state == Download.STATE_FAILED })
        assertEquals(9, rows.count { it.state == Download.STATE_STOPPED && it.stopReason == RETAINED_STOP_REASON })
        assertEquals("The SD card isn't available, so saving stopped.", ShadowToast.getTextOfLatestToast())
    }

    @Test fun missingSdCardSavesNothingAndDeletingWhileCardIsOutSaysSo() {
        seedCompleted(card, rawCardIndex, "saved/on-card", track(1))
        seedCompleted(phone, rawPhoneIndex, "saved/on-phone", track(2))
        val cardRef = requireNotNull(SavedRef.download(SavedShelf.Card, "saved/on-card", "saved/on-card"))
        OfflineStore.setStoreOnCard(app, true)
        cardAvailable = false

        OfflineStore.add(app, endpoint, listOf(track(3)))
        awaitAll()
        assertEquals(1, countDownloads(rawPhoneIndex))
        assertEquals(1, countDownloads(rawCardIndex))
        assertEquals(
            "The SD card isn't available, so nothing was saved. Try again when it's back, " +
                "or turn off Store on SD card in Settings to save to the phone.",
            ShadowToast.getTextOfLatestToast(),
        )

        OfflineStore.removeSaved(app, cardRef)
        awaitAll()
        assertNotNull(rawCardIndex.getDownload("saved/on-card"))
        assertEquals("SD card unavailable or unreadable. Check the card and try again.",
            ShadowToast.getTextOfLatestToast())

        OfflineStore.removeAll(app)
        awaitAll()
        assertNull(rawPhoneIndex.getDownload("saved/on-phone"))
        assertNotNull(rawCardIndex.getDownload("saved/on-card"))
        assertEquals("The SD card isn't available, so its saved copies weren't removed.",
            ShadowToast.getTextOfLatestToast())
    }

    @Test fun unreadableIndexRemovesNothingFromThatShelfAndSaysSo() {
        seedCompleted(phone, rawPhoneIndex, "saved/phone-1", track(1))
        seedCompleted(phone, rawPhoneIndex, "saved/phone-2", track(2))
        seedCompleted(card, rawCardIndex, "saved/card-1", track(3))
        val phoneRef = requireNotNull(SavedRef.download(SavedShelf.Phone, "saved/phone-1", "saved/phone-1"))
        phoneIndex.failAtRow = 2

        OfflineStore.removeSaved(app, phoneRef)
        awaitAll()
        assertEquals(2, countDownloads(rawPhoneIndex))
        assertEquals("Saved copies couldn't be read. Try again or restart Muon.", ShadowToast.getTextOfLatestToast())
        assertTrue(phoneIndex.failing.isNotEmpty() && phoneIndex.failing.all { it.isClosed })

        OfflineStore.removeAll(app)
        awaitAll()
        assertEquals(2, countDownloads(rawPhoneIndex))
        assertEquals(0, countDownloads(rawCardIndex))
        assertEquals("Removing 1 saved copy. Couldn't check all saved copies. Check storage and retry.",
            ShadowToast.getTextOfLatestToast())
        assertTrue(phoneIndex.failing.all { it.isClosed })

        phoneIndex.failAtRow = 0
        OfflineStore.removeSaved(app, phoneRef)
        awaitAll()
        assertNull(rawPhoneIndex.getDownload("saved/phone-1"))
    }

    @Test fun retryRemovesOldRowOnlyAfterNewSaveIsHandedOverAndKeepsChangedSongs() {
        val original = track(10)
        val changed = track(11)
        val stoppedReq = DownloadRequest.Builder("saved/old-stopped", Uri.parse(endpoint.url("/api1/fileopus/10")))
            .setCustomCacheKey("saved/old-stopped").setData(encodeSong(original)).build()
        rawPhoneIndex.putDownload(Download(stoppedReq, Download.STATE_STOPPED, 1, 1, 0,
            RETAINED_STOP_REASON, Download.FAILURE_REASON_NONE))
        val changedReq = DownloadRequest.Builder("saved/old-changed", Uri.parse(endpoint.url("/api1/fileopus/11")))
            .setCustomCacheKey("saved/old-changed").setData(encodeSong(changed)).build()
        rawPhoneIndex.putDownload(Download(changedReq, Download.STATE_FAILED, 1, 1, 0,
            Download.STOP_REASON_NONE, Download.FAILURE_REASON_UNKNOWN))

        val stoppedRef = requireNotNull(SavedRef.download(SavedShelf.Phone, "saved/old-stopped", "saved/old-stopped"))

        // Target card unavailable: new save is not handed over, so the old row must stay.
        OfflineStore.setStoreOnCard(app, true)
        cardAvailable = false
        OfflineStore.retry(app, endpoint, listOf(stoppedRef to original))
        awaitAll()
        assertNotNull(rawPhoneIndex.getDownload("saved/old-stopped"))
        assertTrue(ShadowToast.getTextOfLatestToast().orEmpty().contains("SD card isn't available"))

        // Song changed in Tauon: nothing matched, old row stays.
        OfflineStore.setStoreOnCard(app, false)
        val changedEntry = OfflineStore.savedEntries(app).single { it.ref.requestId == "saved/old-changed" }
        assertNull(matchRetryTracks(listOf(changedEntry), listOf(changed.copy(title = "New title"))).single())
        OfflineStore.retry(app, endpoint, emptyList(), skippedChanged = 1)
        awaitAll()
        assertNotNull(rawPhoneIndex.getDownload("saved/old-changed"))
        assertEquals(RETRY_CHANGED_ONE, ShadowToast.getTextOfLatestToast())

        // Valid retry: new save completes under a fresh ID, old stopped row is removed, changed row stays.
        OfflineStore.retry(app, endpoint, listOf(stoppedRef to original), skippedChanged = 1)
        awaitAll()
        assertEquals("Queued one saved copy. It's in On this device. 1 song changed in Tauon and wasn't retried.",
            ShadowToast.getTextOfLatestToast())
        assertNull(rawPhoneIndex.getDownload("saved/old-stopped"))
        assertNotNull(rawPhoneIndex.getDownload("saved/old-changed"))
        val completed = allRows(rawPhoneIndex).filter { it.state == Download.STATE_COMPLETED }
        assertEquals(1, completed.size)
        assertNotEquals("saved/old-stopped", completed.single().request.id)
        assertEquals(SavedSongKey.of(original), completed.single().songKey())
    }

    @Test fun leavingMuonDuringASaveKeepsNotificationAndDownloadsGoing() {
        val hold = CountDownLatch(1)
        holdDownload = hold
        val service = Robolectric.buildService(MuonDownloadService::class.java).create().also(services::add)
        drainStartedServices()

        OfflineStore.add(app, endpoint, (1..4).map { track(it.toLong()) })
        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()
        val startIntent = drainStartedServices().single { it.component?.className == MuonDownloadService::class.java.name }
        assertEquals(DownloadService.ACTION_INIT, startIntent.action)
        service.get().onStartCommand(startIntent, 0, 1)

        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        while (phone.manager.currentDownloads.none { it.state == Download.STATE_DOWNLOADING }) {
            shadowOf(Looper.getMainLooper()).idle()
            check(System.nanoTime() < deadline) { "Download never entered STATE_DOWNLOADING" }
            Thread.sleep(5)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull(shadowOf(service.get()).lastForegroundNotification)
        assertEquals(2, shadowOf(service.get()).lastForegroundNotificationId)
        assertFalse(shadowOf(service.get()).isStoppedBySelf)

        // User leaves / swipes Muon away from recents.
        service.get().onTaskRemoved(Intent())
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse("Leaving Muon must not stop an active save", shadowOf(service.get()).isStoppedBySelf)
        assertNotNull(shadowOf(service.get()).lastForegroundNotification)

        hold.countDown()
        awaitSettledAndDrain(phone.manager)
        assertEquals(4, countDownloads(rawPhoneIndex, Download.STATE_COMPLETED))
        assertTrue("Service stops once all downloads finish", shadowOf(service.get()).isStoppedBySelf)
    }

    // The manager starts the next download before main hears of a failure, so later ones wait to be stopped.
    private fun failThenHang(failures: Int, fail: () -> Unit): (DownloadRequest) -> Unit {
        val attempts = AtomicInteger(0)
        return { if (attempts.incrementAndGet() <= failures) fail() else Thread.sleep(30_000) }
    }

    private fun track(id: Long, hasLyrics: Boolean = true) =
        TauonTrack(id, "Song $id", "Artist", "Album", 120_000, playable = true, hasLyrics = hasLyrics)

    private fun shelf(
        name: String,
        index: WritableDownloadIndex,
        service: Class<out DownloadService>,
        present: () -> Boolean,
    ): Shelf {
        val cache = SimpleCache(folders.newFolder(name), NoOpCacheEvictor(), database)
        cache.checkInitialization()
        val downloaders = DownloaderFactory { request ->
            object : Downloader {
                override fun download(progressListener: Downloader.ProgressListener?) {
                    holdDownload?.await(30, TimeUnit.SECONDS)
                    downloadRule(request)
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
        val manager = DownloadManager(app, index, downloaders)
        manager.maxParallelDownloads = 2
        manager.minRetryCount = 0
        manager.requirements = Requirements(0)
        manager.resumeDownloads()
        return Shelf(cache, manager, service, present)
    }

    private fun seedCompleted(shelf: Shelf, index: DefaultDownloadIndex, id: String, track: TauonTrack) {
        val hole = requireNotNull(shelf.cache.startReadWrite(id, 0, payload.size.toLong()))
        try {
            val file = shelf.cache.startFile(id, 0, payload.size.toLong())
            file.writeBytes(payload)
            shelf.cache.commitFile(file, payload.size.toLong())
        } finally { shelf.cache.releaseHoleSpan(hole) }
        shelf.cache.applyContentMetadataMutations(id,
            ContentMetadataMutations.setContentLength(ContentMetadataMutations(), payload.size.toLong()))
        val req = DownloadRequest.Builder(id, Uri.parse(endpoint.url("/api1/fileopus/${track.id}")))
            .setCustomCacheKey(id).setData(encodeSong(track)).build()
        index.putDownload(Download(req, Download.STATE_COMPLETED, 1, 1, payload.size.toLong(),
            Download.STOP_REASON_NONE, Download.FAILURE_REASON_NONE))
    }

    private fun allRows(index: DefaultDownloadIndex): List<Download> = buildList {
        index.getDownloads().use { cursor -> while (cursor.moveToNext()) add(cursor.download) }
    }

    private fun countDownloads(index: DefaultDownloadIndex, state: Int? = null): Int {
        var n = 0
        val cursor = if (state == null) index.getDownloads() else index.getDownloads(state)
        cursor.use { while (it.moveToNext()) n++ }
        return n
    }

    private fun drainStartedServices(): List<Intent> = buildList {
        val shadow = shadowOf(app)
        while (true) add(shadow.nextStartedService ?: break)
    }

    private fun awaitAll() {
        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()
        awaitSettledAndDrain(phone.manager)
        awaitSettledAndDrain(card.manager)
        // Second saver drain catches follow-up work (such as retry's old-row removal posted from main).
        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()
        awaitSettledAndDrain(phone.manager)
        awaitSettledAndDrain(card.manager)
    }

    private fun awaitSettledAndDrain(manager: DownloadManager) {
        awaitSettled(manager)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun awaitSettledLong(manager: DownloadManager, seconds: Long) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(seconds)
        while (true) {
            shadowOf(Looper.getMainLooper()).idle()
            if (manager.isInitialized && manager.isIdle) break
            check(System.nanoTime() < deadline) { "The manager did not settle within $seconds s" }
            Thread.sleep(5)
        }
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun awaitSaver() {
        val done = CountDownLatch(1)
        OfflineStore.saver.execute { done.countDown() }
        assertTrue(done.await(15, TimeUnit.SECONDS))
    }

    private class FaultyIndex(private val actual: DefaultDownloadIndex) : WritableDownloadIndex by actual {
        @Volatile var failAtRow = 0
        val failing = CopyOnWriteArrayList<DownloadCursor>()
        override fun getDownloads(vararg states: Int): DownloadCursor {
            val cursor = actual.getDownloads(*states)
            val row = failAtRow
            if (states.isNotEmpty() || row == 0) return cursor
            failing += cursor
            var reads = 0
            return object : DownloadCursor by cursor {
                override fun getDownload(): Download {
                    if (++reads == row) throw IllegalStateException("Injected index read failure")
                    return cursor.download
                }
            }
        }
    }
}
