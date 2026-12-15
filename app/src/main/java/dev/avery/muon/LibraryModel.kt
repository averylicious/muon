package dev.avery.muon

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class LibraryModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("connection", 0)
    var address by mutableStateOf(prefs.getString("origin", "").orEmpty())
    var endpoint by mutableStateOf<ServerEndpoint?>(null); private set
    var playlists by mutableStateOf<List<TauonPlaylist>>(emptyList()); private set
    var tracksByPlaylist by mutableStateOf<Map<String, List<TauonTrack>>>(emptyMap()); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var progress by mutableStateOf(""); private set
    /** The library is only the saved copies. */
    var offline by mutableStateOf(false); private set
    /** For the last live queue started from the UI; held here to survive rotation. */
    internal var activeQueueOrigin by mutableStateOf<LiveQueueOrigin?>(null)
    /** Every copy on this device, kept current while the app runs. */
    internal val savedLibrary = SavedLibrary(viewModelScope, ready = { OfflineStore.await(app) }) { checkpoint ->
        OfflineStore.savedEntries(app, checkpoint)
    }

    init {
        savedLibrary.refresh()
        // A copy finishing or being removed, or a played copy coming or going. The played cache reports every
        // span written during playback; SavedLibrary lets those settle before reading again.
        viewModelScope.launch {
            snapshotFlow { Triple(DownloadMarks.revision, DownloadMarks.bytes, PlayedCacheState.used) }
                .drop(1).collect { savedLibrary.refresh(quiet = true) }
        }
    }

    fun refreshSaved() { savedLibrary.refresh() }

    private val loads = LibraryLoads(viewModelScope) { busy = it }
    val allTracks: List<TauonTrack> get() = libraryTracks(tracksByPlaylist,
        playlists.asSequence().map { it.id }.asIterable())
    init { if (address.isNotBlank()) connect() }
    fun connect() {
        if (busy) return
        loads.start {
            error = null
            try {
                val e = ServerEndpoint.parse(address)
                // Without access a connection would only time out; see [ACCESS_LOCAL_NETWORK].
                val allowed = localNetworkGranted(getApplication<Application>())
                LocalNetworkState.granted = allowed
                if (!allowed) throw LocalNetworkDenied()
                val api = TauonApi(e)
                progress = "Connecting to Tauon…"; api.connect()
                ensureCurrent()
                val lists = api.playlists()
                ensureCurrent()
                val loaded = HashMap<String, List<TauonTrack>>()
                var firstFailure: Exception? = null
                lists.forEachIndexed { i, list ->
                    ensureCurrent()
                    progress = "Loading playlists ${i + 1} / ${lists.size}"
                    // A failed playlist does not discard the others.
                    val songs = try { api.tracks(list.id) }
                    catch (failure: CancellationException) { throw failure }
                    catch (failure: Exception) { if (firstFailure == null) firstFailure = failure; null }
                    if (songs != null) loaded[list.id] = songs
                }
                ensureCurrent()
                // Playlist IDs mean nothing on another server.
                val previous = tracksByPlaylist.takeIf { endpoint?.origin == e.origin && !offline }
                val load = combineLoad(lists, loaded, previous)
                // Nothing to show counts as a failed connection.
                if (lists.isNotEmpty() && load.tracks.isEmpty()) throw firstFailure ?: IllegalStateException("No playlists loaded")
                endpoint = e; playlists = load.playlists; tracksByPlaylist = load.tracks; offline = false; OfflineStore.phoneOnlyView = false
                address = e.origin; prefs.edit().putString("origin", e.origin).apply()
                if (load.failed > 0) error = partialLoadMessage(load.failed, lists.size)
                progress = "Connected · ${allTracks.size} tracks"
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                ensureCurrent()
                // With no live library to keep showing, the saved copies replace the connect screen.
                val server = if (endpoint == null || offline) runCatching { ServerEndpoint.parse(address) }.getOrNull() else null
                val kept = server?.let { savedLibrary.load() as? SavedLibraryState.Ready }
                ensureCurrent()
                if (server != null && kept != null && kept.completeCount > 0) {
                    showOffline(server, kept)
                    if (e is LocalNetworkDenied) error = "Muon needs your permission to reach Tauon. Your saved copies still play."
                    else if (e is LibraryResourceLimit) error = friendlyError(e) + " Your saved copies still play."
                }
                else {
                    error = friendlyError(e)
                    progress = if (endpoint != null) "Showing last loaded library" else "Not connected"
                }
            }
        }
    }
    /**
     * No live song is listed: none could be streamed, and a copy kept under a track number is not shown
     * as that song. Each copy is its own entry.
     */
    private fun showOffline(server: ServerEndpoint?, saved: SavedLibraryState.Ready) {
        endpoint = server; playlists = emptyList(); tracksByPlaylist = emptyMap(); offline = true
        OfflineStore.phoneOnlyView = true
        error = OFFLINE_NOTE
        val count = saved.items.size
        progress = "Offline · $count saved ${if (count == 1) "copy" else "copies"}"
    }

    /**
     * For the Connect screen: after Disconnect there is no saved address to fail over from. Remembers
     * the saved copies' server, so Retry reconnects to it.
     */
    fun listenOffline() {
        if (busy) return
        loads.start {
            try {
                val entries = when (val saved = savedLibrary.load()) {
                    is SavedLibraryState.Ready -> saved
                    is SavedLibraryState.Failed -> { ensureCurrent(); error = saved.message; return@start }
                    SavedLibraryState.Loading -> return@start
                }
                if (entries.completeCount == 0) return@start
                val origin = withContext(Dispatchers.Default) { preferredSavedOrigin(entries.items) }
                ensureCurrent()
                // A copy with no known origin still opens: no server is needed to play it.
                val server = origin?.let { runCatching { ServerEndpoint.parse(it) }.getOrNull() }
                if (server != null) { address = server.origin; prefs.edit().putString("origin", server.origin).apply() }
                showOffline(server, entries)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { ensureCurrent(); error = friendlyError(e) }
        }
    }

    /** Keeps the last published library and address. */
    internal fun cancelLoad() {
        if (!busy) return
        loads.cancel()
        error = null
        progress = if (endpoint != null) "Showing last loaded library" else "Loading cancelled"
    }

    fun disconnect() {
        loads.cancel(); endpoint = null; playlists = emptyList(); tracksByPlaylist = emptyMap(); offline = false
        activeQueueOrigin = null
        OfflineStore.phoneOnlyView = false
        prefs.edit().clear().apply(); address = ""; error = null; progress = ""
    }
}
internal const val OFFLINE_NOTE = "Tauon isn't reachable. Your saved copies still play."

