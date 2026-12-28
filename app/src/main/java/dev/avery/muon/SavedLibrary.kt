package dev.avery.muon

import java.text.CollationKey
import java.text.Collator
import java.util.concurrent.atomic.AtomicBoolean
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** How long kept copies must stop changing before a quiet refresh reads them again. */
internal const val SAVED_CHANGES_SETTLE_MS = 1_500L

internal const val SAVED_READ_FAILED = "Saved songs couldn't be read. Refresh to try again."

internal sealed interface SavedLibraryState {
    data object Loading : SavedLibraryState

    /** One entry per song ([deduplicateSavedEntries]); bytes cover every copy on the device. */
    data class Ready(val items: List<SavedEntry>, val downloadCount: Int, val playedCount: Int, val completeCount: Int,
        val downloadBytes: Long, val playedBytes: Long, val cardBytes: Long) : SavedLibraryState

    data class Failed(val message: String) : SavedLibraryState
}

/**
 * Keeps one listed entry per song: finished download, then cached copy, then running download,
 * then unfinished; newest within the same kind. Other copies travel in [SavedEntry.otherRefs]
 * so Delete removes them too. Copies without readable details stay apart.
 */
internal fun deduplicateSavedEntries(entries: Collection<SavedEntry>): List<SavedEntry> =
    entries.groupBy { it.songKey() ?: it.ref }.values.map { copies ->
        val best = copies.minWith(compareBy<SavedEntry> { it.copyPriority() }.thenByDescending { it.addedMs })
        if (copies.size == 1) best else best.copy(otherRefs = copies.filter { it !== best }.map { it.ref },
            unfinishedSave = best.ref.source == SavedSource.Played && copies.any { it.canRetry } && copies.none { it.mightBeSaving })
    }

private fun SavedEntry.copyPriority(): Int = when {
    ref.source == SavedSource.Download && complete -> 0
    ref.source == SavedSource.Played -> 1
    mightBeSaving -> 2
    else -> 3
}

/**
 * Keyed by handle first (first seen wins), then collapsed to one listed entry per song via
 * [deduplicateSavedEntries]. Counts reflect the listed songs; bytes stay the total of every copy.
 */
internal fun savedLibraryReady(entries: Iterable<SavedEntry>): SavedLibraryState.Ready {
    val byHandle = LinkedHashMap<String, SavedEntry>()
    for (entry in entries) if (entry.ref.handle !in byHandle) byHandle[entry.ref.handle] = entry
    var downloadBytes = 0L; var playedBytes = 0L; var cardBytes = 0L
    for (entry in byHandle.values) {
        if (entry.ref.source == SavedSource.Played) playedBytes += entry.bytes
        else downloadBytes += entry.bytes
        if (entry.ref.shelf == SavedShelf.Card) cardBytes += entry.bytes
    }
    val items = deduplicateSavedEntries(byHandle.values)
    var downloads = 0; var played = 0; var complete = 0
    for (entry in items) {
        if (entry.ref.source == SavedSource.Played) played++ else downloads++
        if (entry.complete) complete++
    }
    return SavedLibraryState.Ready(items, downloads, played, complete, downloadBytes, playedBytes, cardBytes)
}

/**
 * The whole saved library in memory, read on [worker] and republished when copies change. One loop
 * handles requests in order, so loads never overlap and a later request is never published under an
 * earlier one; requests made during a load are read again after it. [read] must throw rather than return
 * part of a shelf.
 */
