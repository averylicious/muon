@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import androidx.media3.exoplayer.offline.Download
import kotlin.math.roundToInt

internal fun SavedEntry.artistLine(): String = when {
    metadataTooLarge -> "Details too large to show"
    else -> displaySong?.artist?.takeIf { it.isNotBlank() }?.let(::displayCredits) ?: "Unknown artist"
}

/** A download Media3 is fetching now. [percentDownloaded] is negative when the length is unknown. */
internal data class ActiveDownloadProgress(val percentDownloaded: Float, val bytesDownloaded: Long)

/**
 * Whether this copy is being saved now. [progress] comes from the manager, which is ahead of the listed
 * state while the list waits for a batch's changes to settle.
 */
internal fun SavedEntry.savingNow(progress: ActiveDownloadProgress?): Boolean = !stoppedAfterRestart &&
    (state == Download.STATE_DOWNLOADING ||
        (progress != null && (state == Download.STATE_QUEUED || state == Download.STATE_RESTARTING)))

/** Kept short: on a narrow phone it shares the row with the Retry button. */
internal fun savingText(progress: ActiveDownloadProgress?): String = when {
    progress == null -> "Saving…"
    progress.percentDownloaded >= 0f -> "Saving · ${progress.percentDownloaded.coerceIn(0f, 100f).roundToInt()}%"
    progress.bytesDownloaded > 0 -> "Saving · ${songSize(progress.bytesDownloaded)}"
    else -> "Saving…"
}

/** Null when the row needs no status. [playing] is null for a copy that isn't the current one. */
internal fun SavedEntry.statusText(playing: Boolean?, progress: ActiveDownloadProgress? = null): String? = when {
    stoppedAfterRestart -> if (complete) "Kept after restart" else "Interrupted"
    state == Download.STATE_FAILED -> "Saving failed"
    savingNow(progress) -> savingText(progress)
    state == Download.STATE_QUEUED || state == Download.STATE_RESTARTING -> "Waiting to save"
    !complete -> "Incomplete · can't play"
    playing != null -> if (playing) "Playing" else "Paused"
    unfinishedSave -> "Save didn't finish"
    ref.shelf == SavedShelf.Card -> "SD card"
    else -> null
}

/** [statusText] when it is about saving, not about playing or where the copy is. */
internal fun SavedEntry.saveTrouble(progress: ActiveDownloadProgress?): String? =
    if (complete && !stoppedAfterRestart && !unfinishedSave) null else statusText(null, progress)

/** Waiting for or in a download this process may still run; what [OfflineStore.activeDownloadProgress] is polled for. */
internal val SavedEntry.mightBeSaving: Boolean get() = ref.source == SavedSource.Download && !stoppedAfterRestart &&
    (state == Download.STATE_QUEUED || state == Download.STATE_DOWNLOADING || state == Download.STATE_RESTARTING)
