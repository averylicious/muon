package dev.avery.muon

import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], manifest = Config.NONE)
class LibraryApiScaleTest {
    @Test fun publicTracksApiKeepsEveryRecordBeyondTheRetiredEntryLimit() {
        val wide = "{\"tracks\":[" + (0..50_000).joinToString(",") { "{\"id\":$it,\"title\":\"Song $it\"}" } + "]}"
        serve("/api1/tracklist/1", listOf(wide)) { api ->
            val tracks = runBlocking { api.tracks("1") }
            assertEquals((0L..50_000L).toList(), tracks.map { it.id })
            assertEquals("Song 50000", tracks.last().title)
        }
    }

    @Test fun publicPlaylistsApiKeepsEveryPlaylistInServerOrderBeyondTheRetiredCountLimit() {
        val ids = 2_048 downTo 0
        val wide = "{\"playlists\":[" + ids.joinToString(",") { "{\"id\":\"$it\",\"name\":\"List $it\",\"count\":0}" } + "]}"
        serve("/api1/playlists", listOf(wide)) { api ->
            assertEquals(ids.map { TauonPlaylist("$it", "List $it", 0) }, runBlocking { api.playlists() })
        }
    }

    private fun serve(path: String, replies: List<String>, check: (TauonApi) -> Unit) {
        val socket = ServerSocket(0, 1, InetAddress.getByName("127.0.0.1"))
        socket.soTimeout = 5_000
        val executor = Executors.newSingleThreadExecutor()
        val task = executor.submit {
            for (json in replies) socket.accept().use { client ->
                client.soTimeout = 5_000
                val input = client.getInputStream().bufferedReader(Charsets.UTF_8)
                assertEquals("GET $path HTTP/1.1", input.readLine())
                while (!input.readLine().isNullOrEmpty()) { }
                val body = json.toByteArray(Charsets.UTF_8)
                client.getOutputStream().apply {
                    write(("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                    write(body); flush()
                }
            }
        }
        try {
            val api = TauonApi(ServerEndpoint.parse("http://127.0.0.1:${socket.localPort}"))
            check(api)
            task.get(5, TimeUnit.SECONDS)
        } finally { socket.close(); executor.shutdownNow(); executor.awaitTermination(5, TimeUnit.SECONDS) }
    }
}
