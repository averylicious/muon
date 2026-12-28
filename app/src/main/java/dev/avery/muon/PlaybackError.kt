package dev.avery.muon

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.ParserException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.Loader
import androidx.media3.session.MediaController
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException

internal enum class PlaybackErrorKind { Network, NotFound, Unreadable, CardOut, Other }

@Immutable
internal data class PlaybackErrorInfo(
    val kind: PlaybackErrorKind,
    val title: String,
    val supporting: String?,
    val details: String,
)

private const val MAX_ERROR_DETAILS_LENGTH = 1024

internal const val ERROR_CARD_MIN_VISIBLE_MS = 4_000L
internal const val RECOVERY_BANNER_DISMISS_MS = 5_000L

/**
 * Maps by [PlaybackException.errorCode] first: Media3's Binder transport rewraps causes as plain
 * `IOException` / `RemoteException`, losing exception types while keeping the error code intact.
 */
@OptIn(UnstableApi::class)
internal fun playbackErrorInfo(error: PlaybackException): PlaybackErrorInfo {
    val cause = error.cause
    val rawDetail = "${error.errorCodeName}: ${cause?.toString() ?: error.message ?: "unknown error"}"
        .take(MAX_ERROR_DETAILS_LENGTH)
    return when {
        error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT ->
            PlaybackErrorInfo(
                PlaybackErrorKind.Network,
                TAUON_AWAY,
                "Your computer may be asleep. Muon checks automatically.",
                rawDetail,
            )
        error.errorCode == PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND ->
            PlaybackErrorInfo(
                PlaybackErrorKind.NotFound,
                "Song not found on Tauon",
                "Refresh the library if the file moved.",
                rawDetail,
            )
        error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_EXCEEDS_CAPABILITIES ||
            error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ||
            (error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED &&
                cause?.message?.startsWith("Unexpected ") == true) ||
            cause is ParserException ||
            cause is Loader.UnexpectedLoaderException ->
            PlaybackErrorInfo(PlaybackErrorKind.Unreadable, UNREADABLE_AUDIO_FILE, "Check the file on your computer.", rawDetail)
        cause is ConnectException || cause is InterruptedIOException ||
            cause is UnknownHostException || cause is NoRouteToHostException ->
            PlaybackErrorInfo(
                PlaybackErrorKind.Network,
                TAUON_AWAY,
                "Your computer may be asleep. Muon checks automatically.",
                rawDetail,
            )
        else -> PlaybackErrorInfo(PlaybackErrorKind.Other, "Couldn't play this song", null, rawDetail)
    }
}

internal const val CARD_OUT = "SD card isn't connected"
internal const val STREAMING_INSTEAD = "Streaming from Tauon"

/** For a copy on the card while the card is out; null for anything else. Main thread, and only after an error: it asks for the card. */
@OptIn(UnstableApi::class)
internal fun cardOutError(item: MediaItem?, error: PlaybackException): PlaybackErrorInfo? =
    if (SavedRef.parse(item?.mediaId)?.shelf != SavedShelf.Card || OfflineStore.cardAvailable()) null
    // Reopen, because a card put in while Muon runs is not seen.
    else PlaybackErrorInfo(PlaybackErrorKind.CardOut, CARD_OUT, "This song is saved on it. Put the card back, then reopen Muon.", error.errorCodeName)

internal sealed interface PlaybackBannerState {
    data object Hidden : PlaybackBannerState
    data class Error(val info: PlaybackErrorInfo, val shownAtMs: Long) : PlaybackBannerState
    /** Good news, which leaves by itself. */
    sealed interface Passing : PlaybackBannerState { val shownAtMs: Long }
    data class Recovered(override val shownAtMs: Long) : Passing
    /** Tauon plays what the missing card can't. */
    data class Streaming(override val shownAtMs: Long) : Passing
}

/**
 * Holds a visible error banner for at least [ERROR_CARD_MIN_VISIBLE_MS] before switching to the
 * tonal "Back on Tauon" recovery card, and suppresses any flash when recovery finishes before the
 * error was ever shown on Now Playing.
 */
