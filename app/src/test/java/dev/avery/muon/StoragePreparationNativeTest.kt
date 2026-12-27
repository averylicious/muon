@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import android.net.Uri
import android.os.Looper
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadRequest
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class StoragePreparationNativeTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val audioBytes = byteArrayOf(1, 2, 3, 4)

    @Test fun preparationRequiresWorkerDeletesRetiredFilesAndLeavesManagersUnbound() {
        assertSame(Looper.getMainLooper(), Looper.myLooper())
        assertThrows(IllegalStateException::class.java) { prepareLegacyStorage(app) }
        val executor = Executors.newSingleThreadExecutor()
        val retired = File(app.noBackupFilesDir, "download-marks-v1.db").apply { parentFile?.mkdirs(); writeText("x") }
        val catalog = File(app.noBackupFilesDir, "saved-catalog-v1.db").apply { writeText("x") }
        val catalogWal = File(app.noBackupFilesDir, "saved-catalog-v1.db-wal").apply { writeText("x") }
        var ready: OfflineStore.PreparedStorage? = null
        try {
            ready = executor.submit<OfflineStore.PreparedStorage> { prepareLegacyStorage(app) }.get(10, TimeUnit.SECONDS)
            assertFalse("Preparation deletes retired derived stores", retired.exists())
            assertFalse(catalog.exists())
            assertFalse(catalogWal.exists())
            assertTrue(app.getDatabasePath("exoplayer_internal.db").exists())
            ready.phone.cache.checkInitialization()
            assertTrue(SimpleCache.isCacheFolderLocked(File(app.filesDir, "downloads")))
            assertNull(OfflineStore.current())
        } finally {
            ready?.let { closePrepared(it) }
            executor.shutdownNow()
        }
    }

    @Test fun existingStableAndCanaryCopiesCoversLyricsAndPlayedCopiesSurviveAndOrphansAreSweptBeforeBind() {
        val files = app.filesDir.canonicalFile
        val stableId = "http://192.168.1.20:7814/7"
        val stableUri = "http://192.168.1.20:7814/api1/fileopus/7"
        val canaryId = "saved/canary-1"
        val playedId = playedKey("saved/heard-1")
        val orphanAudio = "saved/orphan-audio"
        val orphanExtra = "saved/orphan-extra"
        val orphanPlayed = playedKey("saved/orphan-played")

        // Seed pre-existing Stable 0.4.0 + Canary storage layout before Muon opens it.
        val seedDb = StandaloneDatabaseProvider(app)
        val seedCache = SimpleCache(File(app.filesDir, "downloads"), NoOpCacheEvictor(), seedDb).apply { checkInitialization() }
        try {
            writeCache(seedCache, stableUri)
            writeCache(seedCache, canaryId)
            writeCache(seedCache, playedId)
            writeCache(seedCache, orphanAudio)
            val index = DefaultDownloadIndex(seedDb, "")
            index.putDownload(
                Download(
                    DownloadRequest.Builder(stableId, Uri.parse(stableUri)).build(),
                    Download.STATE_COMPLETED, 1, 1, audioBytes.size.toLong(),
                    Download.STOP_REASON_NONE, Download.FAILURE_REASON_NONE,
                ),
            )
            index.putDownload(
                Download(
                    DownloadRequest.Builder(canaryId, Uri.parse("http://192.168.1.20:7814/api1/fileopus/8"))
                        .setCustomCacheKey(canaryId).build(),
                    Download.STATE_COMPLETED, 2, 2, audioBytes.size.toLong(),
                    Download.STOP_REASON_NONE, Download.FAILURE_REASON_NONE,
                ),
            )
        } finally {
            seedCache.release()
            seedDb.close()
        }

        val artDir = File(files, "downloads-art")
        val art = DownloadArt(artDir)
        val legacyCover = File(artDir, "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef")
            .apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(9, 8)) }
        art.keepEntry(canaryId, byteArrayOf(7, 6))
        art.keepEntry(orphanExtra, byteArrayOf(5, 4))

        val lyrics = SavedLyrics(File(files, "downloads-lyrics"), SAVED_ENTRY_SALT)
        lyrics.write(canaryId, "Canary lyrics")
        lyrics.write(orphanExtra, "Orphan lyrics")

        val playedArt = DownloadArt(File(files, "played-art"), salt = PLAYED_ENTRY_SALT)
        playedArt.keepEntry(playedId, byteArrayOf(3, 2))
        playedArt.keepEntry(orphanPlayed, byteArrayOf(1, 0))

        val playedLyrics = SavedLyrics(File(files, "played-lyrics"), PLAYED_ENTRY_SALT)
        playedLyrics.write(playedId, "Played lyrics")
        playedLyrics.write(orphanPlayed, "Orphan played lyrics")

        val executor = Executors.newSingleThreadExecutor()
        var ready: OfflineStore.PreparedStorage? = null
        var store: OfflineStore.Store? = null
        try {
            ready = executor.submit<OfflineStore.PreparedStorage> { prepareLegacyStorage(app) }.get(10, TimeUnit.SECONDS)
            // Sweeps ran during preparation, before any DownloadManager exists.
            assertNull(OfflineStore.current())
            assertFalse(orphanAudio in ready.phone.cache.keys)
            assertFalse(ready.art.hasEntry(orphanExtra))
            assertFalse(ready.lyrics.has(orphanExtra))
            assertFalse(ready.extras.art.hasEntry(orphanPlayed))
            assertFalse(ready.extras.lyrics.has(orphanPlayed))

            // Every listed download, legacy cover, Canary cover/lyrics and played copy survived.
            assertTrue(ready.phone.cache.isCached(stableUri, 0, audioBytes.size.toLong()))
            assertTrue(ready.phone.cache.isCached(canaryId, 0, audioBytes.size.toLong()))
            assertTrue(ready.phone.cache.isCached(playedId, 0, audioBytes.size.toLong()))
            assertArrayEquals(byteArrayOf(9, 8), legacyCover.readBytes())
            assertArrayEquals(byteArrayOf(7, 6), ready.art.forEntry(canaryId))
            assertEquals("Canary lyrics", ready.lyrics.read(canaryId))
            assertArrayEquals(byteArrayOf(3, 2), ready.extras.art.forEntry(playedId))
            assertEquals("Played lyrics", ready.extras.lyrics.read(playedId))

            store = bindPreparedStorage(ready) { _, _, _ -> }
            assertEquals(Download.STATE_COMPLETED, store.phone.manager.downloadIndex.getDownload(stableId)?.state)
            assertEquals(Download.STATE_COMPLETED, store.phone.manager.downloadIndex.getDownload(canaryId)?.state)
        } finally {
            if (store != null) {
                OfflineStore.saver.submit {}.get(10, TimeUnit.SECONDS)
                store.phone.manager.release()
                store.card?.manager?.release()
            }
            ready?.let { closePrepared(it) }
            executor.shutdownNow()
        }
    }

    @Test fun failedPhoneCachePreparationThrowsWithoutDeletingExistingCopiesOrExtras() {
        val files = app.filesDir.canonicalFile
        val cover = File(files, "downloads-art/kept-cover").apply { parentFile?.mkdirs(); writeBytes(byteArrayOf(4, 5)) }
        val lyrics = File(files, "downloads-lyrics/kept-lyrics").apply { parentFile?.mkdirs(); writeText("kept") }
        val db = StandaloneDatabaseProvider(app)
        try {
            DefaultDownloadIndex(db, "").putDownload(
                Download(
                    DownloadRequest.Builder("saved/kept", Uri.parse("http://192.168.1.20:7814/api1/fileopus/1"))
                        .setCustomCacheKey("saved/kept").build(),
                    Download.STATE_COMPLETED, 1, 1, 4,
                    Download.STOP_REASON_NONE, Download.FAILURE_REASON_NONE,
                ),
            )
        } finally {
            db.close()
        }
        // A regular file where the downloads cache folder belongs makes SimpleCache initialization fail.
        val blocker = File(app.filesDir, "downloads").apply { writeText("blocked") }
        val executor = Executors.newSingleThreadExecutor()
        try {
            val failure = assertThrows(java.util.concurrent.ExecutionException::class.java) {
                executor.submit<OfflineStore.PreparedStorage> { prepareLegacyStorage(app) }.get(10, TimeUnit.SECONDS)
            }
            assertTrue(failure.cause is IOException)
            assertTrue(blocker.isFile)
            assertArrayEquals(byteArrayOf(4, 5), cover.readBytes())
            assertEquals("kept", lyrics.readText())
            val verifyDb = StandaloneDatabaseProvider(app)
            try {
                assertNotNull(DefaultDownloadIndex(verifyDb, "").getDownload("saved/kept"))
            } finally {
                verifyDb.close()
            }
        } finally {
            executor.shutdownNow()
        }
    }

    private fun writeCache(cache: SimpleCache, key: String) {
        val hole = requireNotNull(cache.startReadWrite(key, 0, audioBytes.size.toLong()))
        try {
            val file = cache.startFile(key, 0, audioBytes.size.toLong())
            file.writeBytes(audioBytes)
            cache.commitFile(file, audioBytes.size.toLong())
        } finally {
            cache.releaseHoleSpan(hole)
        }
        cache.applyContentMetadataMutations(
            key,
            ContentMetadataMutations.setContentLength(ContentMetadataMutations(), audioBytes.size.toLong()),
        )
    }

    private fun closePrepared(ready: OfflineStore.PreparedStorage) {
        ready.card?.cache?.release()
        ready.phone.cache.release()
        ready.database.close()
    }
}
