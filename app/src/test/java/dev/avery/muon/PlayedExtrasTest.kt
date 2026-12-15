@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package dev.avery.muon

import android.net.Uri
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import java.util.ArrayDeque
import java.util.concurrent.Executor
import okhttp3.Call
import okhttp3.Request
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
@Config(sdk = [34], manifest = Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class PlayedExtrasTest {
    @get:Rule val folders = TemporaryFolder()
    private val db by lazy { StandaloneDatabaseProvider(RuntimeEnvironment.getApplication()) }
    private val caches = mutableListOf<SimpleCache>()
    private val track = TauonTrack(42, "Song", "Artist", "Album", 1000, true, true)
    private val cover = "http://192.168.1.10:7814/api1/pic/medium/42"
    private val from = "http://192.168.1.10:7814/42"
    private val a = playedKey("saved/2f1c3a8e-0f4e-4b8e-9b0e-6c1d2e3f4a5b")
    private val b = playedKey("saved/7d9e0a1b-2c3d-4e5f-8a6b-7c8d9e0f1a2b")

    // Runs nothing until drained, so a test sees what happens on the caller and what waits.
    private class Later : Executor {
        val queue = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { queue.addLast(command) }
        fun drain() { while (queue.isNotEmpty()) queue.removeFirst().run() }
    }

    private val noNetwork = object : Call.Factory {
        override fun newCall(request: Request): Call = throw AssertionError("No network expected")
    }
    private val artDir by lazy { folders.newFolder("played-art") }
    private val lyricsDir by lazy { folders.newFolder("played-lyrics") }

    private fun extras(worker: Executor, tauon: (ServerEndpoint, Long) -> String = { _, _ -> throw AssertionError("No lyrics expected") },
        cached: (String, String) -> ByteArray? = { _, _ -> null }) =
        PlayedExtras(DownloadArt(artDir, noNetwork, salt = PLAYED_ENTRY_SALT), SavedLyrics(lyricsDir, PLAYED_ENTRY_SALT, tauon),
            worker, cached)

    private fun cache(evictor: CacheEvictor = NoOpCacheEvictor()) =
        SimpleCache(folders.newFolder(), evictor, db).also { caches += it; it.checkInitialization() }

    private fun put(cache: Cache, key: String, bytes: Int) {
        cache.applyContentMetadataMutations(key, ContentMetadataMutations.setContentLength(
            ContentMetadataMutations().set(SONG_METADATA, encodeSong(track)), bytes.toLong()))
        val span = requireNotNull(cache.startReadWrite(key, 0, bytes.toLong()))
        try { val file = cache.startFile(key, 0, bytes.toLong()); file.writeBytes(ByteArray(bytes)); cache.commitFile(file, bytes.toLong()) }
        finally { cache.releaseHoleSpan(span) }
    }

    @After fun close() { try { caches.asReversed().forEach { it.release() } } finally { db.close() } }

    @Test fun aCachedCoverIsReusedAndLyricsAreAskedOnlyWhenTauonHasSome() {
        val asked = ArrayList<Long>()
        val identities = ArrayList<String>()
        val extras = extras(Executor { it.run() }, { _, id -> asked += id; "Words" }) { url, identity ->
            assertEquals(cover, url); identities += identity; byteArrayOf(1, 2, 3)
        }
        val reported = ArrayList<Long>()
        extras.report = { reported += it }
        val cache = cache()
        extras.cache = cache
        put(cache, a, 3)
        extras.queue(a, cover, null)
        assertArrayEquals(byteArrayOf(1, 2, 3), extras.art.forEntry(a))
        assertEquals(listOf(artworkIdentity(track)), identities)
        assertTrue("No lyrics when Tauon has none", asked.isEmpty())
        assertNull(extras.lyrics.read(a))
        extras.queue(a, cover, from)
        assertEquals(listOf(42L), asked)
        assertEquals("Words", extras.lyrics.read(a))
        assertEquals(3L + "Words".length, extras.total())
        assertEquals(3L + "Words".length, reported.last())
    }

    @Test fun nothingIsFetchedForACopyThatIsNotHeld() {
        val extras = extras(Executor { it.run() }) { _, _ -> throw AssertionError("Not asked") }
        extras.cache = cache()
        extras.queue(a, cover, from)
        assertFalse(extras.art.hasEntry(a))
        assertFalse(extras.lyrics.has(a))
        assertEquals(0L, extras.total())
    }

    @Test fun sideBytesCountTowardsTheLimitAndEvictionDeletesFilesOnlyOffTheCacheLock() {
        val worker = Later()
        val extras = extras(worker)
        // 3 bytes of audio, 4 of cover and 5 of lyrics: 12, within 14 until another 3-byte song comes.
        extras.art.keepEntry(a, byteArrayOf(1, 2, 3, 4))
        extras.lyrics.write(a, "Words")
        val evictor = PlayedSongEvictor(14, side = extras) {}
        val cache = cache(evictor)
        put(cache, a, 3)
        extras.sweep(listOf(a))
        extras.cache = cache
        assertEquals(9L, extras.total())
        put(cache, b, 3)
        assertFalse("The oldest song went to make room", a in cache.keys)
        assertTrue(b in cache.keys)
        assertEquals("Its bytes stop counting at once", 0L, extras.total())
        assertTrue("No file is deleted under the cache's lock", extras.art.hasEntry(a) && extras.lyrics.has(a))
        worker.drain()
        assertFalse(extras.art.hasEntry(a))
        assertFalse(extras.lyrics.has(a))
    }

    @Test fun clearAndUserRemovalForgetTheirFilesToo() {
        val worker = Later()
        val extras = extras(worker)
        val evictor = PlayedSongEvictor(DEFAULT_CACHE_LIMIT, side = extras) {}
        val cache = cache(evictor)
        extras.cache = cache
        for (key in listOf(a, b)) { put(cache, key, 3); extras.art.keepEntry(key, byteArrayOf(7)); extras.lyrics.write(key, "x") }
        extras.sweep(listOf(a, b))
        assertEquals(4L, extras.total())
        assertEquals(OfflineStore.SavedRemoval.Sent, OfflineStore.removePlayedCopy(a, cache) { true })
        extras.forget(a)
        worker.drain()
        assertFalse(extras.art.hasEntry(a)); assertFalse(extras.lyrics.has(a))
        assertTrue(extras.art.hasEntry(b))
        evictor.clear()
        assertEquals(0L, extras.total())
        worker.drain()
        assertFalse(extras.art.hasEntry(b)); assertFalse(extras.lyrics.has(b))
    }

    @Test fun startupSweepDeletesFilesNoPlayedCopyOwns() {
        val extras = extras(Executor { it.run() })
        extras.art.keepEntry(a, byteArrayOf(1, 2))
        extras.art.keepEntry(b, byteArrayOf(3))
        extras.lyrics.write(b, "Orphan")
        extras.sweep(listOf(a))
        assertTrue(extras.art.hasEntry(a))
        assertFalse(extras.art.hasEntry(b))
        assertFalse(extras.lyrics.has(b))
        assertEquals(2L, extras.total())
        assertEquals(listOf(savedEntryName(PLAYED_ENTRY_SALT, a)), artDir.list()!!.toList())
        assertEquals(0, lyricsDir.list()!!.size)
    }

    @Test fun playedCoverAddressesRoundTripAndRefuseAnythingElse() {
        assertEquals(a, playedArtRequest(playedArtUrl(a)))
        assertTrue(isSavedCoverUrl(playedArtUrl(a)))
        assertTrue(isSavedCoverUrl(savedArtUrl("saved/x")))
        assertFalse(isSavedCoverUrl(cover))
        assertNull("A download's cover address is not a played one", playedArtRequest(savedArtUrl(a)))
        assertNull("Only played-copy keys", playedArtRequest(playedArtUrl("saved/x")))
        assertNull(playedArtRequest("$PLAYED_ART_SCHEME:***"))
        assertNull(playedArtRequest(playedArtUrl(a) + "="))
        assertNull(savedArtRequest(playedArtUrl(a)))
    }

    @Test fun aPlayedCopyWithItsOwnCoverCarriesItsAddressAndCleanCredits() {
        val ref = requireNotNull(SavedRef.played(a))
        val song = TauonTrack(42, "Song", "Ana; Bo", "Album", 1000, true, false, albumArtist = "Ana")
        val withCover = SavedEntry(ref, song, "http://192.168.1.10:7814", null, SavedCoverage.Full, 3, ownCover = true)
        val item = withCover.mediaItem()
        assertEquals(Uri.parse(playedArtUrl(a)), item.mediaMetadata.artworkUri)
        assertEquals(playedArtUrl(a), withCover.coverUrl())
        assertEquals(displayCredits("Ana; Bo"), item.mediaMetadata.artist.toString())
        assertEquals(SavedSource.Played.token, item.mediaMetadata.extras?.getString(SAVED_SOURCE_EXTRA))
        val without = withCover.copy(ownCover = false)
        assertNull(without.mediaItem().mediaMetadata.artworkUri)
        assertNull(without.coverUrl())
        val download = requireNotNull(SavedRef.download(SavedShelf.Phone, "saved/x", "saved/x"))
        assertEquals(savedArtUrl("saved/x"), withCover.copy(ref = download).coverUrl())
    }

    @Test fun inventoryAsksForAPlayedCopysCoverByItsKey() {
        val cache = cache()
        put(cache, a, 3)
        val asked = ArrayList<String>()
        val entry = savedInventory(SavedShelf.Phone, emptyList(), cache, PlayedClaims.none()) { asked += it; true }.single()
        assertEquals(listOf(a), asked)
        assertTrue(entry.ownCover)
        assertEquals(playedArtUrl(a), entry.coverUrl())
    }

    @Test fun aKeptCoverStaysWithinTheCap() {
        val extras = extras(Executor { it.run() })
        extras.art.keepEntry(a, ByteArray(SAVED_COVER_BYTES.toInt() + 1))
        assertFalse(extras.art.hasEntry(a))
        extras.art.keepEntry(a, ByteArray(0))
        assertFalse(extras.art.hasEntry(a))
        assertEquals("No temporary is left behind", 0, artDir.list()?.size ?: 0)
    }
}
