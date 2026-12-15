package dev.avery.muon

import android.app.Application
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Looper
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadCursor
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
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
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowToast
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import java.io.File
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit

/**
 * Actual OfflineStore save/remove calls, real caches/indexes, captured service intents; not Android
 * service delivery. Reflection only installs disposable shelves and waits for the existing saver's FIFO
 * boundary; it does not replace the worker, command sender or main-thread handler.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class DownloadSaveRemovalTest {
    @get:Rule val folders = TemporaryFolder()
    private lateinit var app: Application
    private lateinit var database: StandaloneDatabaseProvider
    private lateinit var phone: Shelf
    private lateinit var card: Shelf
    private lateinit var sourceIndex: DefaultDownloadIndex
    private lateinit var targetIndex: DefaultDownloadIndex
    private lateinit var cardIndex: CensusFaults
    /** The phone's index as its manager and every census see it: [sourceIndex], failing only when asked. */
    private lateinit var phoneIndex: CensusFaults
    private val storeField = OfflineStore::class.java.getDeclaredField("store").apply { isAccessible = true }
    private val saverField = OfflineStore::class.java.getDeclaredField("saver").apply { isAccessible = true }
    private var previousStore: Any? = null
    private val id = "http://192.168.1.20:7814/7"
    private val request get() = DownloadRequest.Builder(id, Uri.parse("http://192.168.1.20:7814/api1/fileopus/7"))
        .setCustomCacheKey(id).setData(byteArrayOf(1, 2, 3)).build()
    private val bytes = ByteArray(512) { (it % 251).toByte() }

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
        database = StandaloneDatabaseProvider(app)
        sourceIndex = DefaultDownloadIndex(database, "phone_fixture")
        targetIndex = DefaultDownloadIndex(database, "card_fixture")
        cardIndex = CensusFaults(targetIndex)
        phoneIndex = CensusFaults(sourceIndex)
        phone = shelf("phone", phoneIndex, MuonDownloadService::class.java)
        card = shelf("card", cardIndex, MuonCardDownloadService::class.java)
        val prefs = app.getSharedPreferences("save-fixture", Context.MODE_PRIVATE)
        val fixture = OfflineStore.Store(phone, DownloadArt(folders.newFolder("art")),
            PlayedSongEvictor(DEFAULT_CACHE_LIMIT) {}, prefs, database, {}, {})
        fixture.card = card
        previousStore = storeField.get(null)
        storeField.set(null, fixture)
        awaitSettled(phone.manager)
        awaitSettled(card.manager)
        startedCommands()
    }

    @After fun tearDown() {
        try {
            awaitSaver()
            shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(SAVE_DELIVERY_TIMEOUT_MS))
            storeField.set(null, previousStore)
            phone.manager.release()
            card.manager.release()
            card.cache.release()
            phone.cache.release()
        } finally {
            database.close()
        }
    }

    @Test fun anAliasedSourceCannotBeRemovedThroughTheSavedEntryAction() {
        completeSource(bytes)
        val alias = DownloadRequest.Builder("unknown-alias", request.uri).setCustomCacheKey(id).build()
        sourceIndex.putDownload(Download(alias, Download.STATE_COMPLETED, 0L, 0L, bytes.size.toLong(),
            Download.STOP_REASON_NONE, Download.FAILURE_REASON_NONE))
        assertEquals(OfflineStore.SavedRemoval.NotOwned, OfflineStore.removeSavedNow(app,
            requireNotNull(SavedRef.download(SavedShelf.Phone, id, id))))
        assertTrue(startedCommands().isEmpty())
        assertNotNull(sourceIndex.getDownload(id))
        assertNotNull(sourceIndex.getDownload(alias.id))
        assertArrayEquals(bytes, requireNotNull(phone.cache.getCachedSpans(id).first().file).readBytes())
    }

    private val large = ByteArray(512 * 1024) { (it % 253).toByte() }

    @Test fun anUndisplayableAliasWithALargeRecordStillPreventsRemovalAndRemoveAll() {
        completeSource(bytes)
        // An older row naming the song's key, with a large stored record and an ID too long for a saved
        // handle: never listed, yet it still owns the bytes.
        val hidden = DownloadRequest.Builder("hidden/" + "X".repeat(1200), request.uri).setCustomCacheKey(id)
            .setData(large).build()
        sourceIndex.putDownload(Download(hidden, Download.STATE_FAILED, 1, 1, 0,
            Download.STOP_REASON_NONE, Download.FAILURE_REASON_UNKNOWN))
        assertNull(SavedRef.download(SavedShelf.Phone, hidden.id, id))
        assertEquals(OfflineStore.SavedRemoval.NotOwned, OfflineStore.removeSavedNow(app,
            requireNotNull(SavedRef.download(SavedShelf.Phone, id, id))))
        assertEquals(OfflineStore.RemoveAllPlan(0, 2), OfflineStore.removeAllNow(app))
        assertTrue(startedCommands().isEmpty())
        assertArrayEquals(large, sourceIndex.getDownload(hidden.id)?.request?.data)
        assertEquals(request, sourceIndex.getDownload(id)?.request)
        assertArrayEquals(bytes, requireNotNull(phone.cache.getCachedSpans(id).single().file).readBytes())
    }

    @Test fun aSoleOwnedRowWithALargeRecordIsStillRemovedOneByOneAndByRemoveAll() {
        completeSource(bytes, largeRequest())
        assertEquals(OfflineStore.SavedRemoval.Sent, OfflineStore.removeSavedNow(app,
            requireNotNull(SavedRef.download(SavedShelf.Phone, id, id))))
        // The single removal awaits its service acknowledgement: Remove all waits rather than doubling up.
        assertEquals(OfflineStore.RemoveAllPlan(0, 0, busy = true), OfflineStore.removeAllNow(app))
        // Captured, never delivered: once its deadline passes it is reported unconfirmed, not unchanged.
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofSeconds(61))
        assertEquals("Muon couldn't confirm that copy's removal. Check Saved copies before trying again.",
            ShadowToast.getTextOfLatestToast())
        assertEquals(OfflineStore.RemoveAllPlan(1, 0), OfflineStore.removeAllNow(app))
        val removals = startedCommands()
        assertEquals(2, removals.size)
        assertTrue(removals.all { it.action == DownloadService.ACTION_REMOVE_DOWNLOAD &&
            it.getStringExtra(DownloadService.KEY_CONTENT_ID) == id &&
            it.component?.className == MuonDownloadService::class.java.name })
        assertArrayEquals(large, sourceIndex.getDownload(id)?.request?.data)
    }

    @Test fun aCensusThatFailsPartWayClosesItsCursorAndNothingIsRemovedOrClaimed() {
        completeSource(bytes)
        val other = DownloadRequest.Builder("saved/other", request.uri).setCustomCacheKey("saved/other").build()
        sourceIndex.putDownload(Download(other, Download.STATE_COMPLETED, 1, 1, 0,
            Download.STOP_REASON_NONE, Download.FAILURE_REASON_NONE))
        phoneIndex.failAtRow = 2 // Every whole read of the phone's index now fails at its second row.
        // A failed read is unavailable storage, not evidence of shared ownership.
        assertEquals(OfflineStore.SavedRemoval.Unavailable, OfflineStore.removeSavedNow(app,
            requireNotNull(SavedRef.download(SavedShelf.Phone, id, id))))
        assertEquals("The card's census still runs; the phone's sends nothing", OfflineStore.RemoveAllPlan(0, 0, unreadableShelves = 1),
            OfflineStore.removeAllNow(app))
        OfflineStore.removeAll(app)
        awaitSaver(); shadowOf(Looper.getMainLooper()).idle()
        assertTrue(startedCommands().isEmpty())
        assertEquals("Couldn't check all saved copies. Check storage and retry.", ShadowToast.getTextOfLatestToast())
        val namingFailure = assertThrows(java.util.concurrent.ExecutionException::class.java) {
            (saverField.get(null) as ExecutorService).submit {
                OfflineStore.takenNames(app, OfflineStore.get(app)).use { }
            }.get(10, TimeUnit.SECONDS)
        }
        assertTrue(namingFailure.cause is IllegalStateException)
        val claims = PlayedClaims().apply { read(phoneIndex) }
        assertFalse("A partial read leaves played copies unremovable", claims.known)
        assertArrayEquals(bytes, requireNotNull(phone.cache.getCachedSpans(id).single().file).readBytes())
        assertEquals(request, sourceIndex.getDownload(id)?.request)
        // Removal, Remove all (twice), names and claims: each failed read closed its cursor.
        assertEquals(5, phoneIndex.failing.size)
        assertTrue(phoneIndex.failing.all { it.isClosed })
        phoneIndex.failAtRow = 0
        claims.read(phoneIndex)
        assertTrue("Read whole, the claims are known", claims.known)
    }

    @Test fun bulkRemovalReportsUnreadablePhoneWithoutSuppressingTheReadableCardSelection() {
        completeSource(bytes)
        seed(card.cache, 0, bytes); setLength(card.cache, bytes.size.toLong())
        targetIndex.putDownload(Download(request, Download.STATE_COMPLETED, 1, 1, bytes.size.toLong(),
            Download.STOP_REASON_NONE, Download.FAILURE_REASON_NONE))
        phoneIndex.failAtRow = 1
        OfflineStore.removeAll(app)
        awaitSaver(); shadowOf(Looper.getMainLooper()).idle()
        val removal = startedCommands().single { it.action == DownloadService.ACTION_REMOVE_DOWNLOAD }
        assertEquals(MuonCardDownloadService::class.java.name, removal.component?.className)
        assertEquals(id, removal.getStringExtra(DownloadService.KEY_CONTENT_ID))
        assertEquals("Couldn't check all saved copies. Check storage and retry.", ShadowToast.getTextOfLatestToast())
        assertEquals(request, sourceIndex.getDownload(id)?.request)
        assertArrayEquals(bytes, keyedBytes(phone.cache, id))
        assertEquals(request, targetIndex.getDownload(id)?.request)
        assertArrayEquals(bytes, targetBytes())
        assertEquals(1, phoneIndex.failing.size)
        assertTrue(phoneIndex.failing.single().isClosed)
    }

    /** A finished, sole-owned source copy under [key], with bytes unique to that key. */
    private fun completeKeyed(key: String, start: Long = 1): Pair<DownloadRequest, ByteArray> {
        val payload = ByteArray(bytes.size) { (it + key.hashCode()).toByte() }
        val made = DownloadRequest.Builder(key, Uri.parse("http://192.168.1.20:7814/api1/fileopus/${key.length}"))
            .setCustomCacheKey(key).setData(key.toByteArray()).build()
        val hole = requireNotNull(phone.cache.startReadWrite(key, 0, payload.size.toLong()))
        try {
            val file = phone.cache.startFile(key, 0, payload.size.toLong())
            file.writeBytes(payload)
            phone.cache.commitFile(file, payload.size.toLong())
        } finally { phone.cache.releaseHoleSpan(hole) }
        phone.cache.applyContentMetadataMutations(key,
            ContentMetadataMutations.setContentLength(ContentMetadataMutations(), payload.size.toLong()))
        sourceIndex.putDownload(Download(made, Download.STATE_COMPLETED, start, start, payload.size.toLong(),
            Download.STOP_REASON_NONE, Download.FAILURE_REASON_NONE))
        return made to payload
    }

    private fun keyedBytes(cache: SimpleCache, key: String): ByteArray = cache.getCachedSpans(key)
        .sortedBy { it.position }.fold(byteArrayOf()) { acc, span -> acc + requireNotNull(span.file).readBytes() }

    private fun largeRequest() = DownloadRequest.Builder(id, request.uri).setCustomCacheKey(id).setData(large).build()

    /** Delegates to [actual]; while [failAtRow] is set, a whole-index read fails at that row. */
    private class CensusFaults(private val actual: DefaultDownloadIndex) : WritableDownloadIndex by actual {
        @Volatile var failAtRow = 0
        val singleReads = java.util.concurrent.atomic.AtomicInteger()
        override fun getDownload(id: String): Download? {
            singleReads.incrementAndGet()
            return actual.getDownload(id)
        }
        val failing = java.util.concurrent.CopyOnWriteArrayList<DownloadCursor>()
        override fun getDownloads(vararg states: Int): DownloadCursor {
            val cursor = actual.getDownloads(*states)
            val row = failAtRow
            if (states.isNotEmpty() || row == 0) return cursor // The manager's own reads name states.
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

    private fun shelf(name: String, index: WritableDownloadIndex,
        service: Class<out DownloadService>, present: () -> Boolean = { true }): Shelf {
        val cache = SimpleCache(folders.newFolder(name), NoOpCacheEvictor(), database)
        cache.checkInitialization()
        val neverDownload = DownloaderFactory { error("Fixture must not start a downloader/network") }
        return Shelf(cache, DownloadManager(app, index, neverDownload), service, present)
    }

    private fun completeSource(payload: ByteArray, recorded: DownloadRequest = request) {
        seed(phone.cache, 0, payload)
        setLength(phone.cache, payload.size.toLong())
        putCompleted(payload.size.toLong(), recorded)
    }

    private fun putCompleted(length: Long, recorded: DownloadRequest = request) {
        sourceIndex.putDownload(Download(recorded, Download.STATE_COMPLETED, 1, 1, length,
            Download.STOP_REASON_NONE, Download.FAILURE_REASON_NONE))
    }

    private fun seed(cache: SimpleCache, position: Long, payload: ByteArray): File {
        val hole = requireNotNull(cache.startReadWrite(id, position, payload.size.toLong()))
        try {
            val file = cache.startFile(id, position, payload.size.toLong())
            file.writeBytes(payload)
            cache.commitFile(file, payload.size.toLong())
            return file
        } finally { cache.releaseHoleSpan(hole) }
    }

    private fun setLength(cache: SimpleCache, length: Long) {
        cache.applyContentMetadataMutations(id, ContentMetadataMutations().apply {
            ContentMetadataMutations.setContentLength(this, length)
        })
    }

    private fun targetBytes(): ByteArray = card.cache.getCachedSpans(id)
        .sortedBy { it.position }.fold(byteArrayOf()) { acc, span -> acc + requireNotNull(span.file).readBytes() }

    @Suppress("DEPRECATION")
    private fun addRequest(intent: Intent): DownloadRequest =
        requireNotNull(intent.getParcelableExtra(DownloadService.KEY_DOWNLOAD_REQUEST))

    private fun startedCommands(): List<Intent> = buildList {
        val shadow = shadowOf(app)
        while (true) add(shadow.nextStartedService ?: break)
    }

    @Test fun oversizedSaveCountIsRefusedBeforeCensusAndKeepsTheOriginal() {
        val (old, payload) = completeKeyed("saved/original")
        phoneIndex.failAtRow = 1
        val track = TauonTrack(42, "Title", "Artist", "Album", 1000, true, false)
        OfflineStore.add(app, ServerEndpoint.parse("192.168.1.20"), List(DOWNLOAD_COMMAND_COUNT + 1) { track })
        awaitSaver(); shadowOf(Looper.getMainLooper()).idle()
        assertTrue(startedCommands().isEmpty())
        assertTrue("No census or encoding preparation for a refused selection", phoneIndex.failing.isEmpty())
        assertFalse(OfflineStore.get(app).savePreparation.get())
        assertEquals(old, sourceIndex.getDownload(old.id)?.request)
        assertArrayEquals(payload, keyedBytes(phone.cache, old.customCacheKey!!))
        assertTrue(ShadowToast.getTextOfLatestToast().orEmpty().contains("Nothing was queued"))
    }

    @Test fun oversizedSingleTagsAndAggregatePreparationAreRefusedWithoutSavingAPrefix() {
        val (old, payload) = completeKeyed("saved/original")
        phoneIndex.failAtRow = 1
        val endpoint = ServerEndpoint.parse("192.168.1.20")
        val huge = TauonTrack(42, "x".repeat(DOWNLOAD_COMMAND_BYTES.toInt()), "", "", 1000, true, false)
        OfflineStore.add(app, endpoint, listOf(huge))
        val aggregate = huge.copy(title = "x".repeat(32 * 1024))
        OfflineStore.add(app, endpoint, List(32) { aggregate })
        awaitSaver(); shadowOf(Looper.getMainLooper()).idle()
        assertTrue(startedCommands().isEmpty())
        assertTrue(phoneIndex.failing.isEmpty())
        assertEquals(old, sourceIndex.getDownload(old.id)?.request)
        assertArrayEquals(payload, keyedBytes(phone.cache, old.customCacheKey!!))
    }

    @Test fun aCountBoundarySavePreservesEveryRecordAndUsesFreshIndependentNames() {
        val (old, payload) = completeKeyed("saved/original")
        val track = TauonTrack(42, "A\u0000B😀", "Artist", "Album", 1000, true, false)
        OfflineStore.add(app, ServerEndpoint.parse("192.168.1.20"), List(DOWNLOAD_COMMAND_COUNT) { track })
        awaitSaver(); shadowOf(Looper.getMainLooper()).idle()
        val requests = startedCommands().filter { it.action == DownloadService.ACTION_ADD_DOWNLOAD }.map(::addRequest)
        assertEquals(DOWNLOAD_COMMAND_COUNT, requests.size)
        assertEquals(requests.size, requests.map { it.id }.toSet().size)
        assertTrue(requests.all { it.id.startsWith(NEW_SAVE_PREFIX) && it.id == it.customCacheKey })
        requests.forEach { assertArrayEquals(encodeSong(track), it.data) }
        assertTrue("Preparation remains reserved until delivery or timeout", OfflineStore.get(app).savePreparation.get())
        assertEquals(old, sourceIndex.getDownload(old.id)?.request)
        assertArrayEquals(payload, keyedBytes(phone.cache, old.customCacheKey!!))
    }

    @Test fun repeatedTapsCannotQueueAnotherPreparationAndRetryWorksAfterTheFirstFinishes() {
        val saver = saverField.get(null) as ExecutorService
        val running = java.util.concurrent.CountDownLatch(1)
        val release = java.util.concurrent.CountDownLatch(1)
        saver.execute { running.countDown(); check(release.await(10, TimeUnit.SECONDS)) }
        assertTrue(running.await(5, TimeUnit.SECONDS))
        val track = TauonTrack(42, "Title", "Artist", "Album", 1000, true, false)
        val endpoint = ServerEndpoint.parse("192.168.1.20")
        try {
            OfflineStore.add(app, endpoint, listOf(track))
            assertTrue(OfflineStore.get(app).savePreparation.get())
            OfflineStore.add(app, endpoint, listOf(track.copy(id = 43)))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(startedCommands().isEmpty())
            assertTrue(ShadowToast.getTextOfLatestToast().orEmpty().contains("wasn't queued"))
        } finally { release.countDown() }
        awaitSaver(); shadowOf(Looper.getMainLooper()).idle()
        val first = startedCommands().filter { it.action == DownloadService.ACTION_ADD_DOWNLOAD }.map(::addRequest)
        assertEquals(1, first.size)
        assertArrayEquals(encodeSong(track), first.single().data)
        assertTrue(OfflineStore.get(app).savePreparation.get())
        shadowOf(Looper.getMainLooper()).idleFor(java.time.Duration.ofMillis(SAVE_DELIVERY_TIMEOUT_MS))
        assertFalse(OfflineStore.get(app).savePreparation.get())
        OfflineStore.add(app, endpoint, listOf(track.copy(id = 43)))
        awaitSaver(); shadowOf(Looper.getMainLooper()).idle()
        val retried = startedCommands().filter { it.action == DownloadService.ACTION_ADD_DOWNLOAD }.map(::addRequest)
        assertEquals(1, retried.size)
        assertArrayEquals(encodeSong(track.copy(id = 43)), retried.single().data)
    }

    @Test fun failedRemovalPreparationPreservesBytesAndReleasesTheSlotForRetry() {
        val (request, payload) = completeKeyed("saved/removal-check")
        val ref = SavedRef.download(SavedShelf.Phone, request.id, request.customCacheKey!!)!!
        val store = OfflineStore.get(app)
        phoneIndex.failAtRow = 1
        OfflineStore.removeSaved(app, ref)
        awaitSaver()
        assertFalse(store.removalPreparation.get())
        assertTrue(startedCommands().isEmpty())
        assertEquals(request, sourceIndex.getDownload(request.id)?.request)
        assertArrayEquals(payload, keyedBytes(phone.cache, ref.key))
        phoneIndex.failAtRow = 0
        OfflineStore.removeSaved(app, ref)
        awaitSaver()
        assertFalse(store.removalPreparation.get())
        val command = startedCommands().single { it.action == DownloadService.ACTION_REMOVE_DOWNLOAD }
        assertEquals(request.id, command.getStringExtra(DownloadService.KEY_CONTENT_ID))
        assertEquals(request, sourceIndex.getDownload(request.id)?.request)
        assertArrayEquals(payload, keyedBytes(phone.cache, ref.key))
    }

    @Test fun failedPreparationReleasesTheSlotAndLeavesOriginalsForAValidRetry() {
        val (old, payload) = completeKeyed("saved/original")
        phoneIndex.failAtRow = 1
        val track = TauonTrack(42, "Title", "Artist", "Album", 1000, true, false)
        val endpoint = ServerEndpoint.parse("192.168.1.20")
        OfflineStore.add(app, endpoint, listOf(track))
        awaitSaver(); shadowOf(Looper.getMainLooper()).idle()
        assertTrue(startedCommands().isEmpty())
        assertFalse(OfflineStore.get(app).savePreparation.get())
        assertEquals(old, sourceIndex.getDownload(old.id)?.request)
        assertArrayEquals(payload, keyedBytes(phone.cache, old.customCacheKey!!))
        phoneIndex.failAtRow = 0
        OfflineStore.add(app, endpoint, listOf(track))
        awaitSaver(); shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, startedCommands().count { it.action == DownloadService.ACTION_ADD_DOWNLOAD })
        assertTrue(OfflineStore.get(app).savePreparation.get())
    }

    @Test fun saturatedCoverWorkDoesNotStopAudioSaveRequestsOrChangeOriginals() {
        val (old, payload) = completeKeyed("saved/original")
        val store = OfflineStore.get(app)
        val workerTasks = java.util.ArrayDeque<Runnable>()
        val covers = DownloadArtworkWork(java.util.concurrent.Executor { workerTasks.add(it) },
            { _, _ -> fail("The held artwork worker must not run") }, {}, maxJobs = 1)
        val fixture = OfflineStore.Store(phone, store.art, store.played, store.prefs, database,
            store.record, store.removed, covers)
        fixture.card = card
        storeField.set(null, fixture)
        val track = TauonTrack(42, "Title", "Artist", "Album", 1000, true, false)
        OfflineStore.add(app, ServerEndpoint.parse("192.168.1.20"), listOf(track, track.copy(id = 43)))
        awaitSaver(); shadowOf(Looper.getMainLooper()).idle()
        val commands = startedCommands().filter { it.action == DownloadService.ACTION_ADD_DOWNLOAD }
        assertEquals(2, commands.size)
        assertEquals("No cover work before service acknowledgement", 0, workerTasks.size)
        // This suite captures starts only; DownloadCommandAdmissionTest delivers to the real service.
        // Simulates acknowledgement to exercise producer cover feedback.
        commands.forEach { intent ->
            val token = requireNotNull(intent.getStringExtra(SAVE_DELIVERY_TOKEN))
            assertTrue(fixture.saveDelivery.claim(token, phone, addRequest(intent)))
            fixture.saveDelivery.complete(token, true)
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(1, workerTasks.size)
        assertTrue(ShadowToast.getTextOfLatestToast().orEmpty().contains("covers weren't queued"))
        assertFalse(fixture.savePreparation.get())
        assertEquals(old, sourceIndex.getDownload(old.id)?.request)
        assertArrayEquals(payload, keyedBytes(phone.cache, old.customCacheKey!!))
    }

    @Test fun saveNamingIncludesAllStatesHiddenAliasesAndMetadataOnlyCacheKeys() {
        val (original, payload) = completeKeyed("saved/original")
        val store = OfflineStore.get(app)
        val emptyKey = "metadata-only/\u0000😀"
        card.cache.applyContentMetadataMutations(emptyKey, ContentMetadataMutations().set("preserve", "yes"))
        val kept = ArrayList<DownloadRequest>()
        listOf(Download.STATE_COMPLETED, Download.STATE_FAILED, Download.STATE_STOPPED,
            Download.STATE_REMOVING).forEachIndexed { n, state ->
            val request = DownloadRequest.Builder("hidden/$n", request.uri)
                .setCustomCacheKey("alias/$n").setData(byteArrayOf(n.toByte())).build()
            targetIndex.putDownload(Download(request, state, 1, 1, 0,
                if (state == Download.STATE_STOPPED) RETAINED_STOP_REASON else Download.STOP_REASON_NONE,
                if (state == Download.STATE_FAILED) Download.FAILURE_REASON_UNKNOWN else Download.FAILURE_REASON_NONE))
            kept += request
        }
        (saverField.get(null) as ExecutorService).submit {
            // Naming deliberately never checks shelf.available(): unavailable copies still reserve names.
            val unavailableCard = Shelf(card.cache, card.manager, card.service) { false }
            store.card = unavailableCard
            OfflineStore.takenNames(app, store).use { names ->
                assertTrue(original.id in names)
                kept.forEach { assertTrue(it.id in names); assertTrue(it.customCacheKey!! in names) }
                assertTrue(emptyKey in names)
                val track = TauonTrack(42, "Title", "Artist", "Album", 1000, true, false)
                val (fresh, _) = OfflineStore.newSaveRequest(names, ServerEndpoint.parse("192.168.1.20"), track)
                assertTrue(fresh.id in names); assertEquals(fresh.id, fresh.customCacheKey)
                assertArrayEquals(encodeSong(track), fresh.data)
            }
        }.get(10, TimeUnit.SECONDS)
        assertEquals(original, sourceIndex.getDownload(original.id)?.request)
        kept.forEach { assertEquals(it, targetIndex.getDownload(it.id)?.request) }
        assertEquals("yes", card.cache.getContentMetadata(emptyKey).get("preserve", ""))
        assertArrayEquals(payload, keyedBytes(phone.cache, original.customCacheKey!!))
    }

    @Test fun failedPrivateNamingScratchRefusesTheWholeSaveAndKeepsOriginalAudio() {
        val (old, payload) = completeKeyed("saved/original")
        val unavailable = object : android.content.ContextWrapper(app) {
            override fun getNoBackupFilesDir(): File = folders.newFile("not-a-directory")
        }
        val track = TauonTrack(42, "Title", "Artist", "Album", 1000, true, false)
        OfflineStore.add(unavailable, ServerEndpoint.parse("192.168.1.20"), listOf(track))
        awaitSaver(); shadowOf(Looper.getMainLooper()).idle()
        assertTrue(startedCommands().isEmpty())
        assertFalse(OfflineStore.get(app).savePreparation.get())
        assertTrue(ShadowToast.getTextOfLatestToast().orEmpty().contains("Nothing was queued"))
        assertEquals(old, sourceIndex.getDownload(old.id)?.request)
        assertArrayEquals(payload, keyedBytes(phone.cache, old.customCacheKey!!))
    }

    private fun awaitSaver() {
        val saver = saverField.get(null) as ExecutorService
        saver.submit {}.get(10, TimeUnit.SECONDS)
    }
}
