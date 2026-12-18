@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package dev.avery.muon

import android.os.Looper
import androidx.media3.datasource.cache.SimpleCache
import java.io.Closeable
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class StoragePreparationNativeTest {
    private val app get()=RuntimeEnvironment.getApplication()
    private fun open(owner:StorageStartup<OfflineStore.PreparedStorage>)=owner.open { OfflineStore.prepareLegacy(app,it) }
    /** Only this isolated fixture's unopened service/cache graph is drained. No production reset. */
    private fun cleanup(owner:StorageStartup<OfflineStore.PreparedStorage>) {
        val handles=StorageStartup::class.java.getDeclaredField("handles").apply { isAccessible=true }.get(owner) as Array<*>
        for(resource in handles.reversed()) when(resource) {
            is ExecutorService -> { resource.shutdown(); assertTrue(resource.awaitTermination(5,TimeUnit.SECONDS)) }
            is SimpleCache -> resource.release()
            is Closeable -> resource.close()
        }
    }
    @Test fun realLegacyPreparationRequiresWorkerAndDoesNotBindAnyManager() {
        assertSame(Looper.getMainLooper(),Looper.myLooper())
        val rejected=StorageStartup<OfflineStore.PreparedStorage>()
        assertThrows(IllegalStateException::class.java) { open(rejected) }; assertEquals(0,rejected.retained)
        val owner=StorageStartup<OfflineStore.PreparedStorage>(); val executor=Executors.newSingleThreadExecutor()
        val retired=File(app.noBackupFilesDir,"download-marks-v1.db").apply { parentFile?.mkdirs(); writeText("x") }
        val catalog=File(app.noBackupFilesDir,"saved-catalog-v1.db").apply { writeText("x") }
        val catalogWal=File(app.noBackupFilesDir,"saved-catalog-v1.db-wal").apply { writeText("x") }
        try {
            val ready=executor.submit<Any> { open(owner) }.get(10,TimeUnit.SECONDS)
            assertFalse("Preparation deletes retired derived stores",retired.exists())
            assertFalse(catalog.exists()); assertFalse(catalogWal.exists())
            assertTrue(app.getDatabasePath("exoplayer_internal.db").exists())
            val phone=ready.javaClass.getDeclaredField("phone").apply { isAccessible=true }.get(ready)
            val cache=phone.javaClass.getDeclaredField("cache").apply { isAccessible=true }.get(phone) as SimpleCache
            cache.checkInitialization(); assertTrue(SimpleCache.isCacheFolderLocked(File(app.filesDir,"downloads")))
            assertFalse(phone.javaClass.declaredFields.any { it.type==androidx.media3.exoplayer.offline.DownloadManager::class.java })
            assertNull(OfflineStore.current())
        } finally { cleanup(owner); executor.shutdownNow() }
    }
}
