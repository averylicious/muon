package dev.avery.muon

import android.app.Application
import androidx.compose.runtime.*
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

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
    /** One bounded page, never the whole saved inventory. */
    internal var saved by mutableStateOf<List<SavedEntry>>(emptyList()); private set
    internal var savedSnapshot by mutableStateOf<SavedCatalogSnapshot?>(null); private set
    internal var savedOffset by mutableStateOf(0L); private set
    internal var savedBusy by mutableStateOf(false); private set
    internal var savedError by mutableStateOf<String?>(null); private set
    internal var savedPreparing by mutableStateOf(false); private set
    private val savedPages = SavedPageCache()
    private val savedRepository = SavedPaging(app)
    private val savedTiming = SavedStartupTiming.forContext(app)
    private val savedMutex = Mutex()
    private var savedLoad: kotlinx.coroutines.Job? = null
    private var savedQueue: kotlinx.coroutines.Job? = null
    private var savedRevision = 0L
    private var savedQueueRevision = 0L

    private fun publishSaved(page: SavedPage) {
        savedPages.put(page)
        savedSnapshot = page.snapshot; savedOffset = page.offset; saved = page.entries
    }

    private suspend fun reloadSaved():SavedReload {
        OfflineStore.await(getApplication<Application>())
        return withContext(Dispatchers.IO) {
            val job=currentCoroutineContext()
            savedMutex.withLock { savedRepository.reload(savedOffset) { job.ensureActive() } }
        }
    }

    /** Keeps the last good page on failure. */
    fun refreshSaved() {
        if (busy) return
        savedLoad?.cancel(); cancelSavedPlayback(); val revision = ++savedRevision
        savedBusy = true; savedError = null
        savedLoad = viewModelScope.launch {
            try {
                val found = reloadSaved()
                if (revision != savedRevision) return@launch
                savedPages.clear(); publishSaved(found.page)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (revision == savedRevision) savedError = "Saved copies changed or couldn't be read. Refresh to try again." }
            finally { if (revision == savedRevision) savedBusy = false }
        }
    }

    internal fun showSavedPage(offset: Long) {
        val snapshot = savedSnapshot ?: return
        if (savedBusy) return
        cancelSavedPlayback()
        val wanted = savedPageOffset(offset, snapshot.count)
        savedPages.get(snapshot, wanted)?.let { publishSaved(it); return }
        savedLoad?.cancel(); val revision = ++savedRevision
        savedBusy = true; savedError = null
        savedLoad = viewModelScope.launch {
            try {
                val page = withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    savedMutex.withLock { savedRepository.page(snapshot, wanted) { job.ensureActive() } }
                }
                if (revision == savedRevision) publishSaved(page)
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { if (revision == savedRevision) savedError = "Saved copies changed or couldn't be read. Refresh to try again." }
            finally { if (revision == savedRevision) savedBusy = false }
        }
    }

    internal fun cancelSavedPlayback() {
        savedQueueRevision++; savedQueue?.cancel(); savedQueue = null; savedPreparing = false
    }
    internal fun prepareSavedPlayback(ref: SavedRef, single: Boolean = false,
        ready: (SavedPlaybackResult) -> Unit) {
        val snapshot = savedSnapshot ?: return
        if (savedBusy || savedError != null) return
        cancelSavedPlayback()
        val revision = savedQueueRevision; savedPreparing = true
        val measured = savedTiming.begin(SavedStartupTiming.Phase.PREPARATION)
        savedQueue = viewModelScope.launch {
            var outcome = SavedStartupTiming.Outcome.FAILED
            try {
                val result = withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    savedMutex.withLock { savedRepository.playback(snapshot, ref, single) { job.ensureActive() } }
                }
                outcome = if (result is SavedPlaybackResult.TooLarge) SavedStartupTiming.Outcome.REFUSED else SavedStartupTiming.Outcome.OK
                if (revision == savedQueueRevision && savedSnapshot == snapshot) ready(result)
            } catch (e: CancellationException) { outcome = SavedStartupTiming.Outcome.CANCELLED; throw e }
            catch (_: Exception) { if (revision == savedQueueRevision) savedError = "This saved copy changed or couldn't be queued. Refresh to try again." }
            finally { savedTiming.end(measured, outcome); if (revision == savedQueueRevision) savedPreparing = false }
        }
    }
    private val loads = LibraryLoads(viewModelScope) { busy = it }
    // Map equality ignores iteration order: a reordered equal refresh may keep the old state map.
    // Follow the separately published playlist order, including the first winner for duplicate IDs.
    val allTracks: List<TauonTrack> get() = libraryTracks(tracksByPlaylist,
        playlists.asSequence().map { it.id }.asIterable())
    init { if (address.isNotBlank()) connect() }
    fun connect() {
        if (busy) return
        savedLoad?.cancel(); cancelSavedPlayback(); savedRevision++; savedBusy = false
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
                val loadBuilder = withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    BudgetedLibraryLoad(lists,checkpoint={job.ensureActive()})
                }
                var firstFailure: Exception? = null
                lists.forEachIndexed { i, list ->
                    ensureCurrent()
                    progress = "Loading playlists ${i + 1} / ${lists.size}"
                    // A failed playlist does not discard the others.
                    val songs = try { api.tracks(list.id) }
                    catch (failure: CancellationException) { throw failure }
                    // A policy limit rejects the refresh, not a silently truncated partial library.
                    catch (failure: LibraryResourceLimit) { throw failure }
                    catch (failure: Exception) { if (firstFailure == null) firstFailure = failure; null }
                    if (songs != null) {
                        withContext(Dispatchers.IO) {
                            val job = currentCoroutineContext()
                            loadBuilder.add(list.id,songs) { job.ensureActive() }
                        }
                        ensureCurrent()
                    }
                }
                ensureCurrent()
                // Playlist IDs mean nothing on another server.
                val previous = tracksByPlaylist.takeIf { endpoint?.origin == e.origin && !offline }
                val load = withContext(Dispatchers.IO) {
                    val job = currentCoroutineContext()
                    loadBuilder.finish(previous) { job.ensureActive() }
                }
                ensureCurrent()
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
                val kept = server?.let {
                    try { reloadSaved() }
                    catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: Exception) { null }
                }
                ensureCurrent()
                if (server != null && kept != null && kept.playable > 0) {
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
     * as that song. Each copy is its own Unverified entry.
     */
    private fun showOffline(server: ServerEndpoint?, entries: SavedReload) {
        endpoint = server; playlists = emptyList(); tracksByPlaylist = emptyMap(); offline = true
        savedPages.clear(); savedError = null; savedBusy = false; publishSaved(entries.page)
        OfflineStore.phoneOnlyView = true
        error = OFFLINE_NOTE
        progress = "Offline · ${entries.page.snapshot.count} saved ${if (entries.page.snapshot.count == 1L) "copy" else "copies"}"
    }

    /**
     * For the Connect screen: after Disconnect there is no saved address to fail over from. Remembers
     * the saved copies' server, so Retry reconnects to it.
     */
    fun listenOffline() {
        if (busy) return
        savedLoad?.cancel(); cancelSavedPlayback(); savedRevision++; savedBusy = false
        loads.start {
            try {
                val entries = reloadSaved()
                if (entries.playable == 0L) return@start
                val origin = entries.origin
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
        savedLoad?.cancel(); cancelSavedPlayback(); savedRevision++; savedBusy = false
        savedPages.clear(); saved = emptyList(); savedSnapshot = null; savedOffset = 0; savedError = null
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
    // Preserve useful short validation/HTTP errors without rendering arbitrary response-sized text.
    else -> e.message?.takeIf { it.length <= MAX_CONNECTION_ERROR_LENGTH && it.isNotBlank() }
        ?: CONNECTION_FAILURE
}
