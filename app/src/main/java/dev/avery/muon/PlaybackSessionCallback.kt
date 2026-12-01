package dev.avery.muon

import android.os.Process
import android.os.Bundle
import android.os.Handler
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.session.MediaSession
import androidx.media3.session.SessionCommands
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import androidx.media3.session.SessionError
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.google.common.util.concurrent.MoreExecutors
import com.google.common.util.concurrent.SettableFuture
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/**
 * Only Muon's UI may supply queue items; trusted system controllers operate the existing queue.
 * [admitSaved] reads an index, so it runs on [background].
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PlaybackSessionCallback(
    private val admitSaved: (SavedRef) -> Boolean = { false },
    private val background: Executor = Executor { it.run() },
    private val timing: SavedStartupTiming = SavedStartupTiming.DISABLED,
    private val shufflePlayer: ExoPlayer? = null,
    private val queuePlayer: PlaybackQueuePlayer? = null,
) : MediaSession.Callback {
    override fun onConnectAsync(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
    ): ListenableFuture<MediaSession.ConnectionResult> {
        val result = when {
            ownsQueue(session, controller) -> MediaSession.ConnectionResult.accept(
                MediaSession.ConnectionResult.DEFAULT_SESSION_COMMANDS.buildUpon()
                    .add(REMOVE_QUEUE_ITEM).add(RESTORE_QUEUE_REMOVAL)
                    .add(INSERT_QUEUE_ITEM).add(UNDO_QUEUE_INSERTION).build(),
                MediaSession.ConnectionResult.DEFAULT_PLAYER_COMMANDS,
            )
            controller.uid == Process.myUid() || controller.isTrusted -> MediaSession.ConnectionResult.accept(
                SessionCommands.EMPTY, externalCommands,
            )
            else -> MediaSession.ConnectionResult.reject()
        }
        return Futures.immediateFuture(result)
    }

    override fun onCustomCommand(session: MediaSession, controller: MediaSession.ControllerInfo,
        customCommand: SessionCommand, args: Bundle): ListenableFuture<SessionResult> {
        val action = customCommand.customAction
        val insertionCommand = action == INSERT_QUEUE_ITEM.customAction || action == UNDO_QUEUE_INSERTION.customAction
        if (!insertionCommand && action != REMOVE_QUEUE_ITEM.customAction && action != RESTORE_QUEUE_REMOVAL.customAction)
            return super.onCustomCommand(session, controller, customCommand, args)
        if (!ownsQueue(session, controller)) return Futures.immediateFuture(
            SessionResult(SessionError.ERROR_PERMISSION_DENIED))
        // The session may project a cached timeline for controllers; the queue guard's getters read the
        // native player's actual state.
        val editPlayer = queuePlayer ?: session.player
        if (action == UNDO_QUEUE_INSERTION.customAction) return Futures.immediateFuture(
            SessionResult(if (applyInsertionUndo(editPlayer, args)) SessionResult.RESULT_SUCCESS
                else SessionError.ERROR_INVALID_STATE))
        if (action == INSERT_QUEUE_ITEM.customAction) {
            val insertion = QueueInsertionRequest.fromBundle(args) ?: return Futures.immediateFuture(
                SessionResult(SessionError.ERROR_BAD_VALUE))
            // A single live item is admitted synchronously, so this stays on the player's thread.
            val admitted = onAddMediaItems(session, controller, mutableListOf(insertion.item))
            return Futures.transform(admitted, { items ->
                val item = items?.singleOrNull()
                val exo = shufflePlayer ?: (session.player as? ExoPlayer)
                SessionResult(if (item != null && insertion.applyTo(editPlayer, exo, item))
                    SessionResult.RESULT_SUCCESS else SessionError.ERROR_INVALID_STATE)
            }, MoreExecutors.directExecutor())
        }
        if (action == REMOVE_QUEUE_ITEM.customAction) {
            val removal = QueueRemovalRequest.fromBundle(args) ?: return Futures.immediateFuture(
                SessionResult(SessionError.ERROR_BAD_VALUE))
            val ticket = removal.applyTo(editPlayer) ?: return Futures.immediateFuture(
                SessionResult(SessionError.ERROR_INVALID_STATE))
            return Futures.immediateFuture(SessionResult(SessionResult.RESULT_SUCCESS, ticket))
        }
        val request = QueueRemovalTicket.fromBundle(args) ?: return Futures.immediateFuture(
            SessionResult(SessionError.ERROR_BAD_VALUE))
        val exo = shufflePlayer ?: (session.player as? ExoPlayer) ?: return Futures.immediateFuture(
            SessionResult(SessionError.ERROR_NOT_SUPPORTED))
        if (!request.matches(editPlayer)) return Futures.immediateFuture(
            SessionResult(SessionError.ERROR_INVALID_STATE))
        val admitted = onAddMediaItems(session, controller, mutableListOf(request.item))
        val handler = Handler(editPlayer.applicationLooper)
        return Futures.transform(admitted, { items ->
            val item = items?.singleOrNull()
            SessionResult(if (item != null && request.apply(editPlayer, exo, item))
                SessionResult.RESULT_SUCCESS else SessionError.ERROR_INVALID_STATE)
        }, Executor { work ->
            // Guava propagates a rejection to the result; another exception would leave it pending.
            if (!handler.post(work)) throw RejectedExecutionException("The player's thread has stopped")
        })
    }

    override fun onAddMediaItems(
        session: MediaSession,
        controller: MediaSession.ControllerInfo,
        mediaItems: MutableList<MediaItem>,
    ): ListenableFuture<MutableList<MediaItem>> {
        // Default onSetMediaItems, including legacy play/prepare-from requests, would apply a successful
        // empty list by replacing the queue with nothing.
        if (!ownsQueue(session, controller)) return Futures.immediateFailedFuture(
            UnsupportedOperationException("Only Muon can supply queue items"),
        )
        return try {
            require(playbackInputFits(mediaItems)) { "That queue has too many items or too much metadata" }
            val items = mediaItems.toMutableList()
            val saved = LinkedHashSet<SavedRef>()
            items.forEach { item ->
                val uri = requireNotNull(item.localConfiguration?.uri)
                if (uri.scheme == SAVED_SCHEME) {
                    val ref = requireNotNull(SavedRef.parse(uri.toString())) { "Not a saved copy Muon made" }
                    require(item.mediaId == ref.handle)
                    saved += ref
                    return@forEach
                }
                val endpoint = ServerEndpoint.parse("${uri.scheme}://${uri.encodedAuthority}")
                require(uri.toString().startsWith(endpoint.origin + "/api1/file/"))
                require(uri.path.orEmpty().matches(Regex("/api1/file/[0-9]+")))
                require(uri.query == null && uri.fragment == null)
            }
            if (saved.isEmpty()) return Futures.immediateFuture(items)
            check(savedAdmissionPending.compareAndSet(false, true)) {
                "Muon is checking another saved queue. Retry after it finishes"
            }
            val admitted = SettableFuture.create<MutableList<MediaItem>>()
            val measured = timing.begin(SavedStartupTiming.Phase.ADMISSION)
            try {
                background.execute {
                    var outcome = SavedStartupTiming.Outcome.CANCELLED
                    try {
                        if (admitted.isCancelled) return@execute
                        for (ref in saved) {
                            if (admitted.isCancelled) return@execute
                            require(admitSaved(ref)) { "That saved copy isn't here any more" }
                        }
                        admitted.set(items)
                        outcome = SavedStartupTiming.Outcome.OK
                    } catch (e: Exception) { outcome = SavedStartupTiming.Outcome.FAILED; admitted.setException(e) }
                    finally { timing.end(measured, outcome); savedAdmissionPending.set(false) }
                }
            } catch (e: Exception) {
                timing.end(measured, SavedStartupTiming.Outcome.FAILED)
                savedAdmissionPending.set(false)
                admitted.setException(e)
            }
            admitted
        } catch (e: Exception) { Futures.immediateFailedFuture(e) }
    }

    /**
     * A notification controller runs under our UID, but its grants also reach platform controls, even
     * after Media3 resolves System UI to it. UID is the identity check; the classifier only narrows it.
     */
    private fun ownsQueue(session: MediaSession, controller: MediaSession.ControllerInfo): Boolean =
        controller.uid == Process.myUid() && !session.isMediaNotificationController(controller)

    private companion object {
        // Static: service replacement must not bypass the bound, and the old executor's work can outlive
        // its callback. Release only on actual worker exit or pre-submission rejection.
        private val savedAdmissionPending = java.util.concurrent.atomic.AtomicBoolean()
        // An allowlist keeps future Media3 commands from expanding external capabilities. Volume,
        // configuration and queue edits stay with Muon's UI; system media-volume buttons do not need these
        // session player-volume setters. COMMAND_GET_TRACKS is omitted because raw track labels/codec
        // initialization can make remote bundles oversized (#738); GET_METADATA still supplies song text.
        val externalCommands = Player.Commands.Builder().addAll(
            Player.COMMAND_PLAY_PAUSE,
            Player.COMMAND_PREPARE,
            Player.COMMAND_STOP,
            Player.COMMAND_SEEK_TO_DEFAULT_POSITION,
            Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_PREVIOUS,
            Player.COMMAND_SEEK_TO_NEXT_MEDIA_ITEM,
            Player.COMMAND_SEEK_TO_NEXT,
            Player.COMMAND_SEEK_TO_MEDIA_ITEM,
            Player.COMMAND_SEEK_BACK,
            Player.COMMAND_SEEK_FORWARD,
            Player.COMMAND_SET_SHUFFLE_MODE,
            Player.COMMAND_SET_REPEAT_MODE,
            Player.COMMAND_GET_CURRENT_MEDIA_ITEM,
            Player.COMMAND_GET_TIMELINE,
            Player.COMMAND_GET_METADATA,
            Player.COMMAND_GET_AUDIO_ATTRIBUTES,
            Player.COMMAND_GET_VOLUME,
            Player.COMMAND_GET_DEVICE_VOLUME,
        ).build()
    }
}
