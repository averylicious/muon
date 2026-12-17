package dev.avery.muon

import androidx.compose.runtime.*
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.session.MediaController
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest

/**
 * The moving position is deliberately excluded: this is compared for equality on every event, so
 * screens that do not show a clock are not recomposed while a track plays.
 */
@Immutable
internal data class PlaybackUi(val item: MediaItem? = null, val playing: Boolean = false,
    val duration: Long = 0, val seekable: Boolean = false,
    val buffering: Boolean = false, val error: String? = null, val previous: Boolean = false,
    val next: Boolean = false, val shuffle: Boolean = false,
    @Player.RepeatMode val repeatMode: Int = Player.REPEAT_MODE_OFF,
    /**
     * Previous restarts the song, or goes to the one before when the song has only just begun (Media3's
     * `seekToPrevious`). Swipes need [previous] instead: they show the song before and never restart.
     */
    val previousOrRestart: Boolean = false,
    // MediaItem.equals ignores Bundle extras; without this, switching between duplicate occurrences
    // of the same song would not recompose list highlights.
    val occurrenceKey: String? = null,
    val stalled: Boolean = false) {
    val moving: Boolean get() = playing && !stalled
}

/** Equal across Play and Pause: its play fields always read false. */
internal fun PlaybackUi.withoutPlayState(): PlaybackUi = copy(playing = false, stalled = false)

/** So the brief stall of an ordinary seek or skip does not flicker buffering UI. */
internal const val BUFFERING_SHOW_DELAY_MS = 300L

/**
 * Play/pause intent matching Media3's `!Util.shouldShowPlayButton`: stays true through brief seeks
 * in `STATE_BUFFERING` so transport buttons stay steady while tapping still cancels buffering.
 */
internal fun playbackActive(playWhenReady: Boolean, @Player.State playbackState: Int,
    @Player.PlaybackSuppressionReason suppressionReason: Int): Boolean =
    playWhenReady && playbackState != Player.STATE_IDLE && playbackState != Player.STATE_ENDED &&
        suppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_NONE

@Stable
internal class PlaybackState {
    var ui by mutableStateOf(PlaybackUi())
    var position by mutableLongStateOf(0L)
    /** Whether sound is coming out now (Media3's isPlaying), apart from [ui] so its change alone recomposes nothing. */
    var sounding by mutableStateOf(false)
    /**
     * Bumped when the queue, its order or what the player will accept changes, never by the ticker.
     * Replacing a queue with one of the same length, or toggling shuffle, changes the next cover without
     * changing the media ID, the index or the count.
     */
    var revision by mutableIntStateOf(0)
}

/**
 * No controller means "not known yet" (a rotation or a restored process), never "nothing is playing";
 * closing on that would throw away the user's place.
 */
internal fun overlayShouldClose(controllerAttached: Boolean, hasCurrentItem: Boolean): Boolean =
    controllerAttached && !hasCurrentItem

/**
 * Media3's Binder serialization turns non-string-constructible causes (such as `ParserException` and
 * `Loader.UnexpectedLoaderException`) into `RemoteException`, so they are recognised here by error
 * code and message as well as by type in [friendlyError].
 */
internal fun playbackErrorMessage(error: PlaybackException): String {
    val detail = when {
        error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_MALFORMED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_CONTAINER_UNSUPPORTED ||
            error.errorCode == PlaybackException.ERROR_CODE_PARSING_MANIFEST_UNSUPPORTED -> UNREADABLE_AUDIO_FILE
        error.errorCode == PlaybackException.ERROR_CODE_IO_UNSPECIFIED &&
            error.cause?.message?.startsWith("Unexpected ") == true -> UNREADABLE_AUDIO_FILE
        else -> error.cause?.let(::friendlyError) ?: error.message
    }
    return "${error.errorCodeName}: $detail"
}

@Composable
internal fun rememberPlayback(player: MediaController?): PlaybackState {
    val state = remember { PlaybackState() }
    DisposableEffect(player) {
        fun update() {
            val item = player?.currentMediaItem
            val buffering = player?.playbackState == Player.STATE_BUFFERING
            val keepStalled = state.ui.stalled && buffering && item?.mediaId == state.ui.item?.mediaId
            state.ui = if (player == null) PlaybackUi() else PlaybackUi(item,
                playbackActive(player.playWhenReady, player.playbackState, player.playbackSuppressionReason),
                player.duration.coerceAtLeast(0),
                player.isCurrentMediaItemSeekable, buffering,
                player.playerError?.let(::playbackErrorMessage),
                player.hasPreviousMediaItem(), player.hasNextMediaItem(), player.shuffleModeEnabled,
                player.repeatMode, player.isCommandAvailable(Player.COMMAND_SEEK_TO_PREVIOUS),
                item?.let(::queueOccurrenceKey), keepStalled)
            state.sounding = player?.isPlaying == true
            state.position = player?.currentPosition?.coerceAtLeast(0) ?: 0L
        }
        val listener = object : Player.Listener {
            override fun onEvents(p: Player, events: Player.Events) {
                update()
                if (events.containsAny(Player.EVENT_TIMELINE_CHANGED, Player.EVENT_MEDIA_ITEM_TRANSITION,
                        Player.EVENT_SHUFFLE_MODE_ENABLED_CHANGED, Player.EVENT_REPEAT_MODE_CHANGED,
                        Player.EVENT_AVAILABLE_COMMANDS_CHANGED)) {
                    state.revision++
                }
            }
        }
        player?.addListener(listener); update()
        onDispose { player?.removeListener(listener) }
    }
    // The effects read ui themselves: this function has no recomposition scope of its own, so a read here
    // would recompose the whole caller on every Play and Pause.
    LaunchedEffect(player) {
        if (player == null) return@LaunchedEffect
        snapshotFlow { state.sounding }.collectLatest { sounding ->
            if (!sounding) return@collectLatest
            // In the background the released controller stays published (MainActivity.onStop) and would answer
            // 0 for the position on every tick.
            while (player.isConnected) {
                state.position = player.currentPosition.coerceAtLeast(0)
                delay(POSITION_TICK_MS)
            }
        }
    }
    LaunchedEffect(state) {
        snapshotFlow { state.ui.item?.mediaId to state.ui.buffering }.collectLatest { (_, buffering) ->
            if (!buffering) {
                if (state.ui.stalled) state.ui = state.ui.copy(stalled = false)
                return@collectLatest
            }
            delay(BUFFERING_SHOW_DELAY_MS)
            if (state.ui.buffering) state.ui = state.ui.copy(stalled = true)
        }
    }
    return state
}
