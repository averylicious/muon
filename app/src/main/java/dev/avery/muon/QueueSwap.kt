@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import android.os.Binder
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.util.concurrent.Executor
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

internal val SWAP_QUEUE_ITEMS = SessionCommand("dev.avery.muon.SWAP_QUEUE_ITEMS", Bundle.EMPTY)
private const val SWAP_BINDER = "swap"

internal class QueueSwapTarget(val occurrenceKey: String, val expectedMediaId: String, val replacement: MediaItem)

/** Passed in-process by Binder reference: [PlaybackSessionCallback] only admits Muon's own UID. */
internal class QueueSwapOutcome(val appliedKeys: Set<String>, val currentSwitched: Boolean) : Binder() {
    fun toBundle() = Bundle().apply { putBinder(SWAP_BINDER, this@QueueSwapOutcome) }
    companion object {
        fun fromBundle(bundle: Bundle) = bundle.getBinder(SWAP_BINDER) as? QueueSwapOutcome
    }
}

/**
 * Replaces queued items on the service's own player in one session command so [MediaController]
 * never masks the timeline with an unshuffled order while replacements are pending. Passed
 * in-process by Binder reference to avoid parceling long queues on the main thread.
 */
internal class QueueSwapRequest private constructor(
    val targets: List<QueueSwapTarget>,
    private val restartCurrent: Boolean,
    private val anchorOccurrenceKey: String?,
    private val anchorPositionMs: Long,
    private val onlyIfPlaying: Boolean,
) : Binder() {
    fun toBundle() = Bundle().apply { putBinder(SWAP_BINDER, this@QueueSwapRequest) }

    /** Sends over [SWAP_QUEUE_ITEMS] for a controller, or applies directly on a local player. */
    fun sendOrApply(player: Player): ListenableFuture<QueueSwapOutcome?> {
        if (player !is MediaController) return Futures.immediateFuture(applyTo(player, admittedSaved = null))
        if (!player.isConnected || !player.availableSessionCommands.contains(SWAP_QUEUE_ITEMS)) {
            return Futures.immediateFuture(null)
        }
        return Futures.transform(player.sendCustomCommand(SWAP_QUEUE_ITEMS, toBundle()), { result ->
            if (result?.resultCode != SessionResult.RESULT_SUCCESS) null
            else QueueSwapOutcome.fromBundle(result.extras)
        }, MoreExecutors.directExecutor())
    }

    /**
     * Runs on the player's application thread after URI checks and (when [admittedSaved] is non-null)
     * saved-copy admission. Unadmitted non-playing copies are left out; if the playing song's own
     * copy is not admitted, returns null without mutating.
     */
    fun applyTo(player: Player, admittedSaved: Set<SavedRef>?): QueueSwapOutcome? {
        if (!player.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) return null
        if (onlyIfPlaying && !player.playWhenReady) return null
        val count = player.mediaItemCount
        if (count == 0) return null
        val indexByKey = HashMap<String, Int>(count)
        for (i in 0 until count) queueOccurrenceKey(player.getMediaItemAt(i))?.let { indexByKey[it] = i }
        val currentIdx = player.currentMediaItemIndex
        val resolved = LinkedHashMap<Int, MediaItem>()
        val appliedKeys = HashSet<String>()
        for (target in targets) {
            val index = indexByKey[target.occurrenceKey] ?: continue
            if (player.getMediaItemAt(index).mediaId != target.expectedMediaId) continue
            if (!restartCurrent && index == currentIdx) continue
            val savedRef = SavedRef.parse(target.replacement.mediaId)
            if (admittedSaved != null && savedRef != null && savedRef !in admittedSaved) {
                if (restartCurrent && index == currentIdx) return null
                continue
            }
            resolved[index] = target.replacement
            appliedKeys += target.occurrenceKey
        }
        if (resolved.isEmpty()) return null
        val currentReplacement = if (restartCurrent) resolved[currentIdx] else null
        if (currentReplacement != null) {
            // Switch and restart the playing item first so ExoPlayer's playback thread begins
            // preparing it before the remaining batches are built on the application thread.
            val currentKey = queueOccurrenceKey(player.getMediaItemAt(currentIdx))
            val seekPosMs = if (currentKey == anchorOccurrenceKey) anchorPositionMs else player.currentPosition.coerceAtLeast(0L)
            player.replaceMediaItem(currentIdx, currentReplacement)
            // Even to 0: with shuffle on, replacing the queue's last song makes Media3 move on to another one.
            player.seekTo(currentIdx, seekPosMs)
            player.prepare()
            player.play()
        }
        val currentSwitched = currentReplacement != null
        applyQueueReplacementBatches(
            player,
            batchQueueReplacements(resolved, excludeIndex = if (currentSwitched) currentIdx else -1),
        )
        return QueueSwapOutcome(appliedKeys, currentSwitched)
    }

    companion object {
        fun capture(
            player: Player,
            replacements: Map<Int, MediaItem>,
            restartCurrent: Boolean,
            anchorIndex: Int,
            anchorPositionMs: Long,
            onlyIfPlaying: Boolean = false,
        ): QueueSwapRequest? {
            if (replacements.isEmpty()) return null
            val count = player.mediaItemCount
            val targets = ArrayList<QueueSwapTarget>(replacements.size)
            for (index in replacements.keys.sorted()) {
                if (index !in 0 until count) return null
                val queued = player.getMediaItemAt(index)
                val key = queueOccurrenceKey(queued) ?: return null
                targets += QueueSwapTarget(key, queued.mediaId, replacements.getValue(index))
            }
            val anchorKey = if (anchorIndex in 0 until count) queueOccurrenceKey(player.getMediaItemAt(anchorIndex)) else null
            return QueueSwapRequest(targets, restartCurrent, anchorKey, anchorPositionMs.coerceAtLeast(0L), onlyIfPlaying)
        }

        fun fromBundle(args: Bundle) = args.getBinder(SWAP_BINDER) as? QueueSwapRequest
    }
}

// MediaControllerImplBase.setFutureResult completes session-command futures off the application looper.
internal fun applicationExecutor(player: Player): Executor {
    val looper = player.applicationLooper
    val handler = Handler(looper)
    return Executor { work -> if (Looper.myLooper() == looper) work.run() else handler.post(work) }
}

internal suspend fun ListenableFuture<QueueSwapOutcome?>.awaitOutcome(): QueueSwapOutcome? =
    suspendCancellableCoroutine { continuation ->
        addListener({ continuation.resume(runCatching { get() }.getOrNull()) }, MoreExecutors.directExecutor())
        continuation.invokeOnCancellation { cancel(false) }
    }
