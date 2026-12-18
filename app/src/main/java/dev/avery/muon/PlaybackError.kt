package dev.avery.muon

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import androidx.annotation.OptIn
import androidx.compose.runtime.Immutable
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.ParserException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.upstream.Loader
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.UnknownHostException

internal enum class PlaybackErrorKind { Network, NotFound, Unreadable, Other }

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
                "Can't reach Tauon",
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
            PlaybackErrorInfo(PlaybackErrorKind.Unreadable, UNREADABLE_AUDIO_FILE, null, rawDetail)
        cause is ConnectException || cause is InterruptedIOException ||
            cause is UnknownHostException || cause is NoRouteToHostException ->
            PlaybackErrorInfo(
                PlaybackErrorKind.Network,
                "Can't reach Tauon",
                "Your computer may be asleep. Muon checks automatically.",
                rawDetail,
            )
        else -> PlaybackErrorInfo(PlaybackErrorKind.Other, "Couldn't play this song", null, rawDetail)
    }
}

/** Short title suitable for banners and tests; raw exception text stays behind Details. */
internal fun playbackErrorMessage(error: PlaybackException): String = playbackErrorInfo(error).title

internal sealed interface PlaybackBannerState {
    data object Hidden : PlaybackBannerState
    data class Error(val info: PlaybackErrorInfo, val shownAtMs: Long) : PlaybackBannerState
    data class Recovered(val shownAtMs: Long) : PlaybackBannerState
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
        } else if (current is PlaybackBannerState.Recovered &&
            clock() >= current.shownAtMs + RECOVERY_BANNER_DISMISS_MS) {
            state = PlaybackBannerState.Hidden
        }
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

/** Emits whenever the default network becomes eligible LAN/Wi-Fi, so retries trigger immediately. */
internal fun lanNetworkChanges(context: Context): Flow<Unit> = callbackFlow {
    val connectivity = context.getSystemService(ConnectivityManager::class.java)
    if (connectivity == null) { close(); return@callbackFlow }
    val callback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            if (probeNetworkEligible(connectivity.getNetworkCapabilities(network))) trySend(Unit)
        }
        override fun onCapabilitiesChanged(network: Network, capabilities: NetworkCapabilities) {
            if (probeNetworkEligible(capabilities)) trySend(Unit)
        }
    }
    val registered = try { connectivity.registerDefaultNetworkCallback(callback); true }
    catch (_: RuntimeException) { false }
    if (!registered) { close(); return@callbackFlow }
    awaitClose { runCatching { connectivity.unregisterNetworkCallback(callback) } }
}

/** Complete saved copies keyed by their original live media ID, preferring explicit downloads. */
internal fun completeSavedByOrigin(entries: List<SavedEntry>): Map<String, SavedEntry> {
    val best = HashMap<String, SavedEntry>()
    for (entry in entries) {
        if (!entry.complete) continue
        val origin = entry.from ?: continue
        val existing = best[origin]
        val better = existing == null ||
            (entry.ref.source == SavedSource.Download && existing.ref.source != SavedSource.Download) ||
            (entry.ref.source == existing.ref.source && entry.addedMs > existing.addedMs)
        if (better) best[origin] = entry
    }
    return best
}

internal data class QueueSavedSwitchPlan(
    val replacements: Map<Int, MediaItem>,
    val originalsByOccurrence: Map<String, MediaItem>,
)

/** Plans switching every live queue item that has a complete saved copy to its local handle. */
internal fun planQueueSwitchToSaved(
    items: List<MediaItem>,
    savedByOrigin: Map<String, SavedEntry>,
): QueueSavedSwitchPlan {
    val replacements = LinkedHashMap<Int, MediaItem>()
    val originals = LinkedHashMap<String, MediaItem>()
    items.forEachIndexed { index, item ->
        if (isSavedHandle(item.mediaId)) return@forEachIndexed
        val entry = savedByOrigin[item.mediaId] ?: return@forEachIndexed
        val savedItem = entry.mediaItem()
        replacements[index] = savedItem
        queueOccurrenceKey(savedItem)?.let { originals[it] = item }
    }
    return QueueSavedSwitchPlan(replacements, originals)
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
        if (index == currentIndex) remaining[key] = original
        else replacements[index] = original
    }
    return QueueRestorePlan(replacements, remaining)
}
