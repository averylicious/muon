package dev.avery.muon

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.IOException
import java.util.concurrent.TimeUnit

object Transport {
    val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .connectTimeout(5, TimeUnit.SECONDS).readTimeout(15, TimeUnit.SECONDS).build()
    // Whole-response bound for finite metadata and covers; audio and download streams use [client].
    internal val metadataClient = client.newBuilder().callTimeout(30, TimeUnit.SECONDS).build()
    // Short reachability probe matching [LanProbeRound] timeouts.
    internal val probeClient = client.newBuilder()
        .connectTimeout(700, TimeUnit.MILLISECONDS).readTimeout(1500, TimeUnit.MILLISECONDS)
        .callTimeout(2500, TimeUnit.MILLISECONDS).build()
}
data class TauonPlaylist(val id: String, val name: String, val count: Int)
data class TauonTrack(
    val id: Long, val title: String, val artist: String, val album: String,
    val durationMs: Long, val playable: Boolean, val hasLyrics: Boolean,
    val albumArtist: String = artist, val trackNumber: String = "",
)
/** Per-label display bound; includes the ID. */
internal const val PLAYLIST_LABEL_BYTES = 16 * 1024
internal class LibraryResourceLimit(message: String) : IOException(message)
internal fun requirePlaylistLabelBudget(id:String,name:String) {
    fun tooLarge():Nothing=throw LibraryResourceLimit(
        "A playlist name in Tauon is too long for Muon to load.")
    if(id.length.toLong()+name.length>PLAYLIST_LABEL_BYTES) tooLarge()
    if(id.toByteArray(Charsets.UTF_8).size.toLong()+name.toByteArray(Charsets.UTF_8).size>PLAYLIST_LABEL_BYTES) tooLarge()
}

class TauonApi(val endpoint: ServerEndpoint) {
    private suspend fun text(path: String, maximumBytes:Int=16*1024*1024,
        client: OkHttpClient = Transport.metadataClient): String = withContext(Dispatchers.IO) {
        val bytes = client.newCall(Request.Builder().url(endpoint.url(path)).build()).readCancellable { response ->
            if (!response.isSuccessful) throw IOException("Tauon returned an error (HTTP ${response.code}).")
            val body = response.body ?: throw IOException("Tauon sent an empty response.")
            val output = java.io.ByteArrayOutputStream()
            val buffer = ByteArray(8192)
            val stream = body.byteStream()
            while (true) {
                val count = stream.read(buffer)
                if (count == -1) break
                if (output.size() + count > maximumBytes) {
                    if(maximumBytes==LYRICS_RESPONSE_BYTES) throw LyricsResourceLimit()
                    throw IOException("Tauon's response is too large for Muon to load.")
                }
                output.write(buffer, 0, count)
            }
            output.toByteArray()
        }
        bytes.toString(Charsets.UTF_8)
    }
    private suspend fun json(path:String,maximumBytes:Int=16*1024*1024,
        client: OkHttpClient = Transport.metadataClient):JSONObject = withContext(Dispatchers.IO) {
        JSONObject(text(path,maximumBytes,client))
    }
    suspend fun connect(client: OkHttpClient = Transport.metadataClient) {
        require(json("/api1/version", client = client).getInt("version") == 1) { "This version of Tauon isn't supported. Update Tauon and try again." }
    }
    suspend fun playlists(): List<TauonPlaylist> = withContext(Dispatchers.IO) {
        val a = json("/api1/playlists").getJSONArray("playlists")
        val ids = HashSet<String>()
        List(a.length()) { i -> a.getJSONObject(i).let {
            val id = it.getString("id")
            val name = it.getString("name")
            requirePlaylistLabelBudget(id,name)
            require(id.matches(Regex("[0-9]+"))) { "Tauon sent an invalid playlist ID." }
            require(ids.add(id)) { "Tauon sent duplicate playlist IDs. Restart Tauon and try again." }
            TauonPlaylist(id, name, it.getInt("count"))
        } }
    }
    suspend fun tracks(playlistId: String): List<TauonTrack> = withContext(Dispatchers.IO) {
        require(playlistId.matches(Regex("[0-9]+")))
        val job=currentCoroutineContext()
        parseTauonTracklist(text("/api1/tracklist/$playlistId"),checkpoint={job.ensureActive()})
    }

    suspend fun lyrics(trackId: Long): String {
        require(trackId >= 0)
        val text = json("/api1/lyrics/$trackId",LYRICS_RESPONSE_BYTES).opt("lyrics_text")
        if (text == null || text === JSONObject.NULL) return ""
        require(text is String) { "Tauon sent unreadable lyrics. Check the lyrics in Tauon and try again." }
        return requireLyricsBudget(text)
    }
}
