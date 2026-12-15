@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import androidx.media3.common.MediaItem

internal class SavedQueueLimit : IllegalArgumentException("Too many saved copies or too much metadata to queue at once")
internal data class SavedQueuePlan(val items: List<MediaItem>, val startIndex: Int,
    val sourceRows: List<Int> = emptyList())

/** Full complete-copy order, never a prefix/window. Null when [selected] is not among the complete copies. */
internal fun prepareSavedQueue(entries: Iterable<SavedEntry>, selected: SavedRef): SavedQueuePlan? {
    val preparation=SavedQueuePreparation()
    var order=0L
    for(entry in entries) {
        preparation.add(entry,order)
        if(order==Long.MAX_VALUE) throw SavedQueueLimit()
        order++
    }
    return preparation.build(selected)
}

/** No MediaItems until [build]; native projection order need not equal catalog order. */
internal class SavedQueuePreparation {
    private data class Kept(val order:Long,val entry:SavedEntry)
    private val kept=ArrayList<Kept>()
    fun add(entry:SavedEntry,order:Long) {
        require(order>=0)
        if(entry.complete) kept+=Kept(order,entry)
    }
    fun build(selected:SavedRef):SavedQueuePlan? {
        kept.sortBy {it.order}
        val start=kept.indexOfFirst {it.entry.ref==selected}
        if(start<0) return null
        return SavedQueuePlan(kept.map {it.entry.mediaItem()},start)
    }
}
