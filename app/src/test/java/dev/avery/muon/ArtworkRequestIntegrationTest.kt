package dev.avery.muon

import java.io.Closeable
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config

/** The real fetch/decode route, not a substitute identity or HTTP implementation. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class ArtworkRequestIntegrationTest {
    private val context get() = RuntimeEnvironment.getApplication()
    private val disk get() = ArtworkStore.disk(context)

    @After fun clearArtwork() {
        ArtworkIdentities.publish(emptyMap())
        forgetArtwork(disk)
    }

    @Test fun aNulInDifferentTagFieldsCannotPublishAnOldCoverForTheReplacement() = runBlocking(Dispatchers.IO) {
        forgetArtwork(disk)
        HeldArtworkServer(png()).use { server ->
            val track = TauonTrack(1, "a\u0000b", "c", "d", 0, true, false)
            ArtworkIdentities.publish(artworkIdentities(server.endpoint, listOf(track)))
            val old = ArtworkIdentities.request(server.url)
            val pending = async { artworkBitmap(context, old) }
            try {
                assertTrue("first body did not start", server.firstBody.await(8, TimeUnit.SECONDS))
                val changed = track.copy(title = "a", artist = "b\u0000c")
                ArtworkIdentities.publish(artworkIdentities(server.endpoint, listOf(changed)))
                server.release.countDown()
                assertNull(withTimeout(8_000) { pending.await() })
                assertNull(disk.read("${server.url}#128", requireNotNull(old.identity)))
                assertNull(knownCoverSeed(old))
                val replacement = ArtworkIdentities.request(server.url)
                val bitmap = withTimeout(8_000) { artworkBitmap(context, replacement) }
                assertNotNull(bitmap)
                assertEquals(bitmapSeed(bitmap!!), knownCoverSeed(replacement))
                assertNotNull(disk.read("${server.url}#128", requireNotNull(replacement.identity)))
                assertSame(bitmap, artworkBitmap(context, replacement))
                assertEquals(2, server.requests.get())
                forgetArtwork(disk)
                assertNull(knownCoverSeed(replacement))
            } finally { server.release.countDown(); pending.cancelAndJoin() }
        }
    }

    @Test fun cancellingActualArtworkBodyPublishesNeitherMemoryNorDisk() = runBlocking(Dispatchers.IO) {
        forgetArtwork(disk)
        HeldArtworkServer(png()).use { server ->
            ArtworkIdentities.publish(mapOf(server.url to "current"))
            val request = ArtworkIdentities.request(server.url)
            val pending = async { artworkBitmap(context, request) }
            try {
                assertTrue("first body did not start", server.firstBody.await(8, TimeUnit.SECONDS))
                withTimeout(8_000) { pending.cancelAndJoin() }
                assertNull(disk.read("${server.url}#128", "current"))
                server.release.countDown()
                assertNotNull(withTimeout(8_000) { artworkBitmap(context, request) })
                assertEquals("cancelled load must not seed the memory cache", 2, server.requests.get())
            } finally { server.release.countDown(); pending.cancelAndJoin() }
        }
    }

    @Test fun concurrentActualLoadsWaitBeforeHttpAndCancelledWaiterCannotConsumeTheNextPermit() = runBlocking(Dispatchers.IO) {
        forgetArtwork(disk)
        HeldArtworkServer(png()).use { first -> serverOnAnotherLock(first).use { second ->
            serverOnAnotherLock(first, second).use { third ->
                val servers = listOf(first, second, third)
                ArtworkIdentities.publish(servers.associate { it.url to "current" })
                val one = async { artworkBitmap(context, ArtworkIdentities.request(first.url)) }
                val two = async { artworkBitmap(context, ArtworkIdentities.request(second.url)) }
                val entered = CompletableDeferred<Unit>()
                var waiting: kotlinx.coroutines.Deferred<android.graphics.Bitmap?>? = null
                try {
                    assertTrue(first.firstBody.await(8, TimeUnit.SECONDS))
                    assertTrue(second.firstBody.await(8, TimeUnit.SECONDS))
                    val queued = async {
                        entered.complete(Unit)
                        artworkBitmap(context, ArtworkIdentities.request(third.url))
                    }
                    waiting = queued
                    withTimeout(8_000) { entered.await() }
                    assertFalse("queued artwork began HTTP before an active load finished",
                        third.firstBody.await(250, TimeUnit.MILLISECONDS))
                    queued.cancelAndJoin()
                    first.release.countDown(); second.release.countDown()
                    assertNotNull(withTimeout(8_000) { one.await() })
                    assertNotNull(withTimeout(8_000) { two.await() })
                    assertEquals(0, third.requests.get())
                    third.release.countDown()
                    assertNotNull(withTimeout(8_000) { artworkBitmap(context, ArtworkIdentities.request(third.url)) })
                    assertEquals(1, third.requests.get())
                } finally {
                    servers.forEach { it.release.countDown() }
                    waiting?.cancelAndJoin(); one.cancelAndJoin(); two.cancelAndJoin()
                }
            }
        } }
    }

    @Test fun concurrentCallersForSameCoverShareOneHttpRequest() = runBlocking(Dispatchers.IO) {
        forgetArtwork(disk)
        HeldArtworkServer(png()).use { server ->
            ArtworkIdentities.publish(mapOf(server.url to "shared"))
            val request = ArtworkIdentities.request(server.url)
            val first = async { artworkBitmap(context, request) }
            val second = async { artworkBitmap(context, request) }
            val third = async { artworkBitmap(context, request) }
            try {
                assertTrue("first body did not start", server.firstBody.await(8, TimeUnit.SECONDS))
                server.release.countDown()
                val a = withTimeout(8_000) { first.await() }
                val b = withTimeout(8_000) { second.await() }
                val c = withTimeout(8_000) { third.await() }
                assertNotNull(a)
                assertSame(a, b)
                assertSame(a, c)
                assertEquals(1, server.requests.get())
                assertEquals(bitmapSeed(a!!), knownCoverSeed(request))
            } finally {
                server.release.countDown()
                first.cancelAndJoin(); second.cancelAndJoin(); third.cancelAndJoin()
            }
        }
    }

    @Test fun cancellingOneCallerDoesNotCancelTheOtherCallerForSameCover() = runBlocking(Dispatchers.IO) {
        forgetArtwork(disk)
        HeldArtworkServer(png()).use { server ->
            ArtworkIdentities.publish(mapOf(server.url to "shared-cancel"))
            val request = ArtworkIdentities.request(server.url)
            val cancelled = async { artworkBitmap(context, request) }
            val surviving = async { artworkBitmap(context, request) }
            try {
                assertTrue("first body did not start", server.firstBody.await(8, TimeUnit.SECONDS))
                withTimeout(8_000) { cancelled.cancelAndJoin() }
                server.release.countDown()
                val bitmap = withTimeout(8_000) { surviving.await() }
                assertNotNull(bitmap)
                assertEquals(bitmapSeed(bitmap!!), knownCoverSeed(request))
                assertNotNull(disk.read("${server.url}#128", "shared-cancel"))
            } finally {
                server.release.countDown()
                cancelled.cancelAndJoin(); surviving.cancelAndJoin()
            }
        }
    }

    @Test fun sharedCallersNeverReceiveACoverAfterIdentityChanges() = runBlocking(Dispatchers.IO) {
        forgetArtwork(disk)
        HeldArtworkServer(png()).use { server ->
            ArtworkIdentities.publish(mapOf(server.url to "old-song"))
            val old = ArtworkIdentities.request(server.url)
            val a = async { artworkBitmap(context, old) }
            val b = async { artworkBitmap(context, old) }
            try {
                assertTrue("first body did not start", server.firstBody.await(8, TimeUnit.SECONDS))
                ArtworkIdentities.publish(mapOf(server.url to "new-song"))
                server.release.countDown()
                assertNull(withTimeout(8_000) { a.await() })
                assertNull(withTimeout(8_000) { b.await() })
                assertEquals(1, server.requests.get())
                assertNull(disk.read("${server.url}#128", "old-song"))
                assertNull(knownCoverSeed(old))

                val replacement = ArtworkIdentities.request(server.url)
                val bitmap = withTimeout(8_000) { artworkBitmap(context, replacement) }
                assertNotNull(bitmap)
                assertEquals(2, server.requests.get())
            } finally {
                server.release.countDown()
                a.cancelAndJoin(); b.cancelAndJoin()
            }
        }
    }

    @Test fun bitmapSeedMatchesFullGridSample() {
        for ((w, h) in listOf(32 to 32, 128 to 128, 197 to 143)) {
            val bitmap = android.graphics.Bitmap.createBitmap(w, h, android.graphics.Bitmap.Config.ARGB_8888)
            val pixels = IntArray(w * h) { i ->
                val x = i % w
                val y = i / w
                if (x < w / 3) hsl((y * 360f / h).mod(360f), 0.85f, 0.5f) else 0xFF707070.toInt()
            }
            bitmap.setPixels(pixels, 0, w, 0, 0, w, h)
            val step = maxOf(1, minOf(w, h) / 48)
            val sample = (0 until h step step).flatMap { y -> (0 until w step step).map { x -> pixels[y * w + x] } }
            assertEquals("$w x $h", coverSeed(sample.toIntArray()), bitmapSeed(bitmap))
        }
    }

    @Test fun scaleForSeedNormalizesLargerBitmapsTo128PxShorterSide() {
        val small = android.graphics.Bitmap.createBitmap(128, 128, android.graphics.Bitmap.Config.ARGB_8888)
        assertSame(small, scaleForSeed(small))

        val wide = android.graphics.Bitmap.createBitmap(512, 384, android.graphics.Bitmap.Config.ARGB_8888)
        val scaled = scaleForSeed(wide)
        assertNotSame(wide, scaled)
        assertEquals(128, minOf(scaled.width, scaled.height))
        assertEquals(171, maxOf(scaled.width, scaled.height))
        scaled.recycle()

        // Same cover at 512 px and 128 px yields the same hue and saturation via rememberCoverSeed.
        val large = android.graphics.Bitmap.createBitmap(512, 512, android.graphics.Bitmap.Config.ARGB_8888)
        val vivid = hsl(215f, 0.72f, 0.5f)
        val grey = 0xFF808080.toInt()
        large.setPixels(IntArray(512 * 512) { i -> if (i % 512 < 256) vivid else grey }, 0, 512, 0, 0, 512, 512)
        val ref128 = android.graphics.Bitmap.createScaledBitmap(large, 128, 128, true)
        ArtworkIdentities.publish(mapOf("http://a/512" to "v1", "http://a/128" to "v1"))
        val req512 = ArtworkIdentities.request("http://a/512")
        val req128 = ArtworkIdentities.request("http://a/128")
        rememberCoverSeed(req512, large)
        rememberCoverSeed(req128, ref128)
        val (h512, s512) = hueAndSaturation(requireNotNull(knownCoverSeed(req512)))
        val (h128, s128) = hueAndSaturation(requireNotNull(knownCoverSeed(req128)))
        assertEquals(h128, h512, 1f)
        assertEquals(s128, s512, 0.02f)
    }

    private fun png() = requireNotNull(javaClass.getResourceAsStream(
        "/fixtures/notification-art-64.png")).use { it.readBytes() }

    // Covers that share a lock load in turn, and a random port decides which lock a server's cover gets.
    private fun serverOnAnotherLock(vararg others: HeldArtworkServer): HeldArtworkServer {
        fun lock(server: HeldArtworkServer) = artworkLock(ArtworkRequest(server.url, "current").memoryKey(MINI_PLAYER_ARTWORK_SIZE))
        while (true) {
            val server = HeldArtworkServer(png())
            if (others.none { lock(it) === lock(server) }) return server
            server.close()
        }
    }

    /** Local fixture gates a partial body; close drains its only worker on both success and failure. */
    private class HeldArtworkServer(private val bytes: ByteArray) : Closeable {
        private val listener = ServerSocket(0, 2, InetAddress.getByName("127.0.0.1"))
        private val peer = AtomicReference<Socket?>()
        val endpoint = ServerEndpoint.parse("http://127.0.0.1:${listener.localPort}")
        val url = endpoint.url("/api1/pic/medium/1")
        val firstBody = CountDownLatch(1)
        val release = CountDownLatch(1)
        val requests = AtomicInteger()
        private val worker = thread(isDaemon = true, name = "muon-artwork-integration") {
            try {
                repeat(2) { index ->
                    listener.accept().use { socket ->
                        peer.set(socket)
                        socket.soTimeout = 8_000
                        val input = socket.getInputStream().bufferedReader()
                        while (!input.readLine().isNullOrEmpty()) { }
                        requests.incrementAndGet()
                        val output = socket.getOutputStream()
                        try {
                            val header = "HTTP/1.1 200 OK\r\nContent-Length: ${bytes.size}\r\nConnection: close\r\n\r\n".toByteArray()
                            output.write(header + bytes.copyOfRange(0, 1)); output.flush()
                            if (index == 0) {
                                firstBody.countDown()
                                check(release.await(10, TimeUnit.SECONDS)) { "fixture body was not released" }
                            }
                            output.write(bytes, 1, bytes.size - 1); output.flush()
                        } catch (_: IOException) { /* first request may be cancelled deliberately */ }
                    }
                }
            } catch (_: IOException) { /* listener closed after an assertion failure */ }
        }
        override fun close() {
            release.countDown()
            listener.close()
            peer.get()?.close()
            worker.join(10_000)
            check(!worker.isAlive) { "artwork fixture did not drain" }
        }
    }
}
