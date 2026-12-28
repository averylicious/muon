package dev.avery.muon

import android.content.Context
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
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowToast
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketException
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SavedSongsOnceTest {
    @get:Rule val folders = TemporaryFolder()
    private lateinit var database: StandaloneDatabaseProvider
    private lateinit var phoneIndex: CountingDownloadIndex
    private lateinit var cardIndex: CountingDownloadIndex
    private lateinit var phone: Shelf
    private lateinit var card: Shelf
    private lateinit var store: OfflineStore.Store
    private val storeField = OfflineStore::class.java.getDeclaredField("store").apply { isAccessible = true }
    private val copierField = OfflineStore::class.java.getDeclaredField("copier").apply { isAccessible = true }
    private var previousStore: Any? = null
    private val app get() = RuntimeEnvironment.getApplication()
    private val copier get() = copierField.get(null) as ExecutorService
    private val endpoint = ServerEndpoint.parse("192.168.1.20")
    private val newAddress = ServerEndpoint.parse("192.168.1.21")
    private val payload = ByteArray(64) { (it % 251).toByte() }
    private val cachedPayload = ByteArray(64) { ((it + 37) % 251).toByte() }
    private val collator = libraryCollator(Locale.US)
    @Volatile private var cardAvailable = true
    private val cardChecks = AtomicInteger()
    @Volatile private var holdDownload: CountDownLatch? = null

    @Before fun setUp() {
        DownloadService.clearDownloadManagerHelpers()
        database = StandaloneDatabaseProvider(app)
        phoneIndex = CountingDownloadIndex(DefaultDownloadIndex(database, "once_phone"))
        cardIndex = CountingDownloadIndex(DefaultDownloadIndex(database, "once_card"))
        phone = shelf("phone", phoneIndex, MuonDownloadService::class.java) { true }
        card = shelf("card", cardIndex, MuonCardDownloadService::class.java) { cardChecks.incrementAndGet(); cardAvailable }
        val prefs = app.getSharedPreferences("saved-songs-once-fixture", Context.MODE_PRIVATE)
        prefs.edit().clear().commit()
        store = OfflineStore.Store(
            phone = phone,
            art = DownloadArt(folders.newFolder("art")),
            played = PlayedSongEvictor(DEFAULT_CACHE_LIMIT) {},
            prefs = prefs,
            database = database,
            record = {},
            removed = {},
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
        SaveBatches.batch?.let { SaveBatches.clear(it) }
    }

    @After fun tearDown() {
        try {
            holdDownload?.countDown()
            awaitSaver()
            copier.submit {}.get(10, TimeUnit.SECONDS)
            shadowOf(Looper.getMainLooper()).idle()
            storeField.set(null, previousStore)
            phone.manager.release()
            card.manager.release()
            card.cache.release()
            phone.cache.release()
            DownloadService.clearDownloadManagerHelpers()
            SaveBatches.batch?.let { SaveBatches.clear(it) }
        } finally { database.close() }
    }

    @Test fun savingSkipsFinishedAndRunningDownloadsAndReportsExactNoticesAndBatchProgress() {
        val t1 = track(1); val t2 = track(2); val t3 = track(3); val t4 = track(4)
        OfflineStore.add(app, endpoint, listOf(t1))
        awaitAll()
        assertEquals(1, countDownloads(phoneIndex))

        // Saving the same single song again skips it and does not start a batch.
        OfflineStore.add(app, endpoint, listOf(t1), batchKey = "album:skip1")
        awaitAll()
        assertEquals(1, countDownloads(phoneIndex))
        assertEquals("That song is already saved.", ShadowToast.getTextOfLatestToast())
        assertNull(SaveBatches.batch)

        // Selection with 1 already saved and 2 new: batch progress counts only the 2 really saved.
        OfflineStore.add(app, endpoint, listOf(t1, t2, t3), batchKey = "album:mix1")
        awaitAll()
        assertEquals(3, countDownloads(phoneIndex))
        assertEquals("Saving 2 songs. 1 was already saved.",
            ShadowToast.getTextOfLatestToast())
        assertEquals(2, SaveBatches.batch?.totalCount)
        assertEquals(2, SaveBatches.batch?.doneCount)
        SaveBatches.batch?.let { SaveBatches.clear(it) }

        // Selection where every song is already saved.
        OfflineStore.add(app, endpoint, listOf(t1, t2, t3), batchKey = "album:all")
        awaitAll()
        assertEquals(3, countDownloads(phoneIndex))
        assertEquals("Those songs are already saved.", ShadowToast.getTextOfLatestToast())
        assertNull(SaveBatches.batch)

        // Selection with 3 already saved and 1 new.
        OfflineStore.add(app, endpoint, listOf(t1, t2, t3, t4), batchKey = "album:mix3")
        awaitAll()
        assertEquals(4, countDownloads(phoneIndex))
        assertEquals("Saving “${t4.title}”. 3 were already saved.",
            ShadowToast.getTextOfLatestToast())
        assertEquals(1, SaveBatches.batch?.totalCount)

        // Running download also blocks a second save.
        val t5 = track(5)
        val gate = CountDownLatch(1)
        holdDownload = gate
        OfflineStore.add(app, endpoint, listOf(t5), batchKey = "album:run")
        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()
        OfflineStore.add(app, endpoint, listOf(t5), batchKey = "album:run")
        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("That song is already saved.", ShadowToast.getTextOfLatestToast())
        assertEquals(1, SaveBatches.batch?.totalCount)
        gate.countDown()
        awaitAll()
        assertEquals(5, countDownloads(phoneIndex))

        // Finished download on an available SD card blocks saving to phone, unless the card is unavailable.
        val onCard = track(6)
        seedDownload(card, cardIndex, "saved/card-6", endpoint, onCard, Download.STATE_COMPLETED)
        OfflineStore.add(app, endpoint, listOf(onCard))
        awaitAll()
        assertEquals("That song is already saved.", ShadowToast.getTextOfLatestToast())
        assertEquals(5, countDownloads(phoneIndex))

        cardAvailable = false
        OfflineStore.add(app, endpoint, listOf(onCard))
        awaitAll()
        assertEquals("Saving “${onCard.title}”", ShadowToast.getTextOfLatestToast())
        assertEquals(6, countDownloads(phoneIndex))
    }

    @Test fun stoppingASaveKeepsFinishedSongsAndDropsTheRest() {
        val finished = track(1); val held = track(2); val other = track(3)
        OfflineStore.add(app, endpoint, listOf(finished), batchKey = "album:stop")
        awaitAll()
        val doneId = requireNotNull(SaveBatches.batch).requestIds.single()
        SaveBatches.batch?.let { SaveBatches.clear(it) }
        val gate = CountDownLatch(1)
        holdDownload = gate
        OfflineStore.add(app, endpoint, listOf(other))
        OfflineStore.add(app, endpoint, listOf(held), batchKey = "album:stop")
        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()
        // As if both had been saved with one tap.
        SaveBatches.accepted("album:stop", listOf(doneId))
        SaveBatches.settled(doneId)

        OfflineStore.stopSaving(app)
        assertNull(SaveBatches.batch)
        assertEquals("Stopped saving. Finished songs are kept.", ShadowToast.getTextOfLatestToast())
        gate.countDown()
        awaitAll()
        assertEquals(2, countDownloads(phoneIndex))
        assertEquals(Download.STATE_COMPLETED, phoneIndex.getDownload(doneId)?.state)

        // The dropped song can be saved again.
        OfflineStore.add(app, endpoint, listOf(finished, held), batchKey = "album:stop")
        awaitAll()
        assertEquals("Saving “${held.title}”. 1 was already saved.", ShadowToast.getTextOfLatestToast())
        assertEquals(3, countDownloads(phoneIndex))
    }

    @Test fun twoQuickTapsAndDuplicateSelectionSaveEachSongOnce() {
        // Two quick taps before main handover runs: pendingAdds remembers the first save's song key.
        val t1 = track(1)
        val gate = CountDownLatch(1)
        holdDownload = gate
        OfflineStore.add(app, endpoint, listOf(t1), batchKey = "album:quick")
        OfflineStore.add(app, endpoint, listOf(t1), batchKey = "album:quick")
        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals("That song is already saved.", ShadowToast.getTextOfLatestToast())
        assertEquals(1, SaveBatches.batch?.totalCount)
        gate.countDown()
        awaitAll()
        assertEquals(1, countDownloads(phoneIndex))

        // Selection holding the same song twice saves it once without falsely calling it already saved.
        val t2 = track(2); val t3 = track(3)
        SaveBatches.batch?.let { SaveBatches.clear(it) }
        OfflineStore.add(app, endpoint, listOf(t2, t3, t2), batchKey = "playlist:dups")
        awaitAll()
        assertEquals("Saving 2 songs", ShadowToast.getTextOfLatestToast())
        assertEquals(2, SaveBatches.batch?.totalCount)
        assertEquals(3, countDownloads(phoneIndex))
    }

    @Test fun stoppedOrFailedDownloadDoesNotBlockAFreshSave() {
        val stopped = track(10)
        val failed = track(11)
        seedDownload(phone, phoneIndex, "saved/stopped", endpoint, stopped, Download.STATE_STOPPED,
            stopReason = RETAINED_STOP_REASON, fullBytes = false)
        seedDownload(phone, phoneIndex, "saved/failed", endpoint, failed, Download.STATE_FAILED, fullBytes = false)

        OfflineStore.add(app, endpoint, listOf(stopped, failed))
        awaitAll()
        assertEquals("Saving 2 songs", ShadowToast.getTextOfLatestToast())
        assertEquals(2, countDownloads(phoneIndex, Download.STATE_COMPLETED))
    }

    @Test fun anOldDownloadFiledByTrackNumberDoesNotBlockAFreshSaveAndTheSongIsListedOnce() {
        val song = track(12)
        val oldId = downloadId(endpoint.origin, song.id)
        seedDownload(phone, phoneIndex, oldId, endpoint, song, Download.STATE_COMPLETED)

        OfflineStore.add(app, endpoint, listOf(song))
        awaitAll()
        assertEquals("Saving “${song.title}”", ShadowToast.getTextOfLatestToast())
        val listed = savedLibraryReady(OfflineStore.savedEntries(app)).items.single()
        assertTrue("The fresh copy is the one that plays", listed.ref.requestId.startsWith(NEW_SAVE_PREFIX))
        assertEquals(listOf(oldId), listed.otherRefs.map { it.requestId })
    }

    @Test fun retrySkipsSavingWhenFinishedDownloadExistsAndStillRemovesOldUnfinishedRow() {
        val song = track(20)
        seedDownload(phone, phoneIndex, "saved/done", endpoint, song, Download.STATE_COMPLETED)
        seedDownload(phone, phoneIndex, "saved/old-failed", endpoint, song, Download.STATE_FAILED, fullBytes = false)
        val oldRef = requireNotNull(SavedRef.download(SavedShelf.Phone, "saved/old-failed", "saved/old-failed"))

        OfflineStore.retry(app, endpoint, listOf(oldRef to song))
        awaitAll()
        assertEquals("That song is already saved.", ShadowToast.getTextOfLatestToast())
        assertNull("Old unfinished row must be removed", phoneIndex.getDownload("saved/old-failed"))
        assertNotNull("Existing finished download must stay", phoneIndex.getDownload("saved/done"))
        assertEquals(1, countDownloads(phoneIndex))

        // Sole-owner protection still applies to the old unfinished row.
        val aliasedId = "saved/aliased-old"
        seedDownload(phone, phoneIndex, aliasedId, endpoint, song, Download.STATE_FAILED, fullBytes = false)
        val alias = DownloadRequest.Builder("saved/other-alias", Uri.parse(endpoint.url("/api1/fileopus/${song.id}")))
            .setCustomCacheKey(aliasedId).build()
        phoneIndex.putDownload(Download(alias, Download.STATE_FAILED, 1, 1, 0, 0, Download.FAILURE_REASON_UNKNOWN))
        val aliasedRef = requireNotNull(SavedRef.download(SavedShelf.Phone, aliasedId, aliasedId))
        OfflineStore.retry(app, endpoint, listOf(aliasedRef to song))
        awaitAll()
        assertNotNull("Aliased old row must be kept", phoneIndex.getDownload(aliasedId))
        assertEquals("Some unfinished saves were kept.", ShadowToast.getTextOfLatestToast())
        assertEquals(1, countDownloads(phoneIndex, Download.STATE_COMPLETED))
    }

    @Test fun playingLiveSongDoesNotCacheWhenFinishedOrRunningDownloadExistsOnAvailableShelf() {
        val song = track(30)
        val songBytes = encodeSong(song)
        val requests = AtomicInteger(0)
        val peer = LoopbackTrackServer(cachedPayload, requests)
        try {
            val local = ServerEndpoint.parse("http://127.0.0.1:${peer.port}")
            val liveId = downloadId(local.origin, song.id)

            // Finished download on phone blocks caching.
            seedDownload(phone, phoneIndex, "saved/done-30", local, song, Download.STATE_COMPLETED)
            OfflineStore.copyPlayed(app, liveId, songBytes)
            awaitCopier()
            assertEquals(0, requests.get())
            assertTrue(phone.cache.keys.none { it.startsWith(PLAYED_PREFIX) })

            // Running download on phone blocks caching.
            phoneIndex.removeDownload("saved/done-30")
            phone.cache.removeResource("saved/done-30")
            val gate = CountDownLatch(1)
            holdDownload = gate
            OfflineStore.add(app, local, listOf(song))
            awaitSaver()
            shadowOf(Looper.getMainLooper()).idle()
            OfflineStore.copyPlayed(app, liveId, songBytes)
            awaitCopier()
            assertEquals(0, requests.get())
            assertTrue(phone.cache.keys.none { it.startsWith(PLAYED_PREFIX) })
            gate.countDown()
            awaitAll()

            // Remove phone download; finished download on available SD card blocks caching.
            OfflineStore.removeAll(app)
            awaitAll()
            seedDownload(card, cardIndex, "saved/card-30", local, song, Download.STATE_COMPLETED)
            OfflineStore.copyPlayed(app, liveId, songBytes)
            awaitCopier()
            assertEquals(0, requests.get())
            assertTrue(phone.cache.keys.none { it.startsWith(PLAYED_PREFIX) })

            // When the card is unavailable, playing caches on the phone; playing a second time skips via SavedSongKey.
            cardAvailable = false
            OfflineStore.copyPlayed(app, liveId, songBytes)
            awaitCopier()
            assertEquals(1, requests.get())
            assertEquals(1, phone.cache.keys.count { it.startsWith(PLAYED_PREFIX) })

            OfflineStore.copyPlayed(app, liveId, songBytes)
            awaitCopier()
            assertEquals(1, requests.get())
            assertEquals(1, phone.cache.keys.count { it.startsWith(PLAYED_PREFIX) })

            // A failed or stopped download does not block caching.
            val song31 = track(31)
            seedDownload(phone, phoneIndex, "saved/failed-31", local, song31, Download.STATE_FAILED, fullBytes = false)
            OfflineStore.copyPlayed(app, downloadId(local.origin, song31.id), encodeSong(song31))
            awaitCopier()
            assertEquals(2, requests.get())
            assertEquals(2, phone.cache.keys.count { it.startsWith(PLAYED_PREFIX) })
        } finally { peer.close() }
    }

    @Test fun threeBlameCopiesCollapseToOneWhileKeepingTotalSizeAcrossAllViewsAndQueues() {
        val blame = TauonTrack(50, "Blame", "Calvin Harris; John Newman", "Motion", 214_000,
            playable = true, hasLyrics = false, albumArtist = "Calvin Harris", trackNumber = "3")
        val dlOld = SavedEntry(requireNotNull(SavedRef.download(SavedShelf.Phone, "saved/b1", "saved/b1")),
            blame, endpoint.origin, Download.STATE_COMPLETED, SavedCoverage.Full, 3_000_000L, false, addedMs = 1_000L)
        val dlNew = SavedEntry(requireNotNull(SavedRef.download(SavedShelf.Phone, "saved/b2", "saved/b2")),
            blame, endpoint.origin, Download.STATE_COMPLETED, SavedCoverage.Full, 3_500_000L, false, addedMs = 2_000L)
        val cached = SavedEntry(requireNotNull(SavedRef.played("${PLAYED_PREFIX}saved/b3")),
            blame, endpoint.origin, null, SavedCoverage.Full, 2_500_000L, false, addedMs = 3_000L)

        val ready = savedLibraryReady(listOf(dlOld, cached, dlNew))
        assertEquals(1, ready.items.size)
        val listed = ready.items.single()
        assertEquals(dlNew.ref, listed.ref)
        assertEquals(setOf(dlOld.ref, cached.ref), listed.otherRefs.toSet())
        assertEquals(1, ready.downloadCount)
        assertEquals(0, ready.playedCount)
        assertEquals(1, ready.completeCount)
        assertEquals(6_500_000L, ready.downloadBytes)
        assertEquals(2_500_000L, ready.playedBytes)
        assertEquals(0L, ready.cardBytes)

        // On this device, offline Library (songs/albums/artists), search, Play and Shuffle all see Blame once.
        val filtered = filterAndSortSaved(ready.items, null, SongOrder.Title, collator)
        assertEquals(listOf(dlNew.ref), filtered.map { it.ref })
        val catalog = savedCatalog(ready.items)
        assertEquals(1, sortSavedAlbums(catalog, AlbumOrder.Title, collator).single().copies.size)
        assertEquals(listOf(1, 1), sortSavedArtists(catalog, ArtistOrder.MostSongs, collator).map { it.copies.size })
        val found = findSaved(catalog, "Blame")
        assertEquals(1, found.songs.size)
        assertEquals(listOf(dlNew.ref.handle), requireNotNull(prepareSavedQueue(filtered, dlNew.ref)).items.map { it.mediaId })
        assertEquals(listOf(dlNew.ref.handle), requireNotNull(prepareSavedPlayAll(filtered)).items.map { it.mediaId })
    }

    @Test fun priorityPicksFinishedDownloadThenCachedThenRunningThenUnfinishedAndNewestWithinKind() {
        val song = track(60)
        fun dl(id: String, state: Int, complete: Boolean, added: Long) =
            SavedEntry(requireNotNull(SavedRef.download(SavedShelf.Phone, id, id)), song, endpoint.origin,
                state, if (complete) SavedCoverage.Full else SavedCoverage.Partial, 10L, false, addedMs = added)
        fun cached(id: String, added: Long) =
            SavedEntry(requireNotNull(SavedRef.played("${PLAYED_PREFIX}saved/$id")), song, endpoint.origin,
                null, SavedCoverage.Full, 10L, false, addedMs = added)

        val failedOld = dl("saved/f1", Download.STATE_FAILED, false, 100)
        val failedNew = dl("saved/f2", Download.STATE_FAILED, false, 200)
        val runningOld = dl("saved/r1", Download.STATE_DOWNLOADING, false, 150)
        val runningNew = dl("saved/r2", Download.STATE_QUEUED, false, 250)
        val cachedOld = cached("c1", 50)
        val cachedNew = cached("c2", 300)
        val doneOld = dl("saved/d1", Download.STATE_COMPLETED, true, 10)
        val doneNew = dl("saved/d2", Download.STATE_COMPLETED, true, 20)

        // Finished download beats cached (even when older), and newest finished wins.
        assertEquals(doneNew.ref, savedLibraryReady(listOf(cachedNew, doneOld, runningNew, failedNew, doneNew)).items.single().ref)
        // Cached beats running and unfinished, and newest cached wins.
        assertEquals(cachedNew.ref, savedLibraryReady(listOf(runningNew, cachedOld, failedNew, cachedNew)).items.single().ref)
        // Running beats unfinished, and newest running wins.
        assertEquals(runningNew.ref, savedLibraryReady(listOf(failedNew, runningOld, runningNew)).items.single().ref)
        // Among unfinished, newest wins.
        assertEquals(failedNew.ref, savedLibraryReady(listOf(failedOld, failedNew)).items.single().ref)
    }

    @Test fun differentVersionsReusedNumbersAndUnreadableCopiesStayApartAndCanBeSavedAndANewAddressChangesNothing() {
        val originalMix = TauonTrack(70, "Blame (Original Mix)", "Artist", "Album", 214_000, true, false)
        val radioEdit = TauonTrack(71, "Blame (Radio Edit)", "Artist", "Album", 190_000, true, false)
        val reusedSameNumber = originalMix.copy(title = "Different Song Reusing 70")

        // Save original mix, radio edit, a reused track number with different details, and the same song from Tauon at a new address.
        OfflineStore.add(app, endpoint, listOf(originalMix, radioEdit))
        awaitAll()
        OfflineStore.add(app, endpoint, listOf(reusedSameNumber))
        awaitAll()
        OfflineStore.add(app, newAddress, listOf(originalMix))
        awaitAll()
        assertEquals("That song is already saved.", ShadowToast.getTextOfLatestToast())
        assertEquals(3, countDownloads(phoneIndex, Download.STATE_COMPLETED))

        // An unreadable download under the same track number is still listed and never blocks saving.
        val unreadableReq = DownloadRequest.Builder("saved/corrupt", Uri.parse(endpoint.url("/api1/fileopus/72")))
            .setCustomCacheKey("saved/corrupt").setData(byteArrayOf(1, 2, 3)).build()
        seedCache(phone.cache, "saved/corrupt", payload)
        phoneIndex.putDownload(Download(unreadableReq, Download.STATE_COMPLETED, 1, 1, payload.size.toLong(), 0, 0))
        val song72 = track(72)
        OfflineStore.add(app, endpoint, listOf(song72))
        awaitAll()
        assertEquals(5, countDownloads(phoneIndex, Download.STATE_COMPLETED))

        val ready = savedLibraryReady(OfflineStore.savedEntries(app))
        assertEquals(5, ready.items.size)
        assertTrue(ready.items.any { it.ref.requestId == "saved/corrupt" && it.displaySong == null })
        assertTrue(ready.items.any { it.displaySong?.title == originalMix.title && it.from == endpoint.origin })
        assertTrue(ready.items.any { it.displaySong?.title == radioEdit.title })
        assertTrue(ready.items.any { it.displaySong?.title == reusedSameNumber.title })
        assertTrue(ready.items.any { it.displaySong?.id == 72L })
    }

    @Test fun deletingListedSongRemovesHiddenCopiesWithSoleOwnerAndClearDownloadsRevealsHiddenCache() {
        val blame = TauonTrack(80, "Blame", "Artist", "Album", 214_000, true, false)
        seedDownload(phone, phoneIndex, "saved/b1", endpoint, blame, Download.STATE_COMPLETED, startMs = 1_000)
        seedDownload(phone, phoneIndex, "saved/b2", endpoint, blame, Download.STATE_COMPLETED, startMs = 2_000)
        val playedKey = playedKey("saved/b3")
        seedPlayed(playedKey, endpoint, blame, cachedPayload)

        // Loading does not delete existing extra copies by itself.
        val ready = savedLibraryReady(OfflineStore.savedEntries(app))
        assertEquals(1, ready.items.size)
        assertEquals(2, countDownloads(phoneIndex))
        assertTrue(phone.cache.isCached(playedKey, 0, cachedPayload.size.toLong()))

        // Deleting the listed entry removes both downloads and the hidden cached copy so the song doesn't return.
        OfflineStore.removeSaved(app, ready.items.single().allRefs)
        awaitAll()
        assertEquals(0, countDownloads(phoneIndex))
        assertTrue(phone.cache.keys.none { it.startsWith(PLAYED_PREFIX) })
        assertTrue(savedLibraryReady(OfflineStore.savedEntries(app)).items.isEmpty())

        // Sole-owner check still protects an aliased hidden copy while sole-owned copies are removed.
        val song81 = track(81)
        seedDownload(phone, phoneIndex, "saved/sole-81", endpoint, song81, Download.STATE_COMPLETED, startMs = 2_000)
        seedDownload(phone, phoneIndex, "saved/shared-81", endpoint, song81, Download.STATE_COMPLETED, startMs = 1_000)
        val alias = DownloadRequest.Builder("saved/alias-81", Uri.parse(endpoint.url("/api1/fileopus/81")))
            .setCustomCacheKey("saved/shared-81").build()
        phoneIndex.putDownload(Download(alias, Download.STATE_FAILED, 1, 1, 0, 0, Download.FAILURE_REASON_UNKNOWN))
        val grouped = savedLibraryReady(OfflineStore.savedEntries(app)).items.single { it.displaySong?.id == 81L }
        assertEquals("saved/sole-81", grouped.ref.requestId)
        OfflineStore.removeSaved(app, grouped.allRefs)
        awaitAll()
        assertNull(phoneIndex.getDownload("saved/sole-81"))
        assertNotNull("Aliased hidden copy must be kept", phoneIndex.getDownload("saved/shared-81"))
        assertEquals("Muon can't tell that copy's bytes belong to it alone, so it was kept.",
            ShadowToast.getTextOfLatestToast())

        // Clear downloads removes downloads and reveals a previously hidden cached copy.
        val song82 = track(82)
        seedDownload(phone, phoneIndex, "saved/dl-82", endpoint, song82, Download.STATE_COMPLETED, startMs = 2_000)
        val played82 = playedKey("saved/cached-82")
        seedPlayed(played82, endpoint, song82, cachedPayload)
        val beforeClear = savedLibraryReady(OfflineStore.savedEntries(app)).items.single { it.displaySong?.id == 82L }
        assertEquals(SavedSource.Download, beforeClear.ref.source)

        OfflineStore.removeAll(app)
        awaitAll()
        val afterClear = savedLibraryReady(OfflineStore.savedEntries(app)).items.single { it.displaySong?.id == 82L }
        assertEquals(SavedSource.Played, afterClear.ref.source)
        assertEquals(played82, afterClear.ref.key)
    }

    @Test fun hiddenCopyAlreadyInQueueStillAdmitsAndPlaysByItsOwnHandle() {
        val song = track(90)
        seedDownload(phone, phoneIndex, "saved/dl-90", endpoint, song, Download.STATE_COMPLETED, startMs = 2_000)
        val hiddenKey = playedKey("saved/cached-90")
        seedPlayed(hiddenKey, endpoint, song, cachedPayload)
        val hiddenRef = requireNotNull(SavedRef.played(hiddenKey))

        val listed = savedLibraryReady(OfflineStore.savedEntries(app)).items.single()
        assertEquals("saved/dl-90", listed.ref.requestId)
        assertEquals(listOf(hiddenRef), listed.otherRefs)

        assertEquals(setOf(hiddenRef), OfflineStore.admitsSaved(app, setOf(hiddenRef)))
        val source = OfflineDataSource { routeOfflineRequest(it, phone, card) }
        val read = ByteArray(cachedPayload.size)
        source.open(DataSpec.Builder().setUri(Uri.parse(hiddenRef.handle)).build())
        try {
            var offset = 0
            while (offset < read.size) {
                val n = source.read(read, offset, read.size - offset)
                if (n <= 0) break
                offset += n
            }
            assertEquals(cachedPayload.size, offset)
            assertArrayEquals(cachedPayload, read)
        } finally { source.close() }
    }

    @Test fun aCardSongIsQueuedFromItsRowAndOnlyPlayingItNeedsTheCard() {
        seedDownload(card, cardIndex, "saved/card-91", endpoint, track(91), Download.STATE_COMPLETED)
        val ref = requireNotNull(SavedRef.download(SavedShelf.Card, "saved/card-91", "saved/card-91"))
        val gone = requireNotNull(SavedRef.download(SavedShelf.Card, "saved/card-92", "saved/card-92"))
        cardChecks.set(0)
        cardAvailable = false

        assertEquals(setOf(ref), OfflineStore.admitsSaved(app, setOf(ref)))
        assertTrue(OfflineStore.admitsSaved(app, setOf(gone)).isEmpty())
        assertEquals("A long queue can't ask about the card for every song", 0, cardChecks.get())
        val source = OfflineDataSource { routeOfflineRequest(it, phone, card) }
        try {
            assertThrows(IOException::class.java) {
                source.open(DataSpec.Builder().setUri(Uri.parse(ref.handle)).build())
            }
        } finally { source.close() }
    }

    @Test fun activeDownloadProgressDoesNotCheckCardPresence() {
        cardChecks.set(0)
        assertTrue(OfflineStore.activeDownloadProgress().isEmpty())
        assertEquals("Polling active progress must stay in memory on main", 0, cardChecks.get())
    }

    @Test fun batchAdmissionReadsEachIndexOnceAndKeepsSingleSongToOneQuery() {
        seedDownload(phone, phoneIndex, "saved/p1", endpoint, track(101), Download.STATE_COMPLETED)
        seedDownload(phone, phoneIndex, "saved/p2", endpoint, track(102), Download.STATE_COMPLETED)
        seedDownload(phone, phoneIndex, "saved/p-removing", endpoint, track(103), Download.STATE_REMOVING)
        seedDownload(card, cardIndex, "saved/c1", endpoint, track(104), Download.STATE_COMPLETED)
        seedDownload(card, cardIndex, "saved/c2", endpoint, track(105), Download.STATE_COMPLETED)
        val playedPresent = playedKey("saved/pl1")
        seedPlayed(playedPresent, endpoint, track(106), cachedPayload)

        val p1 = requireNotNull(SavedRef.download(SavedShelf.Phone, "saved/p1", "saved/p1"))
        val p2 = requireNotNull(SavedRef.download(SavedShelf.Phone, "saved/p2", "saved/p2"))
        val pWrongKey = requireNotNull(SavedRef.download(SavedShelf.Phone, "saved/p1", "saved/other"))
        val pRemoving = requireNotNull(SavedRef.download(SavedShelf.Phone, "saved/p-removing", "saved/p-removing"))
        val pMissing = requireNotNull(SavedRef.download(SavedShelf.Phone, "saved/p-missing", "saved/p-missing"))
        val c1 = requireNotNull(SavedRef.download(SavedShelf.Card, "saved/c1", "saved/c1"))
        val c2 = requireNotNull(SavedRef.download(SavedShelf.Card, "saved/c2", "saved/c2"))
        val cMissing = requireNotNull(SavedRef.download(SavedShelf.Card, "saved/c-missing", "saved/c-missing"))
        val pl1 = requireNotNull(SavedRef.played(playedPresent))
        val plMissing = requireNotNull(SavedRef.played(playedKey("saved/pl-missing")))

        // Single song stays one direct row query, never a full index scan.
        phoneIndex.resetCounts(); cardIndex.resetCounts(); cardChecks.set(0)
        assertEquals(setOf(p1), OfflineStore.admitsSaved(app, setOf(p1)))
        assertEquals(1, phoneIndex.getDownloadCalls.get())
        assertEquals(0, phoneIndex.getDownloadsCalls.get())
        assertEquals(0, cardIndex.getDownloadCalls.get())
        assertEquals(0, cardIndex.getDownloadsCalls.get())

        phoneIndex.resetCounts(); cardIndex.resetCounts()
        assertEquals(setOf(c1), OfflineStore.admitsSaved(app, setOf(c1)))
        assertEquals(1, cardIndex.getDownloadCalls.get())
        assertEquals(0, cardIndex.getDownloadsCalls.get())
        assertEquals(0, cardChecks.get())

        // Multi-song list reads each needed index once and enforces the exact admitSavedRef rules.
        phoneIndex.resetCounts(); cardIndex.resetCounts(); cardChecks.set(0)
        cardAvailable = false
        val all = setOf(p1, p2, pWrongKey, pRemoving, pMissing, c1, c2, cMissing, pl1, plMissing)
        assertEquals(setOf(p1, p2, c1, c2, pl1), OfflineStore.admitsSaved(app, all))
        assertEquals(0, phoneIndex.getDownloadCalls.get())
        assertEquals(1, phoneIndex.getDownloadsCalls.get())
        assertEquals(0, cardIndex.getDownloadCalls.get())
        assertEquals(1, cardIndex.getDownloadsCalls.get())
        assertEquals(0, cardChecks.get())

        // Mixed list with multiple phone songs and one card song scans phone once and queries card once.
        phoneIndex.resetCounts(); cardIndex.resetCounts()
        assertEquals(setOf(p1, p2, c1), OfflineStore.admitsSaved(app, setOf(p1, p2, c1)))
        assertEquals(0, phoneIndex.getDownloadCalls.get())
        assertEquals(1, phoneIndex.getDownloadsCalls.get())
        assertEquals(1, cardIndex.getDownloadCalls.get())
        assertEquals(0, cardIndex.getDownloadsCalls.get())
    }

    private class CountingDownloadIndex(private val actual: WritableDownloadIndex) : WritableDownloadIndex by actual {
        val getDownloadCalls = AtomicInteger()
        val getDownloadsCalls = AtomicInteger()

        fun resetCounts() {
            getDownloadCalls.set(0)
            getDownloadsCalls.set(0)
        }

        override fun getDownload(id: String): Download? {
            getDownloadCalls.incrementAndGet()
            return actual.getDownload(id)
        }

        override fun getDownloads(vararg states: Int): DownloadCursor {
            getDownloadsCalls.incrementAndGet()
            return actual.getDownloads(*states)
        }
    }

    private fun track(id: Long) =
        TauonTrack(id, "Song $id", "Artist", "Album", 120_000, playable = true, hasLyrics = false)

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
                    seedCache(cache, request.customCacheKey ?: request.id, payload)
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

    private fun seedDownload(
        shelf: Shelf,
        index: WritableDownloadIndex,
        id: String,
        from: ServerEndpoint,
        track: TauonTrack,
        state: Int,
        stopReason: Int = Download.STOP_REASON_NONE,
        fullBytes: Boolean = true,
        startMs: Long = 1L,
    ) {
        if (fullBytes) seedCache(shelf.cache, id, payload)
        val req = DownloadRequest.Builder(id, Uri.parse(from.url("/api1/fileopus/${track.id}")))
            .setCustomCacheKey(id).setData(encodeSong(track)).build()
        val failure = if (state == Download.STATE_FAILED) Download.FAILURE_REASON_UNKNOWN else Download.FAILURE_REASON_NONE
        index.putDownload(Download(req, state, startMs, startMs,
            if (fullBytes) payload.size.toLong() else 0L, stopReason, failure))
    }

    private fun seedPlayed(key: String, from: ServerEndpoint, track: TauonTrack, bytes: ByteArray) {
        seedCache(phone.cache, key, bytes)
        phone.cache.applyContentMetadataMutations(key, ContentMetadataMutations()
            .set(SONG_METADATA, encodeSong(track))
            .set(SAVED_FROM_METADATA, downloadId(from.origin, track.id)))
    }

    private fun seedCache(cache: SimpleCache, key: String, bytes: ByteArray) {
        val hole = requireNotNull(cache.startReadWrite(key, 0, bytes.size.toLong()))
        try {
            val file = cache.startFile(key, 0, bytes.size.toLong())
            file.writeBytes(bytes)
            cache.commitFile(file, bytes.size.toLong())
        } finally { cache.releaseHoleSpan(hole) }
        cache.applyContentMetadataMutations(key,
            ContentMetadataMutations.setContentLength(ContentMetadataMutations(), bytes.size.toLong()))
    }

    private fun countDownloads(index: WritableDownloadIndex, state: Int? = null): Int {
        var n = 0
        val cursor = if (state == null) index.getDownloads() else index.getDownloads(state)
        cursor.use { while (it.moveToNext()) n++ }
        return n
    }

    private fun awaitAll() {
        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()
        awaitSettledAndDrain(phone.manager)
        awaitSettledAndDrain(card.manager)
        awaitSaver()
        shadowOf(Looper.getMainLooper()).idle()
        awaitSettledAndDrain(phone.manager)
        awaitSettledAndDrain(card.manager)
    }

    private fun awaitSettledAndDrain(manager: DownloadManager) {
        awaitSettled(manager)
        shadowOf(Looper.getMainLooper()).idle()
    }

    private fun awaitSaver() {
        val done = CountDownLatch(1)
        OfflineStore.saver.execute { done.countDown() }
        assertTrue(done.await(15, TimeUnit.SECONDS))
    }

    private fun awaitCopier() { copier.submit {}.get(10, TimeUnit.SECONDS) }

    private class LoopbackTrackServer(private val bytes: ByteArray, private val requests: AtomicInteger) : AutoCloseable {
        private val listener = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
        val port: Int get() = listener.localPort
        private val worker = thread(isDaemon = true, name = "saved-songs-once-peer") {
            while (!listener.isClosed) try {
                listener.accept().use { client ->
                    client.soTimeout = 5000
                    val reader = client.getInputStream().bufferedReader(Charsets.US_ASCII)
                    reader.readLine()
                    while (!reader.readLine().isNullOrEmpty()) { }
                    requests.incrementAndGet()
                    val header = ("HTTP/1.1 200 OK\r\nContent-Type: audio/ogg\r\n" +
                        "Content-Length: ${bytes.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII)
                    client.getOutputStream().apply { write(header); write(bytes); flush() }
                }
            } catch (_: SocketException) { break }
            catch (_: Exception) { }
        }
        override fun close() {
            listener.close()
            worker.join(5_000)
        }
    }
}
