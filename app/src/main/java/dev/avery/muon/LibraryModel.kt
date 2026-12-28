package dev.avery.muon

import android.app.Application
import android.content.Context
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.UnknownHostException
import java.util.Locale

class LibraryModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("connection", 0)
    var address by mutableStateOf(prefs.getString("origin", "").orEmpty())
    var endpoint by mutableStateOf<ServerEndpoint?>(null); private set
    var playlists by mutableStateOf<List<TauonPlaylist>>(emptyList()); private set
    var tracksByPlaylist by mutableStateOf<Map<String, List<TauonTrack>>>(emptyMap()); private set
    var busy by mutableStateOf(false); private set
    var error by mutableStateOf<String?>(null); private set
    var progress by mutableStateOf(""); private set
    /** Playlists loaded so far, 0 to 1; null until the server has answered, and when nothing is loading. */
    var loadedShare by mutableStateOf<Float?>(null); private set
    /** The library is only the saved copies. */
    var offline by mutableStateOf(false); private set
    /** The saved server is being connected to at launch, or copies are being opened instead of it. */
    var reconnecting by mutableStateOf(false); private set
    /** The setup form was opened over a saved server, which [reconnect] goes back to. */
    var choosingServer by mutableStateOf(false); private set
    /** Offline only because this server didn't answer, so it is worth asking again ([returnToTauon]). */
    internal var awaitedServer by mutableStateOf<ServerEndpoint?>(null); private set
    /** For the last live queue started from the UI; held here to survive rotation. */
    internal var activeQueueOrigin by mutableStateOf<LiveQueueOrigin?>(null)
    /** Every copy on this device, kept current while the app runs. */
    internal val savedLibrary = SavedLibrary(viewModelScope, ready = { OfflineStore.await(app) }) { checkpoint ->
        OfflineStore.savedEntries(app, checkpoint)
    }

    fun refreshSaved() { savedLibrary.refresh() }

    private val loads = LibraryLoads(viewModelScope) {
        busy = it
        if (!it) { reconnecting = false; loadedShare = null }
    }
    internal var librarySnapshot by mutableStateOf(LibrarySnapshot(emptyList())); private set
    val allTracks: List<TauonTrack> get() = librarySnapshot.tracks
    init { reconnect() }

    /** Connects to the saved server, if there is one, dropping any other address being typed. */
    fun reconnect() {
        val saved = prefs.getString("origin", "").orEmpty()
        if (saved.isBlank()) return
        cancelLoad()
        address = saved
        choosingServer = false
        reconnecting = true
        connect()
    }

    /** Stops reconnecting, so the fallback to saved copies can't close the form while it is in use. */
    fun chooseServer() {
        cancelLoad()
        choosingServer = true
    }

    fun connect() {
        if (busy) return
        loads.start {
            error = null
            var answered = false
            try {
                val e = ServerEndpoint.parse(address)
                // Without access a connection would only time out; see [ACCESS_LOCAL_NETWORK].
                val allowed = localNetworkGranted(getApplication<Application>())
                LocalNetworkState.granted = allowed
                if (!allowed) throw LocalNetworkDenied()
                val api = TauonApi(e)
                progress = "Connecting to Tauon…"; handshake(api)
                ensureCurrent()
                answered = true
                val lists = api.playlists()
                ensureCurrent()
                val loaded = HashMap<String, List<TauonTrack>>()
                var firstFailure: Exception? = null
                lists.forEachIndexed { i, list ->
                    ensureCurrent()
                    progress = "Loading playlists (${i + 1} of ${lists.size})"
                    loadedShare = i.toFloat() / lists.size
                    // A failed playlist does not discard the others.
                    val songs = try { api.tracks(list.id) }
                    catch (failure: CancellationException) { throw failure }
                    catch (failure: Exception) { if (firstFailure == null) firstFailure = failure; null }
                    if (songs != null) loaded[list.id] = songs
                }
                ensureCurrent()
                loadedShare = 1f
                // Playlist IDs mean nothing on another server.
                val previous = tracksByPlaylist.takeIf { endpoint?.origin == e.origin && !offline }
                val load = combineLoad(lists, loaded, previous)
                // Nothing to show counts as a failed connection.
                if (lists.isNotEmpty() && load.tracks.isEmpty()) throw firstFailure ?: IllegalStateException("No playlists loaded")
                val currentSnapshot = librarySnapshot
                val previousTracks = currentSnapshot.tracks.takeIf { endpoint?.origin == e.origin && !offline }
                val locale = Locale.getDefault()
                val songOrder = songOrderFrom(getApplication<Application>().getSharedPreferences("library", Context.MODE_PRIVATE).getString("songOrder", null))
                val nextSnapshot = withContext(Dispatchers.Default) {
                    val job = currentCoroutineContext()
                    val fresh = libraryTracks(load.tracks, load.playlists.asSequence().map { it.id }.asIterable())
                    if (previousTracks != null && fresh == previousTracks) currentSnapshot
                    else {
                        val identities = artworkIdentities(e, fresh)
                        val sorted = sortSongs(fresh, songOrder, libraryCollator(locale)) { job.ensureActive() }
                        LibrarySnapshot(fresh, identities, InitialSongs(e.origin, songOrder, locale, sorted))
                    }
                }
                ensureCurrent()
                endpoint = e; playlists = load.playlists; tracksByPlaylist = load.tracks
                if (nextSnapshot !== librarySnapshot) librarySnapshot = nextSnapshot
                offline = false; awaitedServer = null; OfflineStore.phoneOnlyView = false
                address = e.origin; prefs.edit().putString("origin", e.origin).apply()
                if (load.failed > 0) error = partialLoadMessage(load.failed, lists.size)
                progress = "Connected · ${nextSnapshot.tracks.size} ${if (nextSnapshot.tracks.size == 1) "song" else "songs"}"
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) {
                ensureCurrent()
                // With no live library to keep showing, the saved copies replace the connect screen.
                val server = if (endpoint == null || offline) runCatching { ServerEndpoint.parse(address) }.getOrNull() else null
                val kept = server?.let { savedLibrary.load() as? SavedLibraryState.Ready }
                ensureCurrent()
                if (server != null && kept != null && kept.completeCount > 0) {
                    showOffline(server, kept, awaited = !answered || e is InterruptedIOException ||
                        e is SocketException || e is UnknownHostException)
                    if (e is LocalNetworkDenied) error = "Muon needs permission to reach Tauon. Your offline songs still play."
                    else if (e is LibraryResourceLimit) error = friendlyError(e) + " Your offline songs still play."
                }
                else {
                    error = friendlyError(e)
                    progress = if (endpoint != null) "Showing last loaded library" else "Not connected"
                }
            }
        }
    }

    // A silent saved server is given up on quickly when there are copies to open instead. Without any,
    // it gets the full wait: a phone's Wi-Fi may still be waking up.
    private suspend fun LibraryLoads.Load.handshake(api: TauonApi) {
        val mayFallBack = endpoint == null || offline
        if (!mayFallBack || api.endpoint.origin != prefs.getString("origin", null)) return api.connect()
        try { api.connect(Transport.probeClient) }
        catch (silent: InterruptedIOException) {
            ensureCurrent()
            progress = NOT_ANSWERING
            val saved = savedLibrary.state.value as? SavedLibraryState.Ready ?: savedLibrary.load() as? SavedLibraryState.Ready
            ensureCurrent()
            if (saved != null && saved.completeCount > 0) throw silent
            api.connect()
        }
    }

    /** Loads from [awaitedServer], or joins the load already running. True once the live library shows. */
    internal suspend fun resumeFromOffline(): Boolean {
        if (awaitedServer != null) { connect(); loads.join() }
        return endpoint != null && !offline
    }

    /**
     * No live song is listed: none could be streamed, and a copy kept under a track number is not shown
     * as that song.
     */
    private fun showOffline(server: ServerEndpoint?, saved: SavedLibraryState.Ready, awaited: Boolean) {
        awaitedServer = server.takeIf { awaited }
        endpoint = server; playlists = emptyList(); tracksByPlaylist = emptyMap()
        librarySnapshot = LibrarySnapshot(emptyList()); offline = true
        OfflineStore.phoneOnlyView = true
        error = OFFLINE_NOTE
        progress = savedSubtitle(saved.items.size, away = true, cardOut = false)
    }

    /**
     * Opens saved copies offline, cancelling any in-flight connect so copies stay reachable without
     * cancelling first. Without a saved server, remembers the copies' own for Retry.
     */
    fun listenOffline() {
        // Kept until the copies are open, so the setup form doesn't flash in between.
        val instead = reconnecting
        cancelLoad()
        reconnecting = instead
        loads.start {
            progress = "Loading offline songs…"
            try {
                val entries = when (val saved = savedLibrary.load()) {
                    is SavedLibraryState.Ready -> saved
                    is SavedLibraryState.Failed -> { ensureCurrent(); error = saved.message; return@start }
                    SavedLibraryState.Loading -> return@start
                }
                if (entries.completeCount == 0) return@start
                val remembered = prefs.getString("origin", null)
                val origin = remembered ?: withContext(Dispatchers.Default) { preferredSavedOrigin(entries.items) }
                ensureCurrent()
                // A copy with no known origin still opens: no server is needed to play it.
                val server = origin?.let { runCatching { ServerEndpoint.parse(it) }.getOrNull() }
                if (server != null) { address = server.origin; prefs.edit().putString("origin", server.origin).apply() }
                // After Disconnect, only Retry goes back to a server.
                showOffline(server, entries, awaited = remembered != null)
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { ensureCurrent(); error = friendlyError(e) }
        }
    }

    /** Keeps the last published library and address. */
    internal fun cancelLoad() {
        if (!busy) return
        loads.cancel()
        error = null
        progress = if (endpoint != null) "Showing last loaded library" else "Loading canceled"
    }

    fun disconnect() {
        loads.cancel(); endpoint = null; playlists = emptyList(); tracksByPlaylist = emptyMap()
        librarySnapshot = LibrarySnapshot(emptyList()); offline = false
        awaitedServer = null; choosingServer = false
        activeQueueOrigin = null
        OfflineStore.phoneOnlyView = false
        prefs.edit().clear().apply(); address = ""; error = null; progress = ""
    }
}

