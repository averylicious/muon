@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import android.os.Looper
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.scheduler.Requirements
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import org.junit.After
import org.junit.Assert.*
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.LooperMode
import org.robolectric.annotation.SQLiteMode
import org.robolectric.shadows.ShadowSystemClock

/** The app's own storage, download manager and HTTP client against a server that answers as Tauon does. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
@LooperMode(LooperMode.Mode.PAUSED)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class SavingFromTauonTest {
    private val app get() = RuntimeEnvironment.getApplication()
    private val storeField = OfflineStore::class.java.getDeclaredField("store").apply { isAccessible = true }
    private var previous: Any? = null
    private lateinit var ready: OfflineStore.PreparedStorage
    private lateinit var store: OfflineStore.Store
    private val tauon = FakeTauon()
    private val endpoint = ServerEndpoint.parse("127.0.0.1:${tauon.port}")

    @Before fun open() {
        DownloadService.clearDownloadManagerHelpers()
        val worker = Executors.newSingleThreadExecutor()
        ready = worker.submit<OfflineStore.PreparedStorage> { prepareLegacyStorage(app) }.get(20, TimeUnit.SECONDS)
        worker.shutdown()
        store = bindPreparedStorage(ready)
        store.phone.manager.requirements = Requirements(0)
        store.phone.manager.resumeDownloads() // MuonDownloadService does this when it starts.
        previous = storeField.get(null)
        storeField.set(null, store)
        OfflineStore.phoneOnlyView = false
        until("storage") { store.bootstrapPending == 0 && store.phone.manager.isInitialized && store.playedClaims.known }
    }

    @After fun close() {
        storeField.set(null, previous)
        store.phone.manager.release()
        store.phone.cache.release()
        ready.database.close()
        DownloadService.clearDownloadManagerHelpers()
        tauon.close()
    }

    @Test fun aSongCutOffWhenTauonClosesCanBeSavedAgain() {
        tauon.closesAt = 60_000
        OfflineStore.add(app, endpoint, listOf(track(1)))
        until("failed save") { rows().any { it.state == Download.STATE_FAILED } }
        val failed = OfflineStore.savedEntries(app).single()
        assertFalse(failed.complete)
        assertTrue(failed.canRetry)

        tauon.closesAt = null; tauon.down = false
        OfflineStore.retry(app, endpoint, listOf(failed.ref to track(1)))
        until("saved song") { rows().map { it.state } == listOf(Download.STATE_COMPLETED) }
        assertEquals(tauon.song.size.toLong(), OfflineStore.savedEntries(app).single { it.complete }.bytes)
    }

    @Test fun aPlayedSongCutOffIsNotKept() {
        tauon.closesAt = 60_000
        OfflineStore.copyPlayed(app, downloadId(endpoint.origin, 1), encodeSong(track(1)))
        until("cut song") { tauon.down }
        until("copy given up on") { store.phone.cache.keys.isEmpty() }

        tauon.closesAt = null; tauon.down = false
        OfflineStore.copyPlayed(app, downloadId(endpoint.origin, 1), encodeSong(track(1)))
        until("played copy") { OfflineStore.savedEntries(app).any { it.complete } }
    }

    @Test fun coversAndLyricsArriveWithSongsSavedThroughAShortDropout() {
        tauon.down = true
        OfflineStore.add(app, endpoint, (1L..3L).map(::track))
        until("tries during the dropout") { tauon.refused.count { "fileopus" in it } >= 2 }
        tauon.down = false
        until("songs with covers and lyrics") {
            val saved = OfflineStore.savedEntries(app)
            saved.count { it.complete && it.ownCover && OfflineStore.hasSavedLyrics(it.ref.handle) } == 3
        }
    }

    private fun track(id: Long) = TauonTrack(id, "Song $id", "Artist", "Album", 200_000L, playable = true, hasLyrics = true)

    private fun rows(): List<Download> = ArrayList<Download>().also { found ->
        store.phone.manager.downloadIndex.getDownloads().use { while (it.moveToNext()) found += it.download }
    }

    private fun until(what: String, done: () -> Boolean) {
        val end = System.nanoTime() + TimeUnit.SECONDS.toNanos(40)
        while (System.nanoTime() < end) {
            shadowOf(Looper.getMainLooper()).idle()
            if (done()) return
            Thread.sleep(20)
            // Keeps Robolectric's clock with the real one, which the manager's own thread waits on.
            ShadowSystemClock.advanceBy(20, TimeUnit.MILLISECONDS)
        }
        fail("No $what; rows=${rows().map { it.state }}, asked=${tauon.asked}, refused=${tauon.refused}")
    }

    /** Tauon's answers are HTTP/1.0 without a length: the song ends when the connection does. */
    private class FakeTauon : AutoCloseable {
        val song = oggSong(200_000)
        /** Closes in the middle of a song, after this many bytes. */
        @Volatile var closesAt: Int? = null
        @Volatile var down = false
        val asked = CopyOnWriteArrayList<String>()
        val refused = CopyOnWriteArrayList<String>()
        private val listener = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
        val port get() = listener.localPort

        init {
            thread(isDaemon = true) {
                while (!listener.isClosed) runCatching {
                    val client = listener.accept()
                    thread(isDaemon = true) { runCatching { serve(client) } }
                }
            }
        }

        private fun serve(socket: Socket) = socket.use { client ->
            val reader = client.getInputStream().bufferedReader(Charsets.US_ASCII)
            val path = reader.readLine().orEmpty().split(' ').getOrElse(1) { "" }
            while (!reader.readLine().isNullOrEmpty()) { }
            if (down) { refused += path; return@use }
            asked += path
            val cut = closesAt?.takeIf { "fileopus" in path }
            if (cut != null) down = true
            val body = when {
                "/pic/" in path -> ByteArray(500) { 7 }
                "/lyrics/" in path -> """{"lyrics_text":"la la"}""".toByteArray()
                else -> song.copyOf(cut ?: song.size)
            }
            client.getOutputStream().apply {
                write("HTTP/1.0 200 OK\r\nConnection: close\r\n\r\n".toByteArray())
                write(body); flush()
            }
        }

        override fun close() = listener.close()
    }
}