internal class PlaybackBannerTracker(private val clock: () -> Long) {
    var state: PlaybackBannerState = PlaybackBannerState.Hidden
        private set
    private var activeError: PlaybackErrorInfo? = null
    private var errorShownAtMs: Long? = null
    private var recoveredPending = false
    val awaitingRecoveryTransition: Boolean get() = recoveredPending

    fun onPlayerError(info: PlaybackErrorInfo, nowPlayingVisible: Boolean): PlaybackBannerState {
        val sameError = activeError == info
        activeError = info
        recoveredPending = false
        if (nowPlayingVisible) {
            val at = if (sameError) errorShownAtMs ?: clock() else clock()
            errorShownAtMs = at
            state = PlaybackBannerState.Error(info, at)
        } else if (!sameError) {
            errorShownAtMs = null
            state = PlaybackBannerState.Hidden
        }
        return state
    }

    fun onNowPlayingVisible(): PlaybackBannerState {
        val info = activeError ?: return state
        if (errorShownAtMs == null) {
            val at = clock()
            errorShownAtMs = at
            state = PlaybackBannerState.Error(info, at)
        }
        return state
    }

    /** Returns how many ms remain before [Recovered] may replace [Error], or null if settled now. */
    fun onAutoRecovered(): Long? {
        val shownAt = errorShownAtMs
        if (shownAt == null) {
            clear()
            return null
        }
        val remaining = (shownAt + ERROR_CARD_MIN_VISIBLE_MS - clock()).coerceAtLeast(0L)
        if (remaining == 0L) {
            activeError = null
            errorShownAtMs = null
            recoveredPending = false
            state = PlaybackBannerState.Recovered(clock())
            return null
        }
        recoveredPending = true
        return remaining
    }

    fun advance(): PlaybackBannerState {
        val current = state
        if (current is PlaybackBannerState.Error && recoveredPending &&
            clock() >= current.shownAtMs + ERROR_CARD_MIN_VISIBLE_MS) {
            activeError = null
            errorShownAtMs = null
            recoveredPending = false
            state = PlaybackBannerState.Recovered(clock())
        } else if (current is PlaybackBannerState.Passing &&
            clock() >= current.shownAtMs + RECOVERY_BANNER_DISMISS_MS) {
            state = PlaybackBannerState.Hidden
        }
        return state
    }

    fun onStreamedInstead(): PlaybackBannerState {
        clear()
        state = PlaybackBannerState.Streaming(clock())
        return state
    }

    fun clear(): PlaybackBannerState {
        activeError = null
        errorShownAtMs = null
        recoveredPending = false
        state = PlaybackBannerState.Hidden
        return state
    }
}

private val PROBE_BACKOFFS_MS = longArrayOf(3_000L, 6_000L, 12_000L, 20_000L, 30_000L)

internal fun probeBackoffMs(attempt: Int): Long =
    PROBE_BACKOFFS_MS[attempt.coerceIn(0, PROBE_BACKOFFS_MS.lastIndex)]

internal fun endpointForLiveItem(item: MediaItem?, fallback: ServerEndpoint?): ServerEndpoint? {
    val id = item?.mediaId
    if (id != null && !isSavedHandle(id)) {
        runCatching { ServerEndpoint.parse(id.substringBeforeLast('/')) }.getOrNull()?.let { return it }
    }
    return fallback
}

internal suspend fun probeTauonReachable(
    endpoint: ServerEndpoint,
    client: OkHttpClient = Transport.probeClient,
): Boolean = withContext(Dispatchers.IO) {
    try {
        val request = Request.Builder().url(endpoint.url("/api1/version")).build()
        client.newCall(request).readCancellable { response ->
            val source = response.body?.source()
            if (!response.isSuccessful || source == null || source.request(4097)) return@readCancellable false
            JSONObject(source.readUtf8()).optInt("version") == 1
        }
    } catch (cancelled: CancellationException) { throw cancelled }
    catch (_: Exception) { false }
}

