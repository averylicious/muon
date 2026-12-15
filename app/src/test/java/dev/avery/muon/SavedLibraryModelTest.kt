package dev.avery.muon

import android.app.Application
import android.content.Context
import android.net.Uri
import android.os.Looper
import androidx.lifecycle.viewModelScope
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloaderFactory
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.sync.Mutex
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
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Actual LibraryModel state with disposable native index/cache and loopback API. No Compose/device test. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SavedLibraryModelTest {
    @get:Rule val folders = TemporaryFolder()
    private lateinit var app: Application
    private lateinit var database: StandaloneDatabaseProvider
    private lateinit var cache: SimpleCache
    private lateinit var index: DefaultDownloadIndex
    private lateinit var manager: DownloadManager
    private lateinit var model: LibraryModel
    private val storeField = OfflineStore::class.java.getDeclaredField("store").apply { isAccessible = true }
    private var previous: Any? = null
    private var previousOffline = false
    private val bytes = byteArrayOf(1, 2, 3, 4)

    @Before fun setUp() {
        app = RuntimeEnvironment.getApplication()
        app.getSharedPreferences("connection", Context.MODE_PRIVATE).edit().clear().commit()
        database = StandaloneDatabaseProvider(app)
        cache = SimpleCache(folders.newFolder("cache"), NoOpCacheEvictor(), database)
        cache.checkInitialization()
        index = DefaultDownloadIndex(database, "saved_model")
        manager = DownloadManager(app, index, DownloaderFactory { error("This model fixture must never download audio") })
        pumpUntil { manager.isInitialized && manager.isIdle }
        val shelf = Shelf(cache, manager, MuonDownloadService::class.java)
        previous = storeField.get(null); previousOffline = OfflineStore.phoneOnlyView
        storeField.set(null, OfflineStore.Store(shelf, DownloadArt(folders.newFolder("art")),
            PlayedSongEvictor(DEFAULT_CACHE_LIMIT) {}, app.getSharedPreferences("fixture", 0), database, {}, {}))
        model = LibraryModel(app)
    }
    @After fun tearDown() {
        try {
            val job = model.viewModelScope.coroutineContext[Job]
            model.viewModelScope.cancel()
            pumpUntil { job?.isCompleted != false }
            storeField.set(null, previous); OfflineStore.phoneOnlyView = previousOffline
            manager.release(); cache.release()
        } finally { database.close() }
    }

    @Test fun unknownOriginAndTagsOpenOfflineAndSurviveDisconnectWithoutBecomingLiveTracks() {
        val request = unknownCopy()
        model.listenOffline()
        pumpUntil { !model.busy && model.offline }
        assertNull(model.endpoint)
        assertEquals("", model.address)
        assertTrue(model.allTracks.isEmpty())
        val first = model.saved.single()
        assertNull(first.song)
        assertTrue(first.complete)
        assertEquals("Unknown saved song", first.title())
        assertNull(first.mediaItem().mediaMetadata.artist)
        val handle = first.ref.handle
        model.disconnect()
        assertFalse(model.offline)
        model.listenOffline()
        pumpUntil { !model.busy && model.offline }
        assertEquals(handle, model.saved.single().ref.handle)
        assertEquals(request, index.getDownload(request.id)?.request)
        assertTrue(cache.isCached(request.customCacheKey!!, 0, bytes.size.toLong()))
        assertFalse(app.getSharedPreferences("connection", 0).contains("origin"))
    }

    @Test fun playedOnlyCopiesOpenOfflineWithoutAnyDownloadOrRememberedServer() {
        val key = "played:saved/fixture"
        seed(key)
        cache.applyContentMetadataMutations(key, ContentMetadataMutations()
            .set(SONG_METADATA, encodeSong(TauonTrack(7, "Kept title", "Artist", "Album", 1000, true, false)))
            .set(SAVED_FROM_METADATA, "opaque"))
        model.listenOffline()
        pumpUntil { !model.busy && model.offline }
        val entry = model.saved.single()
        assertEquals(SavedSource.Played, entry.ref.source)
        assertTrue(entry.complete)
        assertNull(model.endpoint)
        assertTrue(model.allTracks.isEmpty())
        assertEquals(entry.ref.handle, entry.mediaItem().mediaId)
        index.getDownloads().use { assertEquals(0, it.count) }
        assertTrue(cache.isCached(key, 0, bytes.size.toLong()))
    }

    @Test fun oversizedPlaylistLabelFallsBackToSavedCopiesWithTheActualResourceErrorStillVisible() {
        unknownCopy()
        val socket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        socket.soTimeout = 5000
        val worker = Executors.newSingleThreadExecutor()
        val replies = listOf("/api1/version" to "{\"version\":1}",
            "/api1/playlists" to "{\"playlists\":[{\"id\":\"1\",\"name\":\"${"x".repeat(PLAYLIST_LABEL_BYTES)}\",\"count\":0}]}")
        val serving = worker.submit {
            for ((path, json) in replies) socket.accept().use { client ->
                client.soTimeout = 5000
                val input = client.getInputStream().bufferedReader(Charsets.UTF_8)
                assertEquals("GET $path HTTP/1.1", input.readLine())
                while (!input.readLine().isNullOrEmpty()) { }
                val body = json.toByteArray(Charsets.UTF_8)
                client.getOutputStream().apply {
                    write(("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                    write(body); flush()
                }
            }
        }
        try {
            model.address = "http://127.0.0.1:${socket.localPort}"
            model.connect()
            pumpUntil { !model.busy && model.offline }
            assertTrue(model.error.orEmpty().contains("16 KiB"))
            assertTrue(model.error.orEmpty().contains("saved copies still play"))
            assertEquals(1, model.saved.size)
            assertTrue(model.saved.single().complete)
            assertTrue(model.allTracks.isEmpty())
            serving.get(5, TimeUnit.SECONDS)
        } finally { socket.close(); worker.shutdownNow(); worker.awaitTermination(5, TimeUnit.SECONDS) }
    }

    @Test fun offlineModelPublishesBoundedPagesAndClampsAfterRefreshWithoutLosingSavedRows() {
        for (i in 0..74) {
            val id = "saved/page_$i"
            val request = DownloadRequest.Builder(id, Uri.parse("opaque:old-source")).setCustomCacheKey(id)
                .setData(encodeSong(TauonTrack(i.toLong(), "Song ${i.toString().padStart(3, '0')}", "Artist", "Album", 1000, true, false))).build()
            seed(id)
            index.putDownload(Download(request, Download.STATE_COMPLETED, 1, 1, bytes.size.toLong(), 0, 0))
        }
        model.listenOffline(); pumpUntil { !model.busy && model.offline }
        assertEquals(75L, model.savedSnapshot?.count)
        assertEquals(50, model.saved.size)
        model.showSavedPage(50); pumpUntil { !model.savedBusy && model.savedOffset == 50L }
        assertEquals(25, model.saved.size)
        assertTrue(model.saved.first().title().contains("050"))
        for (i in 0..39) index.removeDownload("saved/page_$i") // Fixture alters rows, not production deletion.
        model.refreshSaved(); pumpUntil { !model.savedBusy }
        assertNull(model.savedError)
        assertEquals(35L, model.savedSnapshot?.count)
        assertEquals(0L, model.savedOffset)
        assertEquals(35, model.saved.size)
        assertTrue(model.saved.first().title().contains("040"))
        index.getDownloads().use { assertEquals(35, it.count) }
        assertTrue(cache.isCached("saved/page_0", 0, bytes.size.toLong()))
    }

    @Test fun newerPlaybackRequestsAndRefreshRevokePendingSavedQueueCallbacks() {
        unknownCopy()
        model.listenOffline(); pumpUntil { !model.busy && model.offline }
        val ref = model.saved.single().ref
        var applied = 0
        // The case is revocation of PENDING work. A fast real IO worker can otherwise finish
        // before the next test-thread command, legitimately applying an already-complete result.
        val gate = LibraryModel::class.java.getDeclaredField("savedMutex").apply { isAccessible = true }.get(model) as Mutex
        // Cancelled IO work may still be unwinding its real mutex after the UI result.
        // Wait for actual ownership, rather than treating a transient occupied mutex as failure.
        pumpUntil { gate.tryLock() }
        try {
            model.prepareSavedPlayback(ref) { applied++; assertTrue(it is SavedPlaybackResult.Ready) }
            model.cancelSavedPlayback()
            model.prepareSavedPlayback(ref) { applied++; assertTrue(it is SavedPlaybackResult.Ready) }
        } finally { gate.unlock() }
        pumpUntil { !model.savedPreparing }
        assertEquals(1, applied)
        pumpUntil { gate.tryLock() }
        try {
            model.prepareSavedPlayback(ref) { applied++ }
            model.refreshSaved()
        } finally { gate.unlock() }
        pumpUntil { !model.savedBusy }
        assertFalse(model.savedPreparing)
        assertEquals(1, applied)
        assertNull(model.savedError)
    }

    @Test fun aQuietRefreshNeitherBlocksNorRevokesAPendingTapAndRunsAfterIt() {
        unknownCopy()
        model.listenOffline(); pumpUntil { !model.busy && model.offline }
        val before = model.savedSnapshot
        val ref = model.saved.single().ref
        var applied = 0
        val gate = LibraryModel::class.java.getDeclaredField("savedMutex").apply { isAccessible = true }.get(model) as Mutex
        pumpUntil { gate.tryLock() }
        try {
            model.prepareSavedPlayback(ref) { applied++; assertTrue(it is SavedPlaybackResult.Ready) }
            model.refreshSaved(quiet = true)
            assertFalse("Loaded rows stay playable", model.savedBusy)
            assertTrue(model.savedPreparing)
        } finally { gate.unlock() }
        pumpUntil { !model.savedPreparing && model.savedSnapshot != before && !model.savedBusy }
        assertEquals(1, applied)
        assertNull(model.savedError)
        assertEquals(ref, model.saved.single().ref)
    }

    @Test fun aTapOnACatalogRebuiltSinceItLoadedPlaysFromTheRebuiltOne() {
        unknownCopy()
        model.listenOffline(); pumpUntil { !model.busy && model.offline }
        val before = requireNotNull(model.savedSnapshot)
        val ref = model.saved.single().ref
        val worker = Executors.newSingleThreadExecutor()
        try {
            val rebuilt = worker.submit<SavedCatalogSnapshot> { SavedPaging(app).reload(0) {}.page.snapshot }.get(10, TimeUnit.SECONDS)
            assertNotEquals(before, rebuilt)
        } finally { worker.shutdownNow() }
        var result: SavedPlaybackResult? = null
        model.prepareSavedPlayback(ref) { result = it }
        pumpUntil { !model.savedPreparing }
        assertTrue(result is SavedPlaybackResult.Ready)
        assertNull(model.savedError)
        assertNotEquals(before, model.savedSnapshot)
    }

    private fun unknownCopy(): DownloadRequest {
        val request = DownloadRequest.Builder("legacy", Uri.parse("opaque:old-source"))
            .setCustomCacheKey("legacy-key").setData(byteArrayOf(3, 4)).build()
        seed(requireNotNull(request.customCacheKey))
        index.putDownload(Download(request, Download.STATE_COMPLETED, 1, 1, bytes.size.toLong(),
            Download.STOP_REASON_NONE, Download.FAILURE_REASON_NONE))
        return request
    }
    private fun seed(key: String) {
        val hole = requireNotNull(cache.startReadWrite(key, 0, bytes.size.toLong()))
        try {
            val file = cache.startFile(key, 0, bytes.size.toLong())
            file.writeBytes(bytes); cache.commitFile(file, bytes.size.toLong())
            cache.applyContentMetadataMutations(key,
                ContentMetadataMutations.setContentLength(ContentMetadataMutations(), bytes.size.toLong()))
        } finally { cache.releaseHoleSpan(hole) }
    }
    private fun pumpUntil(done: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(1)
        } while (System.nanoTime() < until)
        fail("Timed out waiting for the actual library coroutine/main-looper boundary")
    }
}
