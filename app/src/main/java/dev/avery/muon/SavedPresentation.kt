@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import androidx.media3.exoplayer.offline.Download

internal fun SavedEntry.artistLine(): String = when {
    metadataTooLarge -> "Details too large to show"
    else -> displaySong?.artist?.takeIf { it.isNotBlank() }?.let(::displayCredits) ?: "Unknown artist"
}

/** Null when the row needs no status. [playing] is null for a copy that isn't the current one. */
internal fun SavedEntry.statusText(playing: Boolean?): String? = when {
    stoppedAfterRestart -> if (complete) "Kept after restart" else "Incomplete · save again from Tauon"
    state == Download.STATE_QUEUED || state == Download.STATE_RESTARTING -> "Waiting to save"
    state == Download.STATE_DOWNLOADING -> "Saving…"
    state == Download.STATE_FAILED -> "Saving failed · can't play"
    !complete -> "Incomplete · can't play"
    playing != null -> if (playing) "Playing" else "Paused"
    ref.shelf == SavedShelf.Card -> "SD card"
    else -> null
}