/** Runs [done] until it returns true, after each [probeBackoffMs] wait or as soon as [changes] emits. */
internal suspend fun retryOnNetworkChanges(changes: Flow<Unit>, done: suspend () -> Boolean): Unit = coroutineScope {
    val wake = Channel<Unit>(Channel.CONFLATED)
    val watching = launch { changes.collect { wake.trySend(Unit) } }
    var attempt = 0
    while (true) {
        withTimeoutOrNull(probeBackoffMs(attempt++)) { wake.receive() }
        if (done()) break
    }
    watching.cancel()
}

internal const val BACK_ON_TAUON = "Back on Tauon"

/** Playback and the library can both recover from one outage; one notice covers them. */
internal suspend fun SnackbarHostState.showBackOnTauon() {
    if (currentSnackbarData?.visuals?.message == BACK_ON_TAUON) return
    showSnackbar(BACK_ON_TAUON, duration = SnackbarDuration.Short)
}

/** Emits once each time the default network becomes eligible LAN/Wi-Fi, so retries trigger immediately. */
internal fun lanNetworkChanges(context: Context): Flow<Unit> = callbackFlow {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    if (connectivity == null) { close(); return@callbackFlow }
    val callback = object : ConnectivityManager.NetworkCallback() {
        // Capabilities also change with signal strength, which would defeat the caller's backoff.
        private var announced: Network? = null
        private fun check(network: Network, capabilities: NetworkCapabilities?) {
            if (!probeNetworkEligible(capabilities)) onLost(network)
            else if (announced != network) { announced = network; trySend(Unit) }
        }
        override fun onAvailable(network: Network) = check(network, connectivity.getNetworkCapabilities(network))
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) = check(network, capabilities)
        override fun onLost(network: Network) { if (announced == network) announced = null }
    }
    val registered = try { connectivity.registerDefaultNetworkCallback(callback); true }
    catch (_: RuntimeException) { false }
    if (!registered) { close(); return@callbackFlow }
    awaitClose { runCatching { connectivity.unregisterNetworkCallback(callback) } }
}

/** The complete saved copy to play for each song: a download, then the newest. */
internal fun completeSavedBySong(entries: List<SavedEntry>): Map<SavedSongKey, SavedEntry> {
    val best = compareBy<SavedEntry> { it.ref.source == SavedSource.Download }.thenBy { it.addedMs }
    return entries.filter { it.complete && it.songKey() != null }.sortedWith(best).associateBy { requireNotNull(it.songKey()) }
}

/** The saved copy of the live song [item] plays, or null. */
internal fun Map<SavedSongKey, SavedEntry>.copyOf(item: MediaItem): SavedEntry? =
    item.mediaMetadata.extras?.getByteArray(SONG_EXTRA)?.let(::decodeSong)?.let { this[SavedSongKey.of(it)] }

internal data class QueueSavedSwitchPlan(
    val replacements: Map<Int, MediaItem>,
    val originalsByOccurrence: Map<String, MediaItem>,
)

/** Plans switching every live queue item that has a complete saved copy to its local handle. */
internal fun planQueueSwitchToSaved(
    items: List<MediaItem>,
    copies: Map<SavedSongKey, SavedEntry>,
): QueueSavedSwitchPlan {
    val replacements = LinkedHashMap<Int, MediaItem>()
    val originals = LinkedHashMap<String, MediaItem>()
    items.forEachIndexed { index, item ->
        val entry = copies.copyOf(item) ?: return@forEachIndexed
        val savedItem = preserveQueueIdentity(from = item, to = entry.mediaItem())
        replacements[index] = savedItem
        queueOccurrenceKey(savedItem)?.let { originals[it] = item }
    }
    return QueueSavedSwitchPlan(replacements, originals)
}

/**
 * Plans playing from Tauon every item whose copy is on the card. [onCard] names each copy's song by request ID,
 * as a saved queue item carries no song record; a song Tauon no longer has the same way keeps its copy.
 */
