@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package dev.avery.muon

import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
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

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],manifest=Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class CardCacheOpeningTest {
    @get:Rule val folders=TemporaryFolder()
    private val database by lazy { StandaloneDatabaseProvider(RuntimeEnvironment.getApplication()) }
    private val caches=ArrayList<SimpleCache>()
    @After fun close() { try { caches.asReversed().forEach { it.release() } } finally { database.close() } }
    private fun write(cache:SimpleCache,key:String,bytes:ByteArray) {
        val hole=requireNotNull(cache.startReadWrite(key,0,bytes.size.toLong()))
        try { val file=cache.startFile(key,0,bytes.size.toLong()); file.writeBytes(bytes); cache.commitFile(file,bytes.size.toLong()) }
        finally { cache.releaseHoleSpan(hole) }
    }

    @Test fun aCardThatCannotInitializeIsReleasedAndThePhoneKeepsWorking() {
        val phone=SimpleCache(folders.newFolder("phone"),NoOpCacheEvictor(),database).also { caches+=it; it.checkInitialization() }
        write(phone,"saved/before",byteArrayOf(1,2,3))
        // A file where the card's cache folder belongs: Media3 cannot list it, so initialization fails.
        val card=folders.newFile("card-downloads")
        assertNull(OfflineStore.openCardCache(card,database))
        assertFalse("The failed cache's folder lock was released",SimpleCache.isCacheFolderLocked(card))

        write(phone,"saved/after",byteArrayOf(4,5,6))
        assertTrue(phone.isCached("saved/before",0,3)); assertTrue(phone.isCached("saved/after",0,3))

        // Once the card is usable, its folder opens in the same process.
        assertTrue(card.delete()); assertTrue(card.mkdir())
        val reopened=requireNotNull(OfflineStore.openCardCache(card,database)).also(caches::add)
        write(reopened,"saved/card",byteArrayOf(7))
        assertTrue(reopened.isCached("saved/card",0,1))
    }

    @Test fun aFolderAlreadyOwnedByAnotherCacheIsRefusedWithoutReleasingThatOwner() {
        val folder=folders.newFolder("owned")
        val owner=SimpleCache(folder,NoOpCacheEvictor(),database).also { caches+=it; it.checkInitialization() }
        assertNull(OfflineStore.openCardCache(folder,database))
        assertTrue(SimpleCache.isCacheFolderLocked(folder))
        write(owner,"saved/kept",byteArrayOf(1))
        assertTrue(owner.isCached("saved/kept",0,1))
    }
}
