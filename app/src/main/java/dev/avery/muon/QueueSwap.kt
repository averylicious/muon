@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import android.os.Bundle
import android.os.Handler
import android.os.Looper
import androidx.media3.common.BundleListRetriever
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaLibraryInfo
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import java.util.UUID
import java.util.concurrent.Executor

internal val SWAP_QUEUE_ITEMS = SessionCommand("dev.avery.muon.SWAP_QUEUE_ITEMS", Bundle.EMPTY)

private const val MAX_SWAP_MEDIA_ID_LENGTH = 16 * 1024

internal class QueueSwapTarget(
    val occurrenceKey: String,
    val expectedMediaId: String,
    val replacement: MediaItem,
)

internal class QueueSwapOutcome(
    val appliedKeys: Set<String>,
    private val applied: BooleanArray,
    val currentSwitched: Boolean,
    val skippedCurrentKey: String?,
) {
    fun toBundle(): Bundle = Bundle().apply {
        putBooleanArray(APPLIED, applied.clone())
        putBoolean(CURRENT_SWITCHED, currentSwitched)
        skippedCurrentKey?.let { putString(SKIPPED_CURRENT_KEY, it) }
    }

    companion object {
        private const val APPLIED = "applied"
        private const val CURRENT_SWITCHED = "currentSwitched"
        private const val SKIPPED_CURRENT_KEY = "skippedCurrentKey"

        fun fromBundle(bundle: Bundle, targets: List<QueueSwapTarget>): QueueSwapOutcome? = runCatching {
            val applied = requireNotNull(bundle.getBooleanArray(APPLIED)).clone()
            require(applied.size == targets.size)
            val currentSwitched = bundle.getBoolean(CURRENT_SWITCHED, false)
            val skippedCurrentKey = bundle.getString(SKIPPED_CURRENT_KEY)?.also {
                require(UUID.fromString(it).toString() == it)
            }
            val keys = HashSet<String>()
            for (i in targets.indices) if (applied[i]) keys += targets[i].occurrenceKey
            QueueSwapOutcome(keys, applied, currentSwitched, skippedCurrentKey)
        }.getOrNull()
    }
}

/**
 * Replaces queued items on the service's own player in one session command so [MediaController]
 * never masks the timeline with an unshuffled order while replacements are pending. Uses
 * [BundleListRetriever] so long queues with full metadata stay within Binder transaction limits.
 */
