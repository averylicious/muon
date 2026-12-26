package dev.avery.muon

import java.text.CollationKey
import java.text.Collator
import java.util.Collections
import java.util.IdentityHashMap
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.flow.updateAndGet
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** How long kept copies must stop changing before a quiet refresh reads them again. */
internal const val SAVED_CHANGES_SETTLE_MS = 1_500L

internal const val SAVED_READ_FAILED = "Saved copies couldn't be read. Refresh to try again."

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
    private class Request(val revision: Long, val quiet: Boolean)

    private val published = MutableStateFlow<SavedLibraryState>(SavedLibraryState.Loading)
    val state: StateFlow<SavedLibraryState> = published.asStateFlow()
    private val requests = MutableStateFlow(Request(0, quiet = true))
    private val finished = MutableStateFlow(0L)
    private val started = AtomicBoolean(false)

    private fun start() {
        if (!started.compareAndSet(false, true)) return
        scope.launch {
            while (true) {
                var request = requests.first { it.revision > finished.value }
                // Settle: each newer request restarts the wait, and an explicit one ends it.
                while (request.quiet) {
                    val current = request
                    request = withTimeoutOrNull(settleMs) { requests.first { it.revision > current.revision } } ?: break
                }
                if (!request.quiet && published.value is SavedLibraryState.Failed) published.value = SavedLibraryState.Loading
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
                    request.quiet && previous is SavedLibraryState.Ready -> previous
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
        return requests.updateAndGet { Request(it.revision + 1, quiet) }.revision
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

internal enum class SavedFilter(val label: String) { All("All"), Downloads("Downloads"), Played("Cached") }

internal enum class SavedSort(val label: String) { Title("A–Z"), Artist("Artist"), Recent("Recently added") }

internal fun SavedFilter.includes(entry: SavedEntry): Boolean = when (this) {
    SavedFilter.All -> true
    SavedFilter.Downloads -> entry.ref.source == SavedSource.Download
    SavedFilter.Played -> entry.ref.source == SavedSource.Played
}

/** What On this device lists, in the order it lists them, which is also the order they queue in. Off main. */
internal fun filterAndSortSaved(items: List<SavedEntry>, query: String, filter: SavedFilter, sort: SavedSort,
    collator: Collator = libraryCollator(), checkpoint: () -> Unit = {}): List<SavedEntry> {
    val kept = items.filter { checkpoint(); filter.includes(it) }
    val matched = if (query.isBlank()) kept else searchSaved(kept, query, checkpoint)
    return sortSavedEntries(matched, sort, collator, checkpoint)
}

/** [searchTracks] over each copy's tags; a copy without readable tags matches on the title it shows. */
internal fun searchSaved(entries: List<SavedEntry>, query: String, checkpoint: () -> Unit = {}): List<SavedEntry> {
    val songs = entries.map { it.displaySong ?: TauonTrack(0, it.title(), "", "", 0, playable = false, hasLyrics = false) }
    val hits = Collections.newSetFromMap(IdentityHashMap<TauonTrack, Boolean>())
    hits.addAll(searchTracks(songs, query, checkpoint))
    return entries.filterIndexed { i, _ -> songs[i] in hits }
}

/**
 * Blank titles and artists go last, as in the live library. Recently added puts unknown times (0) last.
 * Ties end on the handle, so the order is the same every time.
 */
internal fun sortSavedEntries(entries: List<SavedEntry>, sort: SavedSort, collator: Collator = libraryCollator(),
    checkpoint: () -> Unit = {}): List<SavedEntry> {
    val keyed = entries.map { checkpoint(); SavedSortKey(it, collator) }
    val byTitle = compareBy<SavedSortKey> { it.titleBlank }.thenBy { it.title }.thenBy { it.artistBlank }.thenBy { it.artist }
    val comparator = when (sort) {
        SavedSort.Title -> byTitle
        SavedSort.Artist -> compareBy<SavedSortKey> { it.artistBlank }.thenBy { it.artist }.then(byTitle)
        SavedSort.Recent -> compareByDescending<SavedSortKey> { it.entry.addedMs }.then(byTitle)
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
    return sortSavedEntries(items, SavedSort.Title).firstNotNullOf { entry -> entry.from?.takeIf { counts[it] == most } }
}

/** The count above the list: everything, or how many of everything the search and filter leave. */
internal fun savedCountLine(shown: Int, total: Int): String =
    if (shown == total) "$total ${if (total == 1) "song" else "songs"}" else "$shown of $total songs"