internal fun planCardToStreams(items: List<MediaItem>, onCard: Map<String, SavedSongKey>, live: Map<SavedSongKey, TauonTrack>,
    endpoint: ServerEndpoint): QueueSavedSwitchPlan {
    val replacements = LinkedHashMap<Int, MediaItem>()
    items.forEachIndexed { index, item ->
        val ref = SavedRef.parse(item.mediaId)?.takeIf { it.shelf == SavedShelf.Card } ?: return@forEachIndexed
        onCard[ref.requestId]?.let(live::get)?.let { replacements[index] = it.mediaItem(endpoint) }
    }
    return QueueSavedSwitchPlan(replacements, emptyMap())
}

internal data class QueueRestorePlan(
    val replacements: Map<Int, MediaItem>,
    val remainingOriginals: Map<String, MediaItem>,
)

/**
 * Plans swapping previously switched queue items back to their original live streams while never
 * replacing [currentIndex] mid-song; the playing item stays in [QueueRestorePlan.remainingOriginals]
 * until the next track transition.
 */
internal fun planQueueRestoreToStreams(
    items: List<MediaItem>,
    currentIndex: Int,
    originalsByOccurrence: Map<String, MediaItem>,
): QueueRestorePlan {
    if (originalsByOccurrence.isEmpty()) return QueueRestorePlan(emptyMap(), emptyMap())
    val replacements = LinkedHashMap<Int, MediaItem>()
    val remaining = LinkedHashMap<String, MediaItem>()
    items.forEachIndexed { index, item ->
        val key = queueOccurrenceKey(item) ?: return@forEachIndexed
        val original = originalsByOccurrence[key] ?: return@forEachIndexed
        if (item.mediaId == original.mediaId) return@forEachIndexed
        if (index == currentIndex) remaining[key] = original
        else replacements[index] = original
    }
    return QueueRestorePlan(replacements, remaining)
}

internal data class QueueReplacementBatch(
    val fromIndex: Int,
    val toIndex: Int,
    val items: List<MediaItem>,
)

/** Groups contiguous replacement indices into Media3 [Player.replaceMediaItems] ranges. */
internal fun batchQueueReplacements(
    replacements: Map<Int, MediaItem>,
    excludeIndex: Int = -1,
): List<QueueReplacementBatch> {
    val indices = replacements.keys.filter { it != excludeIndex }.sorted()
    if (indices.isEmpty()) return emptyList()
    val batches = ArrayList<QueueReplacementBatch>()
    var start = indices[0]
    var prev = start
    var items = ArrayList<MediaItem>().apply { add(replacements.getValue(start)) }
    for (i in 1 until indices.size) {
        val idx = indices[i]
        if (idx == prev + 1) {
            items.add(replacements.getValue(idx))
            prev = idx
        } else {
            batches.add(QueueReplacementBatch(start, prev + 1, items))
            start = idx
            prev = idx
            items = ArrayList<MediaItem>().apply { add(replacements.getValue(idx)) }
        }
    }
    batches.add(QueueReplacementBatch(start, prev + 1, items))
    return batches
}

internal fun applyQueueReplacementBatches(player: Player, batches: List<QueueReplacementBatch>) {
    for (batch in batches) {
        if (batch.items.size == 1) player.replaceMediaItem(batch.fromIndex, batch.items[0])
        else player.replaceMediaItems(batch.fromIndex, batch.toIndex, batch.items)
    }
}

internal fun applyQueueSwitchToSaved(
    player: Player,
    currentIdx: Int,
    positionMs: Long,
    plan: QueueSavedSwitchPlan,
    onCurrentSwitched: () -> Unit = {},
): ListenableFuture<QueueSwapOutcome?> {
    val request = QueueSwapRequest.capture(
        player = player,
        replacements = plan.replacements,
        restartCurrent = true,
        anchorIndex = currentIdx,
        anchorPositionMs = positionMs.coerceAtLeast(0L),
    ) ?: return Futures.immediateFuture(null)
    val future = request.sendOrApply(player)
    future.addListener({
        if (runCatching { future.get() }.getOrNull()?.currentSwitched == true) onCurrentSwitched()
    }, applicationExecutor(player))
    return future
}

