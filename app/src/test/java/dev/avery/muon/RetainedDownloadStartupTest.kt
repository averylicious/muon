package dev.avery.muon

import android.app.Notification
import android.database.CursorWindow
import android.database.sqlite.SQLiteBlobTooBigException
import android.database.sqlite.SQLiteCursor
import android.net.Uri
import android.os.Looper
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadCursor
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.offline.DownloadProgress
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.Downloader
import androidx.media3.exoplayer.offline.DownloaderFactory
import androidx.media3.exoplayer.offline.WritableDownloadIndex
import androidx.media3.exoplayer.scheduler.Requirements
import java.io.IOException
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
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

/** Actual Media3 initialization/tasks + native SQLite and disposable cache. No Android service or phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class RetainedDownloadStartupTest {
    @get:Rule val folders = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var database: StandaloneDatabaseProvider
    private lateinit var cache: SimpleCache
    private lateinit var index: DefaultDownloadIndex
    private var manager: DownloadManager? = null
    private val payload = byteArrayOf(1, 2, 3, 4)

    @Before fun setUp() {
        database = StandaloneDatabaseProvider(app)
        cache = SimpleCache(folders.newFolder(), NoOpCacheEvictor(), database)
        cache.checkInitialization()
        index = DefaultDownloadIndex(database, "retained_startup")
    }

    @After fun tearDown() {
        try {
            manager?.release()
            cache.release()
        } finally {
            database.close()
        }
    }

    @Test fun unfinishedSavesBecomeInterruptedWithRetryKeepBytesAndNeverResumeAcrossRestarts() {
        val song = TauonTrack(42, "Kept title", "Artist", "Album", 1000, true, false)
        val originals = listOf(Download.STATE_QUEUED, Download.STATE_DOWNLOADING, Download.STATE_RESTARTING)
            .mapIndexed { i, state -> put("entry-$i", "entry-$i", state, encodeSong(song)) }
        originals.forEach { seed(it.request.id, partial = true) }
        val creations = AtomicInteger()
        val never = DownloaderFactory { creations.incrementAndGet(); error("Retained tasks must not start") }

        repeat(2) {
            start(RetainedDownloadIndex(index), never)
            requireNotNull(manager).resumeDownloads()
            pumpUntil { requireNotNull(manager).isIdle }
            assertEquals(0, creations.get())
            for (old in originals) {
                val held = requireNotNull(index.getDownload(old.request.id))
                assertEquals(old.request, held.request)
                assertEquals(old.startTimeMs, held.startTimeMs)
                assertEquals(old.updateTimeMs, held.updateTimeMs)
                assertEquals(old.contentLength, held.contentLength)
                assertEquals(old.bytesDownloaded, held.bytesDownloaded)
                assertEquals(old.percentDownloaded, held.percentDownloaded, 0f)
                assertEquals(Download.STATE_STOPPED, held.state)
                assertEquals(RETAINED_STOP_REASON, held.stopReason)
                assertTrue(cache.isCached(old.request.id, 0, 2))
            }
            requireNotNull(manager).release()
            manager = null
        }

        val entries = savedInventory(SavedShelf.Phone, rows(), cache, PlayedClaims.none()) { false }
        assertEquals(3, entries.size)
        for (entry in entries) {
            assertEquals(song, entry.displaySong)
            assertTrue(entry.stoppedAfterRestart)
            assertFalse(entry.complete)
            assertTrue(entry.canRetry)
            assertEquals("Interrupted", entry.statusText(playing = null))
        }
    }

    @Test fun unfinishedRemovalIsStoppedBeforeDeletingBytes() {
        val pending = put("pending", "shared", Download.STATE_REMOVING)
        val other = put("other", "shared", Download.STATE_COMPLETED)
        seed("shared")
        val real = DefaultDownloaderFactory(androidx.media3.datasource.cache.CacheDataSource.Factory().setCache(cache), Runnable::run)
        val creations = AtomicInteger()
        val factory = DownloaderFactory { request -> creations.incrementAndGet(); real.createDownloader(request) }

        start(RetainedDownloadIndex(index), factory)
        requireNotNull(manager).resumeDownloads()
        pumpUntil { requireNotNull(manager).isIdle }

        val held = requireNotNull(index.getDownload("pending"))
        assertEquals(Download.STATE_STOPPED, held.state)
        assertEquals(RETAINED_STOP_REASON, held.stopReason)
        assertEquals(pending.request, held.request)
        assertEquals(other.request, requireNotNull(index.getDownload("other")).request)
        assertEquals(0, creations.get())
        assertTrue(cache.isCached("shared", 0, 4))

        val entries = savedInventory(SavedShelf.Phone, rows(), cache, PlayedClaims.none()) { false }
        val saved = entries.single { it.ref.requestId == "pending" }
        assertTrue(saved.stoppedAfterRestart)
        assertTrue(saved.complete)
        assertFalse(soleOwner(rows(), "pending"))
    }

    @Test fun stoppedRowsInManagerStayIdleAndNewSavesAndRemovalsWorkNormally() {
        val completed = put("finished", "finished", Download.STATE_COMPLETED)
        put("retained", "retained", Download.STATE_QUEUED)
        seed("finished")
        seed("retained", partial = true)

        val downloaded = AtomicInteger()
        val factory = DownloaderFactory { request ->
            object : Downloader {
                override fun download(progressListener: Downloader.ProgressListener?) {
                    downloaded.incrementAndGet()
                    seed(request.customCacheKey ?: request.id)
                }
                override fun cancel() = Unit
                override fun remove() {
                    cache.removeResource(request.customCacheKey ?: request.id)
                }
            }
        }
        start(RetainedDownloadIndex(index), factory)
        val m = requireNotNull(manager)
        m.requirements = Requirements(0)
        m.resumeDownloads()
        pumpUntil { m.isIdle }

        // Stopped rows stay in the manager without keeping it busy or showing a downloading/removing title.
        assertTrue(m.isIdle)
        assertEquals(listOf("retained"), m.currentDownloads.map { it.request.id })
        val notification = DownloadNotificationHelper(app, "downloads")
            .buildProgressNotification(app, R.drawable.ic_notification, null, null, m.currentDownloads, 0)
        assertNull(notification.extras.getCharSequence(Notification.EXTRA_TITLE))
        assertEquals(completed.request, index.getDownload("finished")?.request)
        assertEquals(Download.STATE_COMPLETED, index.getDownload("finished")?.state)

        // A save started after the restart runs normally while the retained row stays stopped.
        val fresh = DownloadRequest.Builder("saved/new", Uri.parse("http://127.0.0.1:7814/api1/fileopus/9"))
            .setCustomCacheKey("saved/new").setData(byteArrayOf(8)).build()
        m.addDownload(fresh)
        pumpUntil { index.getDownload(fresh.id)?.state == Download.STATE_COMPLETED && m.isIdle }
        assertEquals(1, downloaded.get())
        assertTrue(cache.isCached(fresh.id, 0, 4))
        assertEquals(Download.STATE_STOPPED, index.getDownload("retained")?.state)

        // Deliberate removals remove both completed and stopped rows along with their bytes.
        m.removeDownload("finished")
        m.removeDownload("retained")
        pumpUntil { index.getDownload("finished") == null && index.getDownload("retained") == null && m.isIdle }
        assertTrue(cache.getCachedSpans("finished").isEmpty())
        assertTrue(cache.getCachedSpans("retained").isEmpty())
        assertEquals(Download.STATE_COMPLETED, index.getDownload(fresh.id)?.state)
    }

    @Test fun failedInitialScanNeverRescansOrStopsNewDownloads() {
        put("old", "old", Download.STATE_REMOVING)
        seed("old")
        val scans = AtomicInteger()
        val onceUnreadable = object : WritableDownloadIndex by index {
            override fun getDownloads(vararg states: Int): DownloadCursor {
                if (scans.incrementAndGet() == 1) throw IOException("Initial scan failed")
                return index.getDownloads(*states)
            }
        }
        val guard = RetainedDownloadIndex(onceUnreadable)
        start(guard, DownloaderFactory { error("No tasks may start") })

        val fresh = DownloadRequest.Builder("saved/new", Uri.parse("http://127.0.0.1:7814/9"))
            .setCustomCacheKey("saved/new").build()
        requireNotNull(manager).addDownload(fresh, 7)
        pumpUntil { index.getDownload(fresh.id)?.stopReason == 7 }

        assertThrows(IOException::class.java) { guard.getDownloads().close() }
        assertEquals(1, scans.get())
        assertEquals(7, index.getDownload(fresh.id)?.stopReason)
        assertEquals(Download.STATE_REMOVING, index.getDownload("old")?.state)
        assertTrue(cache.isCached("old", 0, 4))
    }

    @Test fun unreadableStartupScanStartsNoTaskAndKeepsRawRowsAndBytes() {
        val pending = put("pending", "pending", Download.STATE_REMOVING)
        seed("pending")
        val unreadable = object : WritableDownloadIndex by index {
            override fun getDownloads(vararg states: Int): DownloadCursor = throw IOException("Fixture scan unavailable")
        }
        val creations = AtomicInteger()
        start(RetainedDownloadIndex(unreadable), DownloaderFactory {
            creations.incrementAndGet()
            error("An unreadable startup must start no task")
        })
        assertEquals(0, creations.get())
        assertEquals(pending.request, index.getDownload("pending")?.request)
        assertEquals(Download.STATE_REMOVING, index.getDownload("pending")?.state)
        assertTrue(cache.isCached("pending", 0, 4))
    }

    // Small native window triggers a real SQLiteBlobTooBigException (Media3 only catches IOException on init).
    private class SmallWindowIndex(private val actual: DefaultDownloadIndex) : WritableDownloadIndex by actual {
        val cursors = java.util.concurrent.CopyOnWriteArrayList<DownloadCursor>()
        override fun getDownloads(vararg states: Int): DownloadCursor {
            val cursor = actual.getDownloads(*states)
            val field = cursor.javaClass.getDeclaredField("cursor").apply { isAccessible = true }
            val sqlite = field.get(cursor) as SQLiteCursor
            sqlite.setWindow(CursorWindow("retained-small-window", 32L * 1024))
            cursors += cursor
            return cursor
        }
    }

    @Test fun nativeWindowFailureInStartupBecomesIoExceptionWithoutChangingRows() {
        val original = put("oversized", "shared", Download.STATE_REMOVING, ByteArray(256 * 1024) { 9 })
        seed("shared")
        val small = SmallWindowIndex(index)
        small.getDownloads().use { cursor ->
            assertThrows(SQLiteBlobTooBigException::class.java) { cursor.moveToNext() }
        }
        val guard = RetainedDownloadIndex(small)
        val creations = AtomicInteger()
        start(guard, DownloaderFactory { creations.incrementAndGet(); error("No task may start") })
        assertTrue(requireNotNull(manager).currentDownloads.isEmpty())
        assertEquals(0, creations.get())
        val after = requireNotNull(index.getDownload("oversized"))
        assertEquals(original.request, after.request)
        assertEquals(original.state, after.state)
        assertTrue(cache.isCached("shared", 0, 4))
        val count = small.cursors.size
        val refused = assertThrows(IOException::class.java) { guard.getDownloads().close() }
        assertTrue(refused.cause is SQLiteBlobTooBigException)
        assertEquals("Latched refusal never rescans", count, small.cursors.size)
        assertTrue(small.cursors.all { it.isClosed })
    }

    @Test fun nativeWindowFailureInCursorReadBecomesIoException() {
        val original = put("stopped", "stopped", Download.STATE_STOPPED, ByteArray(256 * 1024) { 8 })
        seed("stopped", partial = true)
        val small = SmallWindowIndex(index)
        val guard = RetainedDownloadIndex(small)
        val creations = AtomicInteger()
        start(guard, DownloaderFactory { creations.incrementAndGet(); error("No task may start") })
        assertTrue(requireNotNull(manager).currentDownloads.isEmpty())
        assertEquals(0, creations.get())
        assertEquals(original.request, index.getDownload("stopped")?.request)
        assertEquals(original.state, index.getDownload("stopped")?.state)
        assertTrue(cache.isCached("stopped", 0, 2))
        assertTrue(small.cursors.all { it.isClosed })
        guard.getDownloads().use { cursor ->
            val refused = assertThrows(IOException::class.java) { cursor.moveToNext() }
            assertTrue(refused.cause is SQLiteBlobTooBigException)
        }
    }

    private fun start(downloadIndex: WritableDownloadIndex, factory: DownloaderFactory) {
        manager = DownloadManager(app, downloadIndex, factory)
        pumpUntil { requireNotNull(manager).isInitialized && requireNotNull(manager).isIdle }
    }

    private fun put(
        id: String,
        key: String,
        state: Int,
        data: ByteArray = byteArrayOf(9, 0, 8),
        start: Long = 123,
        update: Long = 456,
    ): Download {
        val request = DownloadRequest.Builder(id, Uri.parse("http://127.0.0.1:7814/api1/file/$id"))
            .setCustomCacheKey(key).setData(data).build()
        val progress = DownloadProgress().apply { bytesDownloaded = 2; percentDownloaded = 50f }
        return Download(request, state, start, update, 4, Download.STOP_REASON_NONE, Download.FAILURE_REASON_NONE, progress)
            .also(index::putDownload)
    }

    private fun rows(): List<Download> = ArrayList<Download>().also { result ->
        index.getDownloads().use { while (it.moveToNext()) result += it.download }
    }

    private fun seed(key: String, partial: Boolean = false) {
        val bytes = if (partial) payload.copyOf(2) else payload
        val hole = requireNotNull(cache.startReadWrite(key, 0, bytes.size.toLong()))
        try {
            val file = cache.startFile(key, 0, bytes.size.toLong())
            file.writeBytes(bytes)
            cache.commitFile(file, bytes.size.toLong())
            cache.applyContentMetadataMutations(
                key,
                ContentMetadataMutations.setContentLength(ContentMetadataMutations(), payload.size.toLong()),
            )
        } finally {
            cache.releaseHoleSpan(hole)
        }
    }

    private fun pumpUntil(done: () -> Boolean) {
        val until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        do {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(1)
        } while (System.nanoTime() < until)
        fail("Timed out waiting for the real manager's index/task boundary")
    }
}
