@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest

internal const val DOWNLOAD_COMMAND_COUNT = 128
internal const val DOWNLOAD_REMOVAL_COUNT = 4
internal const val DOWNLOAD_REQUEST_BYTES = 4L * 1024 * 1024
internal const val SAVE_WINDOW_COUNT = 32
internal const val SAVE_REFILL_THRESHOLD = 8
internal const val SAVE_MAX_CONSECUTIVE_FAILURES = 8
internal const val DOWNLOAD_REMOVAL_BATCH_MAX = 50_000
internal const val DOWNLOAD_REMOVAL_BATCH_BYTES = 32L * 1024 * 1024

/**
 * Main-thread admission before Media3 queues a command. Keep only counters, not requests or IDs.
 * A reservation lasts until the manager is idle: its application-thread list can lag queued work,
 * so a terminal callback alone cannot reclaim room. Idle reconciliation includes STOPPED requests.
 * Removal reservations are separately capped: Media3 maxParallelDownloads does not cap removers.
 * Pending commands are capped separately, so removing a resident row can free a full budget.
 * Repeated Adds are charged independently; a rehydrated old request is charged as well
 * as an Add's new payload. This conservatively covers merge/Remove retention without clipping data.
 */
internal class DownloadCommandBudget(private val capacity: Int = DOWNLOAD_COMMAND_COUNT,
    private val maximum: Long = DOWNLOAD_REQUEST_BYTES,
    private val removalCapacity: Int = DOWNLOAD_REMOVAL_COUNT) {
    init { require(capacity >= 0 && maximum >= 0 && removalCapacity >= 0) }
    private var seeded = false
    private var count = 0
    private var commands = 0
    private var removals = 0
    private var bytes = 0L

    fun admit(manager: DownloadManager, incoming: DownloadRequest?, previous: DownloadRequest?): Boolean {
        if (!manager.isInitialized) return false
        if (!seeded || manager.isIdle) {
            count = 0
            commands = 0
            removals = 0
            bytes = 0
            for (download in manager.currentDownloads) {
                count = (count + 1).coerceAtMost(capacity)
                if (download.state == Download.STATE_REMOVING || download.state == Download.STATE_RESTARTING)
                    removals = (removals + 1).coerceAtMost(removalCapacity)
                bytes = (bytes + requestBytes(download.request)).coerceAtMost(maximum)
            }
            seeded = true
        }
        if (commands >= capacity || (incoming != null && !commandFits(incoming))) return false
        if (incoming == null && removals >= removalCapacity) return false
        val id = incoming?.id ?: previous?.id
        val resident = manager.currentDownloads.any { it.request.id == id }
        val newRow = !resident && (incoming != null || previous != null)
        if (newRow && count >= capacity) return false
        val cost = (incoming?.let(::requestBytes) ?: 0L) +
            (if (!resident) previous?.let(::requestBytes) ?: 0L else 0L)
        if (cost > maximum - bytes) return false
        if (newRow) count++
        commands++
        if (incoming == null) removals++
        bytes += cost
        return true
    }

    /** Reclaims capacity on main when Media3 removes a completed or failed download from [DownloadManager.currentDownloads]. */
    fun onDownloadSettled(manager: DownloadManager, download: Download) {
        if (!seeded) return
        if (download.state != Download.STATE_COMPLETED && download.state != Download.STATE_FAILED) return
        count = maxOf(count - 1, manager.currentDownloads.size).coerceAtMost(capacity)
        if (commands > 0) commands--
        bytes = (bytes - requestBytes(download.request)).coerceAtLeast(0L)
    }

    /** Reclaims capacity on main when Media3 finishes removing a download. */
    fun onDownloadRemoved(manager: DownloadManager, download: Download) {
        if (!seeded) return
        count = maxOf(count - 1, manager.currentDownloads.size).coerceAtMost(capacity)
        if (commands > 0) commands--
        if (removals > 0) removals--
        bytes = (bytes - requestBytes(download.request)).coerceAtLeast(0L)
    }
}
