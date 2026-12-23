@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import androidx.media3.exoplayer.offline.Download

/** A download that stopped unfinished at a restart, or that failed: Retry save starts it over. */
internal val SavedEntry.canRetry: Boolean get() = ref.source == SavedSource.Download &&
    ((stoppedAfterRestart && !complete) || state == Download.STATE_FAILED)

internal sealed interface RetryMatch {
    data class Matched(val track: TauonTrack) : RetryMatch
    data object Changed : RetryMatch
    enum class Blocked(val reason: String) : RetryMatch {
        NeedsTauon("Retry needs Tauon"),
        OtherServer("Saved from another Tauon server"),
    }
}

internal const val RETRY_LOADING = "Retry when your library finishes loading"

internal const val RETRY_CHANGED_ONE = "This song changed in Tauon, so it wasn't retried. Save it again from your library."

/**
 * Strict: the live song must be playable, on the server the copy came from, under the same track ID and
 * with the same tags and length. Tauon reuses IDs, so anything less could save a different song in its
 * place; a copy whose tags can't be read can't be checked at all.
 */
internal fun matchRetryTrack(entry: SavedEntry, endpoint: ServerEndpoint?, liveTracks: List<TauonTrack>): RetryMatch =
    matchRetry(entry, endpoint) { id -> liveTracks.asSequence().filter { it.id == id } }

/** [matchRetryTrack] for each entry, in order, indexing [liveTracks] once. */
internal fun matchRetryTracks(entries: List<SavedEntry>, endpoint: ServerEndpoint?, liveTracks: List<TauonTrack>): List<RetryMatch> {
    val byId = liveTracks.groupBy { it.id }
    return entries.map { entry -> matchRetry(entry, endpoint) { id -> byId[id].orEmpty().asSequence() } }
}

private inline fun matchRetry(entry: SavedEntry, endpoint: ServerEndpoint?, candidates: (Long) -> Sequence<TauonTrack>): RetryMatch {
    if (endpoint == null) return RetryMatch.Blocked.NeedsTauon
    if (entry.from != null && entry.from != endpoint.origin) return RetryMatch.Blocked.OtherServer
    val saved = entry.displaySong ?: return RetryMatch.Changed
    return candidates(saved.id).firstOrNull { it.playable && sameSong(it, saved) }?.let { RetryMatch.Matched(it) }
        ?: RetryMatch.Changed
}

/** Everything Tauon lists about a song agrees, so its reused track number does not name another one. */
internal fun sameSong(live: TauonTrack, saved: TauonTrack): Boolean = live.id == saved.id && live.title == saved.title &&
    live.artist == saved.artist && live.album == saved.album && live.albumArtist == saved.albumArtist &&
    live.trackNumber == saved.trackNumber && live.durationMs == saved.durationMs

/** Why Retry save can't start now, or null. [from] is the copy's origin; null checks only the connection. */
internal fun savedRetryBlocker(from: String?, endpoint: ServerEndpoint?, libraryReady: Boolean): String? = when {
    endpoint == null -> RetryMatch.Blocked.NeedsTauon.reason
    from != null && from != endpoint.origin -> RetryMatch.Blocked.OtherServer.reason
    !libraryReady -> RETRY_LOADING
    else -> null
}

/** Above the list once two or more copies can be retried; null otherwise. */
internal fun retryBannerText(entries: List<SavedEntry>): String? {
    val retryable = entries.filter { it.canRetry }
    val count = retryable.size
    if (count < 2) return null
    return if (retryable.all { it.stoppedAfterRestart }) "Muon stopped $count unfinished saves when it restarted."
        else "$count saves didn't finish."
}

/** Appended to the queued message; empty when nothing was skipped. */
internal fun retrySkippedText(changed: Int): String = if (changed <= 0) "" else
    " $changed ${if (changed == 1) "song" else "songs"} changed in Tauon and ${if (changed == 1) "wasn't" else "weren't"} retried."

/** When every copy asked for had changed, so nothing was queued. */
internal fun retryChangedMessage(changed: Int): String = if (changed == 1) RETRY_CHANGED_ONE
    else "$changed songs changed in Tauon, so they weren't retried. Save them again from your library."
