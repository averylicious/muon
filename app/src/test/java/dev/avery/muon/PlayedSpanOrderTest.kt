@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import android.content.Context
import android.content.ContextWrapper
import android.net.Uri
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class PlayedSpanOrderTest {
    @get:Rule val folders = TemporaryFolder()
    private lateinit var context: Context
    private lateinit var database: StandaloneDatabaseProvider
    private val caches = ArrayList<SimpleCache>()
    @Before fun setup() {
        val root = folders.newFolder()
        context = object : ContextWrapper(RuntimeEnvironment.getApplication()) {
            override fun getNoBackupFilesDir() = root
        }
        database = StandaloneDatabaseProvider(context)
    }
    @After fun close() {
        try { caches.asReversed().forEach { it.release() } } finally { database.close() }
    }

    @Test fun oldestFollowsTouchOrderAndSkipsTheKeptAndProtectedKeys() {
        val order = MemoryPlayedSpanOrder()
        val spans = (0..12).map { n -> CacheSpan("played:$n", 0, 4, (n % 5).toLong(), File("fixture")) }
        spans.reversed().forEach(order::add)
        assertEquals(13L, order.count)
        val touched = spans[0]
        order.remove(touched)
        order.add(CacheSpan(touched.key, touched.position, touched.length, 99, touched.file))
        assertEquals(13L, order.count)
        assertEquals("played:10", order.oldest(null) { true })
        assertEquals("played:5", order.oldest("played:10") { true })
        assertEquals("played:1", order.oldest(null) { it != "played:5" && it != "played:10" })
        assertNull(order.oldest(null) { false })
    }

    @Test fun realCacheEvictsAWholePlayedSongButNeverAClaimedKeyOrSavedDownload() {
        val claims = PlayedClaims()
        val order = MemoryPlayedSpanOrder()
        val evictor = PlayedSongEvictor(64, claims::removable, order) {}
        val cache = cache(evictor)
        seed(cache, "played:old", 0, 4); seed(cache, "played:old", 8, 4)
        seed(cache, "played:claimed", 0, 4); seed(cache, "saved:explicit", 0, 8)
        // Unknown download-index ownership protects every played key, even over budget.
        evictor.resize(0)
        assertTrue(cache.isCached("played:old",0,4))
        val index = DefaultDownloadIndex(database, "played_order")
        val request = DownloadRequest.Builder("hidden/owner", Uri.parse("https://fixture.invalid/audio"))
            .setCustomCacheKey("played:claimed").build()
        index.putDownload(Download(request, Download.STATE_COMPLETED, 1, 2, 4,
            Download.STOP_REASON_NONE, Download.FAILURE_REASON_NONE))
        claims.read(index)
        assertTrue(claims.known)
        evictor.resize(4)
        assertFalse(cache.isCached("played:old",0,1))
        assertFalse(cache.isCached("played:old",8,1))
        assertTrue(cache.isCached("played:claimed",0,4))
        assertTrue(cache.isCached("saved:explicit",0,8))
        assertEquals(request,index.getDownload(request.id)?.request)
        assertEquals(1L,order.count)
        // Keep the resource being written even when its own size exceeds the setting.
        seed(cache,"played:writing",0,8)
        assertTrue(cache.isCached("played:writing",0,8))
        assertTrue(cache.isCached("played:claimed",0,4))
        evictor.clear()
        assertFalse(cache.isCached("played:writing",0,1))
        assertTrue(cache.isCached("played:claimed",0,4))
        assertTrue(cache.isCached("saved:explicit",0,8))
    }

    @Test fun playedInventoryAndCountListOnlyCompleteCopiesAndClearRemovesThemAll() {
        val evictor = PlayedSongEvictor(DEFAULT_CACHE_LIMIT, claimsAllowAll) {}
        val cache = cache(evictor)
        val keys = (0..5).map { playedKey("http://127.0.0.1:7814/$it") }
        for ((n,key) in keys.withIndex()) {
            seed(cache,key,0,2); if (n != 5) seed(cache,key,2,2)
            cache.applyContentMetadataMutations(key,
                ContentMetadataMutations.setContentLength(ContentMetadataMutations(),4L))
        }
        // Empty metadata-only resources have no full audio, so were never visible played copies.
        cache.applyContentMetadataMutations(playedKey("http://127.0.0.1:7814/empty"),
            ContentMetadataMutations.setContentLength(ContentMetadataMutations(),4L))
        val index = DefaultDownloadIndex(database,"played_stream")
        val claims = PlayedClaims.none()
        val expected = savedInventory(SavedShelf.Phone,index,cache,claims) { false }
        assertEquals(keys.take(5),expected.map { it.ref.key })
        val streamed = ArrayList<SavedEntry>()
        forEachSavedEntry(SavedShelf.Phone,index,cache,claims,{false}) { streamed += it }
        assertEquals(expected,streamed)
        assertEquals(5L,countCompleteSavedCopies(SavedShelf.Phone,index,cache,true))
        evictor.clear()
        assertTrue(keys.all { !cache.isCached(it,0,1) })
    }

    private val claimsAllowAll: (String) -> Boolean = { true }
    private fun cache(evictor: PlayedSongEvictor) =
        SimpleCache(folders.newFolder(),evictor,database).also { caches += it; it.checkInitialization() }
    private fun seed(cache: SimpleCache, key: String, position: Long, length: Int) {
        val hole = requireNotNull(cache.startReadWrite(key,position,length.toLong()))
        try {
            val file = cache.startFile(key,position,length.toLong())
            file.writeBytes(ByteArray(length) { 7 })
            cache.commitFile(file,length.toLong())
        } finally { cache.releaseHoleSpan(hole) }
    }
}