internal class LocalNetworkDenied : Exception("Muon needs your permission to reach Tauon on your local network.")

/** Parser diagnostics may contain the entire response; they are not UI copy. */
private const val INVALID_TAUON_DATA = "Tauon returned unreadable data. Check its library and retry."
private const val CONNECTION_FAILURE = "Connection failed. Check your LAN connection and retry."
internal const val UNREADABLE_AUDIO_FILE = "This song's file couldn't be read."
private const val MAX_CONNECTION_ERROR_LENGTH = 512

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun friendlyError(e: Throwable): String = when (e) {
    is java.io.InterruptedIOException -> "Tauon did not respond. Check the server, LAN firewall and VPN LAN access, then retry."
    is java.net.ConnectException -> "Cannot reach Tauon. Enable remote control, restart Tauon, and check the address."
    is java.net.UnknownHostException -> "Server address could not be resolved."
    is org.json.JSONException -> INVALID_TAUON_DATA
    is androidx.media3.common.ParserException,
    is androidx.media3.exoplayer.upstream.Loader.UnexpectedLoaderException -> UNREADABLE_AUDIO_FILE
    // Short messages only: a longer one may echo the response.
    else -> e.message?.takeIf { it.length <= MAX_CONNECTION_ERROR_LENGTH && it.isNotBlank() }
        ?: CONNECTION_FAILURE
}