internal class SavedLibrary(private val scope: CoroutineScope, private val worker: CoroutineDispatcher = Dispatchers.IO,
    private val settleMs: Long = SAVED_CHANGES_SETTLE_MS, private val ready: suspend () -> Unit = {},
    private val read: (checkpoint: () -> Unit) -> Iterable<SavedEntry>) {
    private data class Request(val revision: Long, val urgentRevision: Long)

    private val published = MutableStateFlow<SavedLibraryState>(SavedLibraryState.Loading)
    val state: StateFlow<SavedLibraryState> = published.asStateFlow()
    private val requests = MutableStateFlow(Request(0, 0))
    private val finished = MutableStateFlow(0L)
    private val quietDeferred = MutableStateFlow(false)
    private val started = AtomicBoolean(false)

    private fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            while (true) {
                var request = requests.first { it.revision > finished.value }
                // Hold quiet refreshes while deferred; settle once released; an explicit refresh breaks out.
                while (request.urgentRevision <= finished.value) {
                    if (quietDeferred.value) {
                        request = combine(requests, quietDeferred) { r, deferred -> r to deferred }
                            .first { (r, deferred) -> !deferred || r.urgentRevision > finished.value }.first
                        continue
                    }
                    val current = request
                    request = withTimeoutOrNull(settleMs) {
                        combine(requests, quietDeferred) { r, deferred -> r to deferred }
                            .first { (r, deferred) -> deferred || r.revision > current.revision || r.urgentRevision > finished.value }.first
                    } ?: break
                }
                val quiet = request.urgentRevision <= finished.value
                if (!quiet && published.value is SavedLibraryState.Failed) published.value = SavedLibraryState.Loading
                val loaded = try {
                    ready()
                    withContext(worker) {
                        val job = currentCoroutineContext()
                        savedLibraryReady(read { job.ensureActive() })
                    }
                } catch (cancelled: CancellationException) { throw cancelled }
                catch (_: Exception) { null }
                val previous = published.value
                published.value = when {
                    loaded != null -> loaded
                    // Background changes never take a good list away.
                    quiet && previous is SavedLibraryState.Ready -> previous
                    else -> SavedLibraryState.Failed(SAVED_READ_FAILED)
                }
                finished.value = request.revision
            }
        }
    }

    /**
     * A [quiet] refresh is for background changes: it waits until they have settled for [settleMs], and a
     * failure keeps the last good list. Safe from any thread. Returns the request's revision.
     */
    fun refresh(quiet: Boolean = false): Long {
        start()
        return requests.updateAndGet {
            val next = it.revision + 1
            Request(next, if (quiet) it.urgentRevision else next)
        }.revision
    }

    /**
     * Holds quiet refreshes while a save batch runs off screen; releasing with [flush] reloads any
     * pending change at once instead of waiting to settle. Explicit refreshes still run at once.
     */
    fun deferQuiet(defer: Boolean, flush: Boolean = false) {
        if (!defer && flush && requests.value.revision > finished.value) {
            requests.update { if (it.revision > finished.value) Request(it.revision, it.revision) else it }
        }
        quietDeferred.value = defer
    }

    /** Takes a copy being deleted off the list now. The read that follows brings it back if it couldn't be deleted. */
    fun deleting(entry: SavedEntry) {
        published.update { state ->
            if (state is SavedLibraryState.Ready) state.copy(items = state.items.filter { it.ref != entry.ref }) else state
        }
        refresh(quiet = true)
    }

    /** Reads now and returns the state once that read, or a newer one, has finished. */
    suspend fun load(): SavedLibraryState {
        val revision = refresh()
        finished.first { it >= revision }
        return published.value
    }
}

/** What the saved songs are narrowed to; null in its place is all of them. */
internal enum class SavedFilter(val label: String) { Downloads("Downloads"), Played("Cached") }

internal fun SavedFilter.includes(entry: SavedEntry): Boolean = when (this) {
    SavedFilter.Downloads -> entry.ref.source == SavedSource.Download
    SavedFilter.Played -> entry.ref.source == SavedSource.Played
}

/** In the order they are listed, which is also the order they queue in. Off main. */
internal fun filterAndSortSaved(items: List<SavedEntry>, filter: SavedFilter?, sort: SongOrder,
    collator: Collator = libraryCollator(), checkpoint: () -> Unit = {}): List<SavedEntry> =
    sortSavedEntries(if (filter == null) items else items.filter { checkpoint(); filter.includes(it) }, sort, collator, checkpoint)

/**
 * Blank titles and artists go last, as in the live library. Recently added puts unknown times (0) last.
 * Ties end on the handle, so the order is the same every time.
 */
internal fun sortSavedEntries(entries: List<SavedEntry>, sort: SongOrder, collator: Collator = libraryCollator(),
    checkpoint: () -> Unit = {}): List<SavedEntry> {
    val keyed = entries.map { checkpoint(); SavedSortKey(it, collator) }
    val byTitle = compareBy<SavedSortKey> { it.titleBlank }.thenBy { it.title }.thenBy { it.artistBlank }.thenBy { it.artist }
    val comparator = when (sort) {
        SongOrder.Title -> byTitle
        SongOrder.Added -> compareByDescending<SavedSortKey> { it.entry.addedMs }.then(byTitle)
    }
    return keyed.sortedWith(comparator.thenBy { it.entry.ref.handle }.checked(checkpoint)).map { it.entry }
}

private class SavedSortKey(val entry: SavedEntry, collator: Collator) {
    private val song = entry.displaySong
    val titleBlank = song?.title.isNullOrBlank()
    val title: CollationKey = collator.getCollationKey(song?.title?.trim().orEmpty())
    val artistBlank = song?.artist.isNullOrBlank()
    val artist: CollationKey = collator.getCollationKey(song?.artist?.trim().orEmpty())
}

/** The origin most copies came from; a tie goes to the copy first in A–Z order. For reconnecting only. */
internal fun preferredSavedOrigin(items: List<SavedEntry>): String? {
    val counts = HashMap<String, Int>()
    for (entry in items) entry.from?.let { counts[it] = (counts[it] ?: 0) + 1 }
    val most = counts.values.maxOrNull() ?: return null
    return sortSavedEntries(items, SongOrder.Title).firstNotNullOf { entry -> entry.from?.takeIf { counts[it] == most } }
}
