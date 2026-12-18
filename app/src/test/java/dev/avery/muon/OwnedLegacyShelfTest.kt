@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package dev.avery.muon

import androidx.media3.common.C
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloaderFactory
import org.junit.After
import org.junit.Assert.*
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
@Config(sdk=[34],manifest=Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class OwnedLegacyShelfTest {
    @get:Rule val folders=TemporaryFolder()
    private val app get()=RuntimeEnvironment.getApplication()
    private val database by lazy { StandaloneDatabaseProvider(app) }
    private val caches=ArrayList<SimpleCache>()
    private val managers=ArrayList<DownloadManager>()
    private val payload=byteArrayOf(1,2,3,4)
    private val spec=DataSpec.Builder().setUri("https://fixture.invalid/saved").setKey("kept").build()
    @After fun close() { try { managers.forEach { it.release() }; caches.forEach { it.release() } } finally { database.close() } }
    private fun shelf():Shelf {
        val cache=SimpleCache(folders.newFolder(),NoOpCacheEvictor(),database).also { caches+=it; it.checkInitialization() }
        val hole=cache.startReadWrite("kept",0,4)
        try { val file=cache.startFile("kept",0,4); file.writeBytes(payload); cache.commitFile(file,4) }
        finally { cache.releaseHoleSpan(hole) }
        cache.applyContentMetadataMutations("kept",ContentMetadataMutations.setContentLength(ContentMetadataMutations(),4))
        val manager=DownloadManager(app,DefaultDownloadIndex(database,"shelf${managers.size}"),
            DownloaderFactory { error("No fixture downloads") }).also { managers+=it }
        return Shelf(cache,manager,MuonDownloadService::class.java)
    }
    @Test fun phoneAndCardReadersReadToEofIndependentlyAndReopen() {
        val phone=shelf(); val card=shelf()
        val one=phone.savedSource.createDataSource(); val two=card.savedSource.createDataSource()
        try {
            repeat(2) {
                one.open(spec); two.open(spec)
                for(reader in listOf(one,two)) {
                    val bytes=ByteArray(4); assertEquals(4,reader.read(bytes,0,4)); assertArrayEquals(payload,bytes)
                    assertEquals(C.RESULT_END_OF_INPUT,reader.read(bytes,0,4))
                }
                one.close(); two.close()
            }
            assertTrue(phone.available()); assertTrue(card.available())
            assertEquals(SavedCoverage.Full,phone.audio.inspect("kept").coverage)
        } finally { one.close(); two.close() }
    }
    @Test fun aMissingCopyFailsWithoutReachingTheNetworkOrWritingTheCache() {
        val phone=shelf()
        val reader=phone.savedSource.createDataSource()
        val missing=DataSpec.Builder().setUri("https://fixture.invalid/missing").setKey("missing").build()
        try { assertThrows(IOException::class.java) { reader.open(missing) } } finally { reader.close() }
        assertFalse("missing" in phone.cache.keys)
    }
}
