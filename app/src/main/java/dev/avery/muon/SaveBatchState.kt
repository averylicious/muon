@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.exoplayer.offline.Download

/** How long Save copies shows its check once a batch has finished. */
internal const val SAVE_BATCH_DONE_MS = 1_500L

/**
 * One Save copies batch from a page ([sourceKey], as in "album:…"), counted only by the request IDs this
 * process had accepted for it, never by matching live track IDs to saved copies. [delivering] while the
 * save delivery is still confirming requests, so a batch can't finish before all of them are counted.
 */
internal data class ActiveSaveBatch(val sourceKey: String, val requestIds: Set<String> = emptySet(),
    val settled: Set<String> = emptySet(), val delivering: Boolean = true, val plannedTotal: Int = 0) {
    val totalCount: Int get() = if (delivering) maxOf(plannedTotal, requestIds.size) else requestIds.size
    val doneCount: Int get() = settled.size
    val justFinished: Boolean get() = !delivering && totalCount > 0 && doneCount >= totalCount
    val active: Boolean get() = totalCount > 0 && !justFinished
    val progress: Float get() = if (totalCount == 0) 0f else doneCount.toFloat() / totalCount
}

/** Completed, failed or stopped: the download won't move on its own. */
internal fun saveSettled(state: Int): Boolean =
    state == Download.STATE_COMPLETED || state == Download.STATE_FAILED || state == Download.STATE_STOPPED

/** One batch at a time: a save from another page replaces it, another from the same page joins it. */
internal class SaveBatchTracker(private val publish: (ActiveSaveBatch?) -> Unit = {}) {
    var batch: ActiveSaveBatch? = null
        private set(value) { field = value; publish(value) }

    fun started(sourceKey: String, plannedTotal: Int) {
        if (plannedTotal <= 0) return
        val current = batch
        batch = if (current != null && current.sourceKey == sourceKey && !current.justFinished)
            current.copy(plannedTotal = current.plannedTotal + plannedTotal, delivering = true)
        else ActiveSaveBatch(sourceKey, delivering = true, plannedTotal = plannedTotal)
    }

    fun accepted(sourceKey: String, requestId: String) {
        val current = batch
        batch = if (current != null && current.sourceKey == sourceKey && !current.justFinished)
            current.copy(requestIds = current.requestIds + requestId, delivering = true)
        else ActiveSaveBatch(sourceKey, setOf(requestId))
    }

    fun delivered(sourceKey: String) {
        val current = batch ?: return
        if (current.sourceKey != sourceKey || !current.delivering) return
        batch = if (current.requestIds.isEmpty()) null else current.copy(delivering = false)
    }

    /** A download that settled or was removed. */
    fun settled(requestId: String) {
        val current = batch ?: return
        if (requestId in current.requestIds && requestId !in current.settled)
            batch = current.copy(settled = current.settled + requestId)
    }

    /** Only the batch that finished: a newer one started meanwhile stays. */
    fun clear(finished: ActiveSaveBatch) { if (batch === finished) batch = null }
}

/**
 * The floating "Saving X of Y" pill stands in for the page's own Save copies button only while that
 * button is off screen, and never on On this device, which shows each save itself.
 */
internal fun showGlobalPill(batchActive: Boolean, contextualVisible: Boolean, onSavedScreen: Boolean): Boolean =
    batchActive && !contextualVisible && !onSavedScreen

/** Compose state for [SaveBatchTracker] and the on-screen controls the pill gives way to. Main thread only. */
internal object SaveBatches {
    var batch by mutableStateOf<ActiveSaveBatch?>(null)
        private set
    private val tracker = SaveBatchTracker { batch = it }
    // Keyed by a token each composable remembers, so two pages composed during a transition don't clash.
    private val saveButtons = mutableStateMapOf<Any, String>()
    private val pageToolbars = mutableStateMapOf<Any, Boolean>()

    fun started(sourceKey: String, plannedTotal: Int) = tracker.started(sourceKey, plannedTotal)
    fun accepted(sourceKey: String, requestId: String) = tracker.accepted(sourceKey, requestId)
    fun delivered(sourceKey: String) = tracker.delivered(sourceKey)
    fun settled(requestId: String) = tracker.settled(requestId)
    fun clear(finished: ActiveSaveBatch) = tracker.clear(finished)

    /** [sourceKey] null when that button is gone or mostly off screen. */
    fun saveButtonShown(token: Any, sourceKey: String?) {
        if (sourceKey == null) saveButtons.remove(token) else if (saveButtons[token] != sourceKey) saveButtons[token] = sourceKey
    }

    fun saveButtonVisible(sourceKey: String): Boolean = saveButtons.containsValue(sourceKey)

    fun pageToolbarShown(token: Any, shown: Boolean) {
        if (shown) pageToolbars[token] = true else pageToolbars.remove(token)
    }

    val anyPageToolbar: Boolean get() = pageToolbars.isNotEmpty()
}
