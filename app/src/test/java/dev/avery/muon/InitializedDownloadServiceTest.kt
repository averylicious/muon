@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.ByteArrayDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadService
import java.util.concurrent.TimeUnit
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
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class InitializedDownloadServiceTest {
    @get:Rule val folders = TemporaryFolder()
    private val app get() = RuntimeEnvironment.getApplication()
    private val storeField = OfflineStore::class.java.getDeclaredField("store").apply { isAccessible = true }
    private var previousStore: Any? = null

    @Before fun setUp() {
        DownloadService.clearDownloadManagerHelpers()
        previousStore = storeField.get(null)
        storeField.set(null, null)
    }

    @After fun tearDown() {
        storeField.set(null, previousStore)
        DownloadService.clearDownloadManagerHelpers()
    }

    @Test fun stickyRestartBeforeStorageOpensStopsWithoutAttachingOrCrashing() {
        for (clazz in listOf(MuonDownloadService::class.java, MuonCardDownloadService::class.java)) {
            val controller = Robolectric.buildService(clazz).create()
            val service = controller.get()
            val mode = service.onStartCommand(null, 0, 1)
            assertEquals(Service.START_NOT_STICKY, mode)
            assertTrue(shadowOf(service).isStoppedBySelf)
            assertNull(shadowOf(service).lastForegroundNotification)
            service.onTaskRemoved(Intent())
            controller.destroy()
            assertNull(OfflineStore.current())
        }
    }

    @Test fun actionIntentBeforeStorageOpensStopsWithoutCrashing() {
        val controller = Robolectric.buildService(MuonDownloadService::class.java).create()
        val service = controller.get()
        val mode = service.onStartCommand(Intent(app, MuonDownloadService::class.java).setAction(DownloadService.ACTION_INIT), 0, 1)
        assertEquals(Service.START_NOT_STICKY, mode)
        assertTrue(shadowOf(service).isStoppedBySelf)
        assertNull(shadowOf(service).lastForegroundNotification)
        controller.destroy()
    }

    @Test fun afterEarlyStopResumeStartsServiceAndFreshInstanceAttaches() {
        val early = Robolectric.buildService(MuonDownloadService::class.java).create()
        assertEquals(Service.START_NOT_STICKY, early.get().onStartCommand(null, 0, 1))
        assertTrue(shadowOf(early.get()).isStoppedBySelf)
        early.destroy()

        ReadyStore().use { ready ->
            OfflineStore.resume(app)
            val started = shadowOf(app).nextStartedService
            assertNotNull(started)
            assertEquals(MuonDownloadService::class.java.name, started.component?.className)
            assertEquals(DownloadService.ACTION_INIT, started.action)

            val fresh = Robolectric.buildService(MuonDownloadService::class.java).create()
            try {
                val mode = fresh.get().onStartCommand(started, 0, 2)
                assertEquals(Service.START_STICKY, mode)
                ready.settle()
                assertFalse(ready.manager.downloadsPaused)
            } finally {
                fresh.destroy()
            }
        }
    }

    @Test fun earlyServiceStillAliveWhenStorageOpensAttachesOnNextStartCommand() {
        val controller = Robolectric.buildService(MuonDownloadService::class.java).create()
        val service = controller.get()
        assertEquals(Service.START_NOT_STICKY, service.onStartCommand(null, 0, 1))
        assertTrue(shadowOf(service).isStoppedBySelf)

        ReadyStore().use { ready ->
            try {
                val mode = service.onStartCommand(
                    Intent(app, MuonDownloadService::class.java).setAction(DownloadService.ACTION_INIT), 0, 2,
                )
                assertEquals(Service.START_STICKY, mode)
                ready.settle()
                assertFalse(ready.manager.downloadsPaused)
            } finally {
                controller.destroy()
            }
        }
    }

    private inner class ReadyStore : java.io.Closeable {
        val database = StandaloneDatabaseProvider(app)
        val cache = SimpleCache(folders.newFolder(), NoOpCacheEvictor(), database).apply { checkInitialization() }
        val manager = DownloadManager(
            app,
            database,
            cache,
            DataSource.Factory { ByteArrayDataSource(byteArrayOf(1, 2)) },
            java.util.concurrent.Executor { it.run() },
        )

        init {
            val phone = Shelf(cache, manager, MuonDownloadService::class.java)
            val store = OfflineStore.Store(
                phone = phone,
                art = DownloadArt(folders.newFolder("art")),
                played = PlayedSongEvictor(DEFAULT_CACHE_LIMIT) {},
                prefs = app.getSharedPreferences("service-ready-fixture", Context.MODE_PRIVATE),
                database = database,
                record = {},
                removed = {},
            )
            storeField.set(null, store)
        }

        fun settle() {
            val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
            while (!manager.isInitialized || !manager.isIdle) {
                shadowOf(Looper.getMainLooper()).idle()
                check(System.nanoTime() < end)
                Thread.sleep(5)
            }
            shadowOf(Looper.getMainLooper()).idle()
        }

        override fun close() {
            storeField.set(null, null)
            DownloadService.clearDownloadManagerHelpers()
            manager.release()
            cache.release()
            database.close()
        }
    }
}
