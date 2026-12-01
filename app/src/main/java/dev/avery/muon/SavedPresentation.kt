@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import androidx.media3.exoplayer.offline.Download

/**
 * One displayed page of saved copies, split by where each came from. Only this page: the catalog still
 * pages all copies together in its own order, so on a multi-page catalog the sections and their counts
 * describe the page shown, never the whole catalog. Each row is still exactly one listed copy; nothing
 * is merged, sorted across pages or dropped.
 */
internal class SavedPageSections(val downloads: List<SavedEntry>, val listening: List<SavedEntry>)

internal fun savedPageSections(entries: List<SavedEntry>): SavedPageSections =
    entries.partition { it.ref.source == SavedSource.Download }.let { (downloads, listening) ->
        SavedPageSections(downloads, listening)
    }

/** When true, sections and counts describe one page of several. */
internal fun savedPaged(count: Long, offset: Long): Boolean = offset > 0 || count > SAVED_PAGE_SIZE

/**
 * Kept from listening starts collapsed, but never hides the only rows on a page or the copy that is
 * playing, so collapsing can't make a page look empty or lose the current song.
 */
internal fun savedListeningShown(chosen: Boolean, sections: SavedPageSections, current: String?): Boolean =
    chosen || sections.downloads.isEmpty() || (current != null && sections.listening.any { it.ref.handle == current })

internal fun SavedEntry.artistLine(): String = when {
    metadataTooLarge -> "Details too large to show"
    else -> displaySong?.artist?.takeIf { it.isNotBlank() }?.let(::displayCredits) ?: "Unknown artist"
}

/** Null when the row needs no status. */
internal fun SavedEntry.statusText(current: Boolean): String? = when {
    stoppedAfterRestart -> if (complete) "Kept after restart" else "Incomplete · save again from Tauon"
    state == Download.STATE_QUEUED || state == Download.STATE_RESTARTING -> "Waiting to save"
    state == Download.STATE_DOWNLOADING -> "Saving…"
    state == Download.STATE_FAILED -> "Saving failed · can't play"
    !complete -> "Incomplete · can't play"
    current -> "Now playing"
    ref.shelf == SavedShelf.Card -> "SD card"
    else -> null
}