/** Asks [server] until it answers, then loads the live library from it. Returns once that shows. */
internal suspend fun LibraryModel.returnToTauon(server: ServerEndpoint, networkChanges: Flow<Unit>, allowed: () -> Boolean) =
    retryOnNetworkChanges(networkChanges) { allowed() && probeTauonReachable(server) && resumeFromOffline() }

internal const val TAUON_AWAY = "Tauon isn't answering"
internal const val OFFLINE_NOTE = "$TAUON_AWAY. Offline songs still play."
internal const val NOT_ANSWERING = "Not answering yet"

internal class LocalNetworkDenied : Exception("Muon needs your permission to reach Tauon on your local network.")

/** Parser diagnostics may contain the entire response; they are not UI copy. */
private const val INVALID_TAUON_DATA = "Tauon returned unreadable data. Check its library and try again."
private const val CONNECTION_FAILURE = "Connection failed. Check your local network and try again."
internal const val UNREADABLE_AUDIO_FILE = "This song's file couldn't be read."
private const val MAX_CONNECTION_ERROR_LENGTH = 512

@androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
fun friendlyError(e: Throwable): String = when (e) {
    is java.io.InterruptedIOException -> "Tauon didn't respond. Check that Tauon is running, allow local network access on your firewall or VPN, and try again."
    is java.net.ConnectException -> "Can't reach Tauon. Turn on remote control in Tauon, restart it, and check the address."
    is java.net.UnknownHostException -> "Couldn't find that server address."
    is org.json.JSONException -> INVALID_TAUON_DATA
    is androidx.media3.common.ParserException,
    is androidx.media3.exoplayer.upstream.Loader.UnexpectedLoaderException -> UNREADABLE_AUDIO_FILE
    // Short messages only: a longer one may echo the response.
    else -> e.message?.takeIf { it.length <= MAX_CONNECTION_ERROR_LENGTH && it.isNotBlank() }
        ?: CONNECTION_FAILURE
}