internal class QueueSwapRequest private constructor(
    private val targets: List<QueueSwapTarget>,
    private val restartCurrent: Boolean,
    private val anchorOccurrenceKey: String?,
    private val anchorPositionMs: Long,
) {
    fun replacementItems(): MutableList<MediaItem> =
        ArrayList<MediaItem>(targets.size).apply { targets.forEach { add(it.replacement) } }

    fun targetKeys(): Set<String> = targets.mapTo(HashSet(targets.size)) { it.occurrenceKey }

    fun toBundle(): Bundle {
        val entries = ArrayList<Bundle>(targets.size)
        for (target in targets) {
            entries += Bundle().apply {
                putString(ENTRY_KEY, target.occurrenceKey)
                putString(ENTRY_EXPECTED_ID, target.expectedMediaId)
                putBundle(
                    ENTRY_ITEM,
                    target.replacement.toBundleIncludeLocalConfiguration(MediaLibraryInfo.INTERFACE_VERSION),
                )
            }
        }
        return Bundle().apply {
            putBinder(ENTRIES, BundleListRetriever(entries))
            putBoolean(RESTART_CURRENT, restartCurrent)
            anchorOccurrenceKey?.let { putString(ANCHOR_KEY, it) }
            putLong(ANCHOR_POSITION_MS, anchorPositionMs)
        }
    }

    /** Sends over [SWAP_QUEUE_ITEMS] for a controller, or applies directly on a local player. */
    fun sendOrApply(player: Player): ListenableFuture<QueueSwapOutcome?> {
        if (player is MediaController) {
            if (!player.isConnected || !player.availableSessionCommands.contains(SWAP_QUEUE_ITEMS)) {
                return Futures.immediateFuture(null)
            }
            return Futures.transform(
                player.sendCustomCommand(SWAP_QUEUE_ITEMS, toBundle()),
                { result ->
                    if (result?.resultCode != SessionResult.RESULT_SUCCESS) null
                    else QueueSwapOutcome.fromBundle(result.extras, targets)
                },
                MoreExecutors.directExecutor(),
            )
        }
        return Futures.immediateFuture(applyTo(player, replacementItems()))
    }

    /**
     * Runs on the player's application thread after every item in [admitted] has passed admission.
     * Matches live rows by occurrence key so removals or moves in between never overwrite another
     * song; returns null without mutating when no target matches or a target key is duplicated.
     */
    fun applyTo(player: Player, admitted: List<MediaItem>): QueueSwapOutcome? {
        if (!player.isCommandAvailable(Player.COMMAND_CHANGE_MEDIA_ITEMS)) return null
        if (admitted.size != targets.size) return null
        val count = player.mediaItemCount
        if (count == 0) return null
        val indexByKey = HashMap<String, Int>(count)
        val duplicatedKeys = HashSet<String>()
        for (i in 0 until count) {
            val key = queueOccurrenceKey(player.getMediaItemAt(i)) ?: continue
            if (indexByKey.put(key, i) != null) duplicatedKeys += key
        }
        val currentIdx = player.currentMediaItemIndex
        val resolved = LinkedHashMap<Int, MediaItem>()
        val applied = BooleanArray(targets.size)
        val appliedKeys = HashSet<String>()
        var skippedCurrentKey: String? = null
        for (i in targets.indices) {
            val target = targets[i]
            if (target.occurrenceKey in duplicatedKeys) return null
            val index = indexByKey[target.occurrenceKey] ?: continue
            val queued = player.getMediaItemAt(index)
            if (queued.mediaId != target.expectedMediaId) continue
            if (!restartCurrent && index == currentIdx) {
                skippedCurrentKey = target.occurrenceKey
                continue
            }
            resolved[index] = admitted[i]
            applied[i] = true
            appliedKeys += target.occurrenceKey
        }
        if (resolved.isEmpty()) {
            // Only the playing song remained to restore; nothing changed, keep it for the next track.
            return if (skippedCurrentKey != null) {
                QueueSwapOutcome(emptySet(), applied, currentSwitched = false, skippedCurrentKey)
            } else null
        }
        var currentSwitched = false
        val currentReplacement = if (restartCurrent) resolved[currentIdx] else null
        if (currentReplacement != null) {
            // Switch and restart the playing item first so ExoPlayer's playback thread begins
            // preparing it before the remaining batches are built on the application thread.
            val currentKey = queueOccurrenceKey(player.getMediaItemAt(currentIdx))
            val seekPosMs = if (currentKey == anchorOccurrenceKey) {
                anchorPositionMs
            } else {
                player.currentPosition.coerceAtLeast(0L)
            }
            player.replaceMediaItem(currentIdx, currentReplacement)
            // Even to 0: with shuffle on, replacing the queue's last song makes Media3 move on to another one.
            player.seekTo(currentIdx, seekPosMs)
            player.prepare()
            player.play()
            currentSwitched = true
        }
        applyQueueReplacementBatches(
            player,
            batchQueueReplacements(resolved, excludeIndex = if (currentSwitched) currentIdx else -1),
        )
        return QueueSwapOutcome(appliedKeys, applied, currentSwitched, skippedCurrentKey)
    }

    companion object {
        private const val ENTRIES = "entries"
        private const val ENTRY_KEY = "key"
        private const val ENTRY_EXPECTED_ID = "expectedId"
        private const val ENTRY_ITEM = "item"
        private const val RESTART_CURRENT = "restartCurrent"
        private const val ANCHOR_KEY = "anchorKey"
        private const val ANCHOR_POSITION_MS = "anchorPositionMs"

        fun capture(
            player: Player,
            replacements: Map<Int, MediaItem>,
            restartCurrent: Boolean,
            anchorIndex: Int,
            anchorPositionMs: Long,
        ): QueueSwapRequest? {
            if (replacements.isEmpty()) return null
            val count = player.mediaItemCount
            val seenKeys = HashSet<String>(replacements.size)
            val targets = ArrayList<QueueSwapTarget>(replacements.size)
            for (index in replacements.keys.sorted()) {
                if (index !in 0 until count) return null
                val queued = player.getMediaItemAt(index)
                val key = queueOccurrenceKey(queued) ?: return null
                if (!seenKeys.add(key)) return null
                targets += QueueSwapTarget(key, queued.mediaId, replacements.getValue(index))
            }
            val anchorKey = if (anchorIndex in 0 until count) {
                queueOccurrenceKey(player.getMediaItemAt(anchorIndex))
            } else null
            return QueueSwapRequest(targets, restartCurrent, anchorKey, anchorPositionMs.coerceAtLeast(0L))
        }

        fun fromBundle(args: Bundle): QueueSwapRequest? = runCatching {
            val binder = requireNotNull(args.getBinder(ENTRIES))
            val rawEntries = BundleListRetriever.getList(binder)
            require(rawEntries.isNotEmpty())
            val seenKeys = HashSet<String>(rawEntries.size)
            val targets = ArrayList<QueueSwapTarget>(rawEntries.size)
            for (entry in rawEntries) {
                val key = requireNotNull(entry.getString(ENTRY_KEY))
                require(UUID.fromString(key).toString() == key && seenKeys.add(key))
                val expectedId = requireNotNull(entry.getString(ENTRY_EXPECTED_ID))
                require(expectedId.isNotEmpty() && expectedId.length <= MAX_SWAP_MEDIA_ID_LENGTH)
                val item = MediaItem.fromBundle(
                    requireNotNull(entry.getBundle(ENTRY_ITEM)),
                    MediaLibraryInfo.INTERFACE_VERSION,
                )
                targets += QueueSwapTarget(key, expectedId, item)
            }
            val restartCurrent = args.getBoolean(RESTART_CURRENT, false)
            val anchorKey = args.getString(ANCHOR_KEY)?.also {
                require(UUID.fromString(it).toString() == it)
            }
            val anchorPositionMs = args.getLong(ANCHOR_POSITION_MS, 0L)
            require(anchorPositionMs >= 0L)
            QueueSwapRequest(targets, restartCurrent, anchorKey, anchorPositionMs)
        }.getOrNull()
    }
}

// MediaControllerImplBase.setFutureResult completes session-command futures off the application looper.
internal fun applicationExecutor(player: Player): Executor {
    val looper = player.applicationLooper
    val handler = Handler(looper)
    return Executor { work ->
        if (Looper.myLooper() == looper) work.run() else handler.post(work)
    }
}
