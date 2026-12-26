package dev.avery.muon

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.ui.platform.LocalContext
import androidx.media3.session.MediaController
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Stable
internal class PlaybackActions(
    val startQueue: (list: List<TauonTrack>, track: TauonTrack, sourceKey: String, selectedIndex: Int?) -> Unit,
    val playAll: (list: List<TauonTrack>, shuffle: Boolean, sourceKey: String) -> Unit,
    val playSaved: (shown: List<SavedEntry>, entry: SavedEntry) -> Unit,
    val playAllSaved: (shown: List<SavedEntry>, shuffle: Boolean) -> Unit,
    val removeSaved: (SavedEntry) -> Unit,
    val retryBlockerFor: (from: String?) -> String?,
    val retrySaved: (List<SavedEntry>) -> Unit,
    val queueSong: (track: TauonTrack, next: Boolean) -> Unit,
    val queueFromSwipe: (track: TauonTrack, next: Boolean) -> Unit,
)

@Composable
internal fun rememberPlaybackActions(
    model: LibraryModel,
    player: MediaController?,
    all: List<TauonTrack>,
    queueNotices: QueueNotices,
): PlaybackActions {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    // Callbacks read these, not the parameters: the compiler memoizes `::` references and can miss what
    // they capture (through `?.let(::f)`, say), so a copy made before the player connected may be called.
    val currentPlayer by rememberUpdatedState(player)
    val currentAll by rememberUpdatedState(all)

    fun startQueue(list: List<TauonTrack>, track: TauonTrack, sourceKey: String, selectedIndex: Int? = null) {
        val endpoint = model.endpoint ?: return
        val original = currentPlayer ?: return
        val plan = prepareLiveQueue(list, endpoint, track.id, selectedIndex = selectedIndex) ?: return
        model.activeQueueOrigin = LiveQueueOrigin.from(sourceKey, list, plan)
        original.setMediaItems(plan.items, plan.startIndex, 0L)
        original.prepare(); original.play()
    }

    // An album's Play and Shuffle.
    fun playAll(list: List<TauonTrack>, shuffle: Boolean, sourceKey: String) {
        val endpoint = model.endpoint ?: return
        val original = currentPlayer ?: return
        val plan = prepareLiveQueue(list, endpoint) ?: return
        model.activeQueueOrigin = LiveQueueOrigin.from(sourceKey, list, plan)
        original.shuffleModeEnabled = shuffle
        original.setMediaItems(plan.items, if (shuffle) plan.items.indices.random() else 0, 0L)
        original.prepare(); original.play()
    }

    // Saved copies play from their own list, each by its exact handle, cache-only; the queue is the
    // complete copies in the order shown, starting from the one chosen.
    fun applySavedQueue(plan: SavedQueuePlan) {
        val original = currentPlayer ?: return
        model.activeQueueOrigin = null
        original.setMediaItems(plan.items, plan.startIndex, 0L)
        original.prepare(); original.play()
    }

    fun playSaved(shown: List<SavedEntry>, entry: SavedEntry) {
        // A copy whose details stayed open after the search changed plays on its own.
        val plan = prepareSavedQueue(shown, entry.ref) ?: prepareSavedQueue(listOf(entry), entry.ref) ?: return
        applySavedQueue(plan)
    }

    fun playAllSaved(shown: List<SavedEntry>, shuffle: Boolean) {
        val original = currentPlayer ?: return
        val plan = prepareSavedPlayAll(shown) { if (shuffle) kotlin.random.Random.nextInt(it) else 0 } ?: return
        original.shuffleModeEnabled = shuffle
        applySavedQueue(plan)
    }

    fun removeSaved(entry: SavedEntry) {
        // Off the list first: a queue made from a list that still shows it would be refused.
        model.savedLibrary.deleting(entry)
        OfflineStore.removeSaved(context, entry.allRefs)
    }

    // Retry save matches each copy to the live library first (SavedRetry.kt), so it needs that library loaded.
    val retryEndpoint by rememberUpdatedState(model.endpoint.takeIf { !model.offline })
    val retryReady by rememberUpdatedState(!model.busy && all.isNotEmpty())
    fun retryBlockerFor(from: String?) = savedRetryBlocker(from, retryEndpoint, retryReady)
    fun retrySaved(entries: List<SavedEntry>) {
        val endpoint = retryEndpoint ?: return
        if (!retryReady || entries.isEmpty()) return
        val live = currentAll
        scope.launch {
            val matches = withContext(Dispatchers.Default) { matchRetryTracks(entries, endpoint, live) }
            val pairs = entries.zip(matches).flatMap { (entry, match) ->
                val track = (match as? RetryMatch.Matched)?.track ?: return@flatMap emptyList()
                entry.allRefs.filter { it.source == SavedSource.Download }.map { it to track }
            }
            OfflineStore.retry(context, endpoint, pairs, skippedChanged = matches.count { it == RetryMatch.Changed })
        }
    }

    // The shuffle order keeps Play next straight after the playing song, and Add to queue at the end,
    // with shuffle on too. Undo takes back that same insertion, even among duplicates after a queue move.
    fun queueSong(track: TauonTrack, next: Boolean) {
        val endpoint = model.endpoint ?: return
        val p = currentPlayer ?: return
        val item = track.mediaItem(endpoint)
        if (p.mediaItemCount == 0) {
            model.activeQueueOrigin = null
            p.setMediaItems(listOf(item)); p.prepare(); p.play(); return
        }
        val insertion = queueInsertion(item)
        val request = QueueInsertionRequest.capture(p, insertion, next)
        scope.launch {
            val confirmed = request?.confirm(p) == true
            if (currentPlayer !== p) return@launch
            if (!confirmed) {
                queueNotices.show("Couldn't confirm the addition. Check the queue.")
                return@launch
            }
            val result = queueNotices.show(queuedMessage(track.title, next), actionLabel = "Undo",
                duration = SnackbarDuration.Short)
            if (result != SnackbarResult.ActionPerformed) return@launch
            if (currentPlayer === p && !insertion.undo(p) && currentPlayer === p) {
                queueNotices.show("Couldn't confirm Undo. Check the queue.")
            }
        }
    }

    // One lambda for the whole composition, so providing it to the rows never recomposes them.
    val latestQueueSong by rememberUpdatedState(::queueSong)
    val queueFromSwipe = remember { { track: TauonTrack, next: Boolean -> latestQueueSong(track, next) } }

    return PlaybackActions(
        startQueue = ::startQueue,
        playAll = ::playAll,
        playSaved = ::playSaved,
        playAllSaved = ::playAllSaved,
        removeSaved = ::removeSaved,
        retryBlockerFor = ::retryBlockerFor,
        retrySaved = ::retrySaved,
        queueSong = ::queueSong,
        queueFromSwipe = queueFromSwipe,
    )
}
