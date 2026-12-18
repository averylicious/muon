package dev.avery.muon

import android.net.Uri
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadCursor
import androidx.media3.exoplayer.offline.DownloadIndex
import androidx.media3.exoplayer.offline.DownloadRequest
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
import java.io.File
import java.io.IOException

/** Real SimpleCache folders and the real shared database; no manager, service or network. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
class SavedOrphanSweepTest {
    @get:Rule val folders = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private lateinit var database: StandaloneDatabaseProvider
    private val caches = mutableListOf<SimpleCache>()
    private val bytes = byteArrayOf(1, 2, 3, 4)

    @Before fun setUp() { database = StandaloneDatabaseProvider(app) }

    @After fun tearDown() {
        try { caches.asReversed().forEach { it.release() } } finally { database.close() }
    }

    /** Pinned-version receipt: Media3 itself drops span files its wiped index no longer names. */
    @Test fun aWipedDatabaseLeavesNoKeysOrSpanFilesOnReopen() {
        val folder = folders.newFolder("flash")
        val before = open(folder)
        write(before, "saved/k")
        assertEquals(setOf("saved/k"), before.keys)
        close(before)
        assertEquals(1, spanFiles(folder).size)
        database.close()
        app.deleteDatabase(StandaloneDatabaseProvider.DATABASE_NAME)
        database = StandaloneDatabaseProvider(app)
        val after = open(folder)
        assertTrue(after.keys.isEmpty())
        assertTrue(spanFiles(folder).isEmpty())
    }

    @Test fun anIndexedKeyWithSpansButNoRowIsSwept() {
        val folder = folders.newFolder("orphan")
        val cache = open(folder)
        write(cache, "saved/orphan")
        write(cache, "saved/kept")
        val index = DefaultDownloadIndex(database, "sweep")
        put(index, "saved/kept", "saved/kept", Download.STATE_COMPLETED)
        assertEquals(1, sweepOrphans(cache, index) { false })
        assertEquals(setOf("saved/kept"), cache.keys)
        assertTrue(cache.getCachedSpans("saved/orphan").isEmpty())
        assertEquals(1, spanFiles(folder).size)
        close(cache)
        assertEquals("The sweep is durable", setOf("saved/kept"), open(folder).keys)
    }

    @Test fun aRowInAnyStateKeepsItsKeyAndSparedKeysStay() {
        val cache = open(folders.newFolder("states"))
        val index = DefaultDownloadIndex(database, "sweep")
        val states = listOf(Download.STATE_COMPLETED, Download.STATE_STOPPED, Download.STATE_REMOVING,
            Download.STATE_FAILED, Download.STATE_QUEUED)
        for (state in states) {
            write(cache, "saved/$state")
            put(index, "saved/$state", "saved/$state", state)
        }
        // An older row with no custom key owns its address.
        val legacy = "http://192.168.1.20:7814/api1/fileopus/7"
        write(cache, legacy)
        put(index, "http://192.168.1.20:7814/7", null, Download.STATE_COMPLETED)
        write(cache, playedKey("saved/heard"))
        write(cache, "saved/orphan")
        val owned = states.map { "saved/$it" }.toSet() + legacy
        assertEquals(1, sweepOrphans(cache, index) { it.startsWith(PLAYED_PREFIX) })
        assertEquals(owned + playedKey("saved/heard"), cache.keys)
        // The card spares nothing: a played key there has no owner.
        assertEquals(1, sweepOrphans(cache, index) { false })
        assertEquals(owned, cache.keys)
        owned.forEach { assertEquals(it, bytes.size.toLong(), cache.getCachedBytes(it, 0, bytes.size.toLong())) }
    }

    @Test fun aFailedIndexReadSweepsNothing() {
        val folder = folders.newFolder("failed")
        val cache = open(folder)
        write(cache, "saved/a")
        write(cache, "saved/b")
        val index = DefaultDownloadIndex(database, "sweep")
        put(index, "saved/a", "saved/a", Download.STATE_COMPLETED)
        put(index, "saved/c", "saved/c", Download.STATE_COMPLETED)
        val unreadable = object : DownloadIndex by index {
            override fun getDownloads(vararg states: Int): DownloadCursor = throw IOException("Injected index failure")
        }
        assertThrows(IOException::class.java) { sweepOrphans(cache, unreadable) { false } }
        val partial = object : DownloadIndex by index {
            override fun getDownloads(vararg states: Int): DownloadCursor {
                val cursor = index.getDownloads(*states)
                var rows = 0
                return object : DownloadCursor by cursor {
                    override fun moveToNext(): Boolean {
                        if (++rows == 2) throw IllegalStateException("Injected row failure")
                        return cursor.moveToNext()
                    }
                }
            }
        }
        assertThrows(IllegalStateException::class.java) { sweepOrphans(cache, partial) { false } }
        assertEquals(setOf("saved/a", "saved/b"), cache.keys)
        assertEquals(2, spanFiles(folder).size)
    }

    private fun open(folder: File): SimpleCache =
        SimpleCache(folder, NoOpCacheEvictor(), database).also { it.checkInitialization(); caches += it }

    private fun close(cache: SimpleCache) {
        cache.release()
        caches.remove(cache)
    }

    private fun spanFiles(folder: File): List<File> = folder.walkTopDown().filter { it.name.endsWith(".v3.exo") }.toList()

    private fun write(cache: SimpleCache, key: String) {
        val hole = cache.startReadWrite(key, 0, bytes.size.toLong())
        try {
            val file = cache.startFile(key, 0, bytes.size.toLong())
            file.writeBytes(bytes)
            cache.commitFile(file, bytes.size.toLong())
        } finally { cache.releaseHoleSpan(hole) }
    }

    private fun put(index: DefaultDownloadIndex, id: String, key: String?, state: Int) {
        val request = DownloadRequest.Builder(id, Uri.parse("http://192.168.1.20:7814/api1/fileopus/7"))
            .setCustomCacheKey(key).build()
        index.putDownload(Download(request, state, 1, 1, bytes.size.toLong(),
            if (state == Download.STATE_STOPPED) RETAINED_STOP_REASON else Download.STOP_REASON_NONE,
            if (state == Download.STATE_FAILED) Download.FAILURE_REASON_UNKNOWN else Download.FAILURE_REASON_NONE))
    }
}
