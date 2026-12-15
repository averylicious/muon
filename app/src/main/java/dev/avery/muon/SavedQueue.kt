@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import androidx.media3.common.MediaItem

internal data class SavedQueuePlan(val items: List<MediaItem>, val startIndex: Int,
    val sourceRows: List<Int> = emptyList())

/** Every complete copy in [entries]' order, never a window. Null when [selected] is not among them. */
internal fun prepareSavedQueue(entries: Iterable<SavedEntry>, selected: SavedRef): SavedQueuePlan? {
    val complete = entries.filter { it.complete }
    val start = complete.indexOfFirst { it.ref == selected }
    return if (start < 0) null else SavedQueuePlan(complete.map { it.mediaItem() }, start)
}

/** Play all: every complete copy in [entries]' order, starting at [start] of their count. Null when none can play. */
internal fun prepareSavedPlayAll(entries: Iterable<SavedEntry>, start: (Int) -> Int = { 0 }): SavedQueuePlan? {
    val complete = entries.filter { it.complete }
    if (complete.isEmpty()) return null
    return SavedQueuePlan(complete.map { it.mediaItem() }, start(complete.size).coerceIn(0, complete.lastIndex))
}
