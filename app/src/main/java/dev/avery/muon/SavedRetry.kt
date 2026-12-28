@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import androidx.media3.exoplayer.offline.Download

/** A download that stopped unfinished at a restart, or that failed: Retry save starts it over. */
internal val SavedEntry.canRetry: Boolean get() = unfinishedSave || (ref.source == SavedSource.Download &&
    ((stoppedAfterRestart && !complete) || state == Download.STATE_FAILED))

internal const val RETRY_NEEDS_TAUON = "Connect to Tauon to retry"

internal const val RETRY_LOADING = "Wait for your library to finish loading"

internal const val RETRY_CHANGED_ONE = "This song changed in Tauon and wasn't retried. Download it again from your library."

/**
 * Each entry's live song, in order, or null when it changed. Strict: it must be playable, under the same
 * track ID and with the same tags and length. Tauon reuses IDs, so anything less could save a different
 * song in its place; a copy whose tags can't be read can't be checked at all.
 */
internal fun matchRetryTracks(entries: List<SavedEntry>, liveTracks: List<TauonTrack>): List<TauonTrack?> {
    val live = liveTracks.filter { it.playable }.associateBy(SavedSongKey::of)
    return entries.map { entry -> entry.songKey()?.let(live::get) }
}

/** Why Retry save can't start now, or null. */
internal fun savedRetryBlocker(connected: Boolean, libraryReady: Boolean): String? = when {
    !connected -> RETRY_NEEDS_TAUON
    !libraryReady -> RETRY_LOADING
    else -> null
}

/** Above the list once two or more copies can be retried; null otherwise. */
internal fun retryBannerText(entries: List<SavedEntry>): String? {
    val count = entries.count { it.canRetry }
    return if (count < 2) null else "$count downloads didn't finish."
}

/** Appended to the queued message; empty when nothing was skipped. */
internal fun retrySkippedText(changed: Int): String = if (changed <= 0) "" else
    " $changed ${if (changed == 1) "song" else "songs"} changed in Tauon and ${if (changed == 1) "wasn't" else "weren't"} retried."

/** When every copy asked for had changed, so nothing was queued. */
internal fun retryChangedMessage(changed: Int): String = if (changed == 1) RETRY_CHANGED_ONE
    else "$changed songs changed in Tauon and weren't retried. Download them again from your library."