@Stable
internal class PlaybackRecoveryState(
    val errorBanner: PlaybackBannerState,
    val currentHasSavedCopy: Boolean,
    val switchQueueToSavedCopies: () -> Unit,
    val retryStream: () -> Unit,
    val playRecovered: () -> Unit,
    val resetOnDisconnect: () -> Unit,
)

@Composable
internal fun rememberPlaybackRecoveryState(
    model: LibraryModel,
    playback: PlaybackState,
    song: PlaybackUi,
    player: MediaController?,
    playerShown: Boolean,
    savedLibrary: SavedLibraryState,
    live: List<TauonTrack>,
    snackbar: SnackbarHostState,
): PlaybackRecoveryState {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val completeSaved = remember(savedLibrary) {
        (savedLibrary as? SavedLibraryState.Ready)?.let { completeSavedBySong(it.items) } ?: emptyMap()
    }
    val currentPlayer by rememberUpdatedState(player)
    val currentCompleteSaved by rememberUpdatedState(completeSaved)
    val currentLive by rememberUpdatedState(live)
    val currentHasSavedCopy = remember(completeSaved, song.item, song.occurrenceKey) { song.item?.let(completeSaved::copyOf) != null }
    val errorTracker = remember { PlaybackBannerTracker(SystemClock::uptimeMillis) }
    var errorBanner by remember { mutableStateOf<PlaybackBannerState>(PlaybackBannerState.Hidden) }
    var homeErrorNotified by remember { mutableStateOf(false) }
    var bannerTick by remember { mutableIntStateOf(0) }
    var swappedOriginals by remember { mutableStateOf<Map<String, MediaItem>>(emptyMap()) }
    var swappedEndpoint by remember { mutableStateOf<ServerEndpoint?>(null) }
    var tauonBackForSwap by remember { mutableStateOf(false) }
    var restoreInFlight by remember { mutableStateOf(false) }

    fun switchQueueToSavedCopies() {
        val p = currentPlayer ?: return
        val items = List(p.mediaItemCount) { p.getMediaItemAt(it) }
        val currentIdx = p.currentMediaItemIndex
        val plan = planQueueSwitchToSaved(items, currentCompleteSaved)
        if (plan.replacements.isEmpty()) return
        val endpoint = endpointForLiveItem(p.currentMediaItem, model.endpoint)
        val pos = p.currentPosition.coerceAtLeast(0L)
        val future = applyQueueSwitchToSaved(p, currentIdx, pos, plan) {
            if (currentPlayer === p) {
                errorBanner = errorTracker.clear()
                homeErrorNotified = false
            }
        }
        future.addListener({
            if (currentPlayer !== p) return@addListener
            val outcome = runCatching { future.get() }.getOrNull() ?: return@addListener
            val swapped = plan.originalsByOccurrence.filterKeys { it in outcome.appliedKeys }
            if (swapped.isEmpty()) return@addListener
            swappedEndpoint = endpoint
            swappedOriginals = swappedOriginals + swapped
            tauonBackForSwap = false
        }, applicationExecutor(p))
    }

    /** False when Tauon can't play the current song either. */
    suspend fun streamInsteadOfCard(): Boolean {
        val tracks = currentLive
        val endpoint = model.endpoint?.takeIf { !model.offline && tracks.isNotEmpty() } ?: return false
        val (onCard, bySong) = withContext(Dispatchers.IO) {
            OfflineStore.cardSongs() to tracks.filter { it.playable }.associateBy(SavedSongKey::of)
        }
        val p = currentPlayer?.takeIf { it.playWhenReady } ?: return false
        val current = p.currentMediaItemIndex
        val plan = planCardToStreams(List(p.mediaItemCount) { p.getMediaItemAt(it) }, onCard, bySong, endpoint)
        if (current !in plan.replacements) return false
        applyQueueSwitchToSaved(p, current, p.currentPosition.coerceAtLeast(0L), plan)
        return true
    }

    fun restoreSwappedQueueItems() {
        // A released controller reads as an empty queue, which would forget every original.
        val p = currentPlayer?.takeIf { it.isConnected } ?: return
        if (restoreInFlight || swappedOriginals.isEmpty()) return
        val items = List(p.mediaItemCount) { p.getMediaItemAt(it) }
        val currentIdx = p.currentMediaItemIndex
        val plannedCurrentKey = items.getOrNull(currentIdx)?.let(::queueOccurrenceKey)
        val plan = planQueueRestoreToStreams(items, currentIdx, swappedOriginals)
        if (plan.replacements.isEmpty()) {
            swappedOriginals = plan.remainingOriginals
            if (swappedOriginals.isEmpty()) { swappedEndpoint = null; tauonBackForSwap = false }
            return
        }
        val request = QueueSwapRequest.capture(
            player = p,
            replacements = plan.replacements,
            restartCurrent = false,
            anchorIndex = currentIdx,
            anchorPositionMs = 0L,
        ) ?: return
        restoreInFlight = true
        val future = request.sendOrApply(p)
        future.addListener({
            restoreInFlight = false
            if (currentPlayer !== p) return@addListener
            val outcome = runCatching { future.get() }.getOrNull() ?: return@addListener
            val sentKeys = request.targetKeys()
            val kept = LinkedHashMap<String, MediaItem>()
            for ((key, original) in swappedOriginals) {
                if (key !in sentKeys || key == outcome.skippedCurrentKey) kept[key] = original
            }
            swappedOriginals = kept
            if (swappedOriginals.isEmpty()) {
                swappedEndpoint = null
                tauonBackForSwap = false
            } else if (tauonBackForSwap && p.isConnected &&
                p.currentMediaItem?.let(::queueOccurrenceKey) != plannedCurrentKey) {
                // Playback moved on while this restore was in flight, so the old current song can restore now.
                restoreSwappedQueueItems()
            }
        }, applicationExecutor(p))
    }

    LaunchedEffect(tauonBackForSwap, song.item?.mediaId, song.occurrenceKey, playback.revision) {
        if (tauonBackForSwap && swappedOriginals.isNotEmpty()) restoreSwappedQueueItems()
    }
    LaunchedEffect(song.error, song.occurrenceKey, playerShown) {
        val err = song.error
        when {
            // Already swapped, and only the player's answer is still on its way.
            err?.kind == PlaybackErrorKind.CardOut && !isSavedHandle(currentPlayer?.currentMediaItem?.mediaId) -> Unit
            err?.kind == PlaybackErrorKind.CardOut && streamInsteadOfCard() -> {
                errorBanner = errorTracker.onStreamedInstead()
                if (!playerShown) scope.launch { snackbar.showSnackbar("$CARD_OUT. $STREAMING_INSTEAD.") }
            }
            err != null -> {
                if (savedLibrary !is SavedLibraryState.Ready) model.refreshSaved()
                errorBanner = errorTracker.onPlayerError(err, playerShown)
                if (err.kind == PlaybackErrorKind.CardOut && !playerShown) scope.launch { snackbar.showSnackbar("$CARD_OUT.") }
            }
            !errorTracker.awaitingRecoveryTransition && errorBanner is PlaybackBannerState.Error -> {
                errorBanner = errorTracker.clear()
                homeErrorNotified = false
            }
        }
    }
    LaunchedEffect(playerShown) {
        if (playerShown) errorBanner = errorTracker.onNowPlayingVisible()
    }
    // Observed in a flow so Play/Pause never recomposes MuonApp's root scope.
    LaunchedEffect(playback) {
        snapshotFlow { playback.ui.playing }.collect { playing ->
            if (playing) {
                if (errorBanner !is PlaybackBannerState.Hidden && errorBanner !is PlaybackBannerState.Streaming) errorBanner = errorTracker.clear()
                homeErrorNotified = false
            }
        }
    }
    LaunchedEffect(errorBanner, bannerTick) {
        when (val b = errorBanner) {
            is PlaybackBannerState.Error -> {
                if (!errorTracker.awaitingRecoveryTransition) return@LaunchedEffect
                val wait = (b.shownAtMs + ERROR_CARD_MIN_VISIBLE_MS - SystemClock.uptimeMillis()).coerceAtLeast(0L)
                if (wait > 0L) delay(wait)
                errorBanner = errorTracker.advance()
            }
            is PlaybackBannerState.Passing -> {
                val wait = (b.shownAtMs + RECOVERY_BANNER_DISMISS_MS - SystemClock.uptimeMillis()).coerceAtLeast(0L)
                if (wait > 0L) delay(wait)
                errorBanner = errorTracker.advance()
            }
            PlaybackBannerState.Hidden -> Unit
        }
    }
    LaunchedEffect(song.error, song.occurrenceKey, playerShown) {
        val err = song.error ?: return@LaunchedEffect
        // Retry can't bring a card back, and the effect above has its own words for one.
        if (playerShown || err.kind == PlaybackErrorKind.CardOut) return@LaunchedEffect
        homeErrorNotified = true
        val result = snackbar.showSnackbar(err.title, actionLabel = "Retry", duration = SnackbarDuration.Long)
        if (result == SnackbarResult.ActionPerformed) {
            errorBanner = errorTracker.clear()
            homeErrorNotified = false
            currentPlayer?.prepare()
            currentPlayer?.play()
        }
    }
    val latestPlayerShown by rememberUpdatedState(playerShown)
    val latestSongError by rememberUpdatedState(song.error)
    val latestSwappedOriginals by rememberUpdatedState(swappedOriginals)
    val probeEndpoint = remember(song.error, song.item?.mediaId, model.endpoint, swappedEndpoint, swappedOriginals, tauonBackForSwap) {
        when {
            song.error?.kind == PlaybackErrorKind.Network -> endpointForLiveItem(song.item, model.endpoint)
            swappedOriginals.isNotEmpty() && !tauonBackForSwap -> swappedEndpoint ?: model.endpoint
            else -> null
        }
    }
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(probeEndpoint, player, lifecycle) {
        val target = probeEndpoint ?: return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            retryOnNetworkChanges(lanNetworkChanges(context)) { localNetworkGranted(context) && probeTauonReachable(target) }
            // Auto-retry never starts sound: prepare paused and let the user press Play.
            if (latestSongError?.kind == PlaybackErrorKind.Network) {
                val hold = errorTracker.onAutoRecovered()
                errorBanner = errorTracker.state
                if (hold != null) bannerTick++
                currentPlayer?.playWhenReady = false
                currentPlayer?.prepare()
                if (!latestPlayerShown && homeErrorNotified) {
                    homeErrorNotified = false
                    // Offline, the library says it when it returns.
                    if (model.awaitedServer == null) scope.launch { snackbar.showBackOnTauon() }
                }
            }
            if (latestSwappedOriginals.isNotEmpty()) {
                tauonBackForSwap = true
                restoreSwappedQueueItems()
            }
        }
    }

    return PlaybackRecoveryState(
        errorBanner = errorBanner,
        currentHasSavedCopy = currentHasSavedCopy,
        switchQueueToSavedCopies = ::switchQueueToSavedCopies,
        retryStream = {
            errorBanner = errorTracker.clear()
            homeErrorNotified = false
            currentPlayer?.prepare()
            currentPlayer?.play()
        },
        playRecovered = {
            errorBanner = errorTracker.clear()
            homeErrorNotified = false
            currentPlayer?.play()
        },
        resetOnDisconnect = {
            swappedOriginals = emptyMap()
            swappedEndpoint = null
            tauonBackForSwap = false
            restoreInFlight = false
            errorBanner = errorTracker.clear()
            homeErrorNotified = false
        },
    )
}
