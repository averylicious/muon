@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadIndex
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.withContext

private const val CARD_SAVE_UNAVAILABLE = "SD card unavailable. Nothing was saved."
private const val CARD_UNREADABLE = "SD card unavailable or unreadable. Check the card and try again."
private const val PHONE_UNREADABLE = "Saved songs couldn't be read. Try again or restart Muon."
private const val NOT_SOLE_OWNER = "Muon can't tell that copy's bytes belong to it alone, so it was kept."
private const val BULK_REMOVAL_UNREADABLE = "Couldn't check all saved songs. Check storage and retry."

/** [title] is the first song's. */
internal fun saveQueuedMessage(count: Int, title: String): String =
    if (count == 1) "Saving “${title.ifBlank { "Untitled" }}”" else "Saving $count songs"

/** Something saving has to say, with at most one of the two to offer. */
internal class StoreNotice(val text: String, val undo: (() -> Unit)?, val toSettings: Boolean, val replaces: Boolean)

internal enum class StorageAvailability { Opening, Ready, Failed }

/**
 * Opens saved storage once per process: prepares caches off main, then binds managers on main.
 * Callers await the same job so cancelling one does not cancel startup, and a failure stays failed
 * until Muon restarts.
 */
internal class StorageInitialization<P : Any, T : Any>(
    private val scope: CoroutineScope,
    private val main: CoroutineDispatcher,
    private val io: CoroutineDispatcher,
    private val prepare: () -> P,
    private val bind: (P) -> T,
) {
    private val state = MutableStateFlow(StorageAvailability.Opening)
    val availability: StateFlow<StorageAvailability> = state
    private var job: Deferred<T>? = null

    suspend fun await(): T = withContext(main) {
        val work = job ?: scope.async(main, start = CoroutineStart.LAZY) {
            try {
                val prepared = withContext(io) { prepare() }
                bind(prepared).also { state.value = StorageAvailability.Ready }
            } catch (failure: Throwable) {
                state.value = StorageAvailability.Failed
                throw failure
            }
        }.also { job = it; it.start() }
        work.await()
    }

    fun unavailable(): IOException = IOException(
        if (state.value == StorageAvailability.Failed) {
            "Saved storage couldn't open. Existing copies were kept; fully restart Muon before retrying."
        } else {
            "Saved storage is still opening. Wait until it is ready before trying again."
        },
    )
}

/** [more] is one or more sentences, with a space before them. */
internal fun saveResultMessage(queued: Int, alreadySaved: Int, title: String, more: String = ""): String = when {
    queued == 0 -> if (alreadySaved == 1) "That song is already saved.$more" else "Those songs are already saved.$more"
    alreadySaved == 0 -> saveQueuedMessage(queued, title) + if (more.isEmpty()) "" else ".$more"
    else -> saveQueuedMessage(queued, title) + ". $alreadySaved ${if (alreadySaved == 1) "was" else "were"} already saved.$more"
}

private val ACTIVE_OR_COMPLETE_DOWNLOAD_STATES = intArrayOf(
    Download.STATE_COMPLETED,
    Download.STATE_QUEUED,
    Download.STATE_DOWNLOADING,
)

/**
 * The songs with a finished or running download on an available shelf. Off the main thread. A download
 * from before [NEW_SAVE_PREFIX] is left out: it was filed by track number, so its audio may be another song's.
 */
internal fun activeOrCompleteDownloadKeys(shelves: List<Shelf>): Set<SavedSongKey> {
    val keys = HashSet<SavedSongKey>()
    for (shelf in availableShelves(shelves)) {
        // Snapshot pending adds before reading the index so a save reaching SQLite mid-scan is in one or both.
        keys.addAll(shelf.snapshotPendingKeys())
        runCatching {
            shelf.manager.downloadIndex.getDownloads(*ACTIVE_OR_COMPLETE_DOWNLOAD_STATES).use { cursor ->
                while (cursor.moveToNext()) cursor.download.takeIf { it.request.id.startsWith(NEW_SAVE_PREFIX) }
                    ?.songKey()?.let(keys::add)
            }
        }
    }
    return keys
}

/**
 * A Media3 [DownloadManager] over a [SimpleCache] in the app's own storage, and another on the SD card
 * when one is in, shared by the UI and the playback service in this process. Native owners prepare on a
 * worker; managers bind on main, where their callbacks report.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal object OfflineStore {
    class Store(val phone: Shelf, val art: DownloadArt, val played: PlayedSongEvictor,
        val prefs: android.content.SharedPreferences, val database: StandaloneDatabaseProvider,
        val record: (DownloadStatus) -> Unit, val removed: (Download) -> Unit,
        /** Fixtures leave it doing nothing. */
        val artwork: DownloadArtworkWork = DownloadArtworkWork(java.util.concurrent.Executor { it.run() }, { _, _ -> }, {}),
        val playedClaims: PlayedClaims = PlayedClaims.none(),
        /** A download's Tauon lyrics, by request ID; null in fixtures. */
        val lyrics: SavedLyrics? = null,
        /** Fixtures leave it doing nothing. */
        val lyricsWork: DownloadArtworkWork = DownloadArtworkWork(java.util.concurrent.Executor { it.run() }, { _, _ -> }, {}),
        val playedExtras: PlayedExtras? = null,
        val notify: (String) -> Unit = {}) {
        var bootstrapPending = 0 // Application looper only.
        var bootstrapFailed = false
        /** Also holds the played-song copies. */
        val phoneCache: SimpleCache get() = phone.cache
        @Volatile var card: Shelf? = null
        /** For the card's name and free space; null without a card. */
        @Volatile var cardFolder: File? = null
        val shelves: List<Shelf> get() = listOfNotNull(phone, card)
    }

    /** Set while the library shows only what is on the phone; played songs are not copied meanwhile. */
    @Volatile var phoneOnlyView = false

    private val copier = Executors.newSingleThreadExecutor()
    private val copyDeadlines = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    internal val playedWork = PlayedCopyWork(copier, copyDeadlines)

    @Volatile private var store: Store? = null

    /** The store, if something has already made it; never makes one. */
    fun current(): Store? = store

    @Volatile private var startupContext: Context? = null
    private val initialization = StorageInitialization(
        scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate),
        main = Dispatchers.Main.immediate,
        io = Dispatchers.IO,
        prepare = { prepareLegacyStorage(requireNotNull(startupContext)) },
        bind = { ready -> bindPreparedStorage(ready).also { store = it } },
    )
    val availability: StateFlow<StorageAvailability> get() = initialization.availability

    suspend fun await(context: Context): Store {
        current()?.let { return it }
        startupContext = context.applicationContext
        return initialization.await()
    }

    /** Never allocates on a random caller/looper or blocks main waiting for background preparation. */
    @Suppress("UNUSED_PARAMETER")
    fun get(context: Context): Store = store ?: throw initialization.unavailable()

    internal class PreparedShelf(val cache: SimpleCache, val index: String,
        val service: Class<out DownloadService>, val present: () -> Boolean)
    internal class PreparedStorage(val context: Context, val prefs: android.content.SharedPreferences,
        val database: StandaloneDatabaseProvider, val limit: Long, val claims: PlayedClaims, val played: PlayedSongEvictor,
        val phone: PreparedShelf, val card: PreparedShelf?, val cardFolder: File?, val art: DownloadArt,
        val artwork: DownloadArtworkWork, val lyrics: SavedLyrics, val lyricsWork: DownloadArtworkWork, val extras: PlayedExtras)

    /** UI commands are known refusals while startup is pending/failed, never uncaught callbacks. */
    internal fun commandStore(context: Context): Store? = current() ?: run {
        notice(context, initialization.unavailable().message ?: "Saved storage unavailable")
        null
    }

    internal fun target(store: Store): DownloadTarget = downloadTarget(store.card, store.prefs.getBoolean("onCard", false))

    /** The card Muon opened with; false with none. */
    fun cardAvailable(): Boolean = current()?.card?.available() == true

    /** Collected while Muon is on screen. */
    val notices: SharedFlow<StoreNotice> get() = said
    private val said = MutableSharedFlow<StoreNotice>(extraBufferCapacity = 16)

    /** Android's own pop-up only while Muon isn't there to say it. */
    internal fun notice(context: Context, text: String, undo: (() -> Unit)? = null, toSettings: Boolean = false, replaces: Boolean = undo != null) {
        if (said.subscriptionCount.value > 0 && said.tryEmit(StoreNotice(text, undo, toSettings, replaces))) return
        val show = { Toast.makeText(context.applicationContext, text, Toast.LENGTH_LONG).show() }
        if (Looper.myLooper() == Looper.getMainLooper()) show() else Handler(Looper.getMainLooper()).post(show)
    }

    /** The stored choice, which stays set while the card is out. */
    fun storeOnCard(): Boolean = current()?.prefs?.getBoolean("onCard", false) ?: false

    fun setStoreOnCard(context: Context, onCard: Boolean) { commandStore(context)?.prefs?.edit()?.putBoolean("onCard", onCard)?.apply() }

    /**
     * A live song streams, and nothing streamed is written; a saved copy plays from its own shelf with no
     * network at all ([routeOfflineRequest]).
     */
    fun playbackSource(context: Context, upstream: DataSource.Factory): DataSource.Factory =
        DataSource.Factory { SavedReadAheadSource(OfflineDataSource(live=upstream) { spec ->
            get(context).let { routeOfflineRequest(spec,it.phone,it.card) }
        }) }

    /**
     * Keeps a new played copy under its own fresh key, unless a finished or running download on an
     * available shelf, or a complete played copy, of the same song ([SavedSongKey]) is already kept.
     * Runs behind playback; a copy that does not finish is removed.
     * Once the audio is kept, its cover is asked for, and Tauon's lyrics when [lyrics] says it has some
     * ([PlayedExtras]); the kept copy gets them too if it has none yet.
     */
    fun copyPlayed(context: Context, id: String, song: ByteArray?, lyrics: Boolean = false) =
        copyPlayedCopy(id, song, lyrics)

    fun setCacheLimit(context: Context, limit: Long) {
        val store = commandStore(context) ?: return
        store.prefs.edit().putLong("cacheLimit", limit).apply()
        PlayedCacheState.limit = limit
        playedWork.resize { store.played.resize(limit) }
    }

    /**
     * Downloads stay. A played-copy key a download row also names is kept ([PlayedClaims]): its bytes are
     * that row's too. Before the phone index is read, nothing goes.
     */
    fun clearPlayed(context: Context) {
        val store = commandStore(context) ?: return
        playedWork.clear { runCatching { store.played.clear() } }
    }

    internal val saver = Executors.newSingleThreadExecutor()

    /**
     * Saves each playable song under a fresh UUID, skipping any with a finished or running download on an
     * available shelf ([SavedSongKey]). With the card unavailable, nothing is queued.
     */
    fun add(context: Context, endpoint: ServerEndpoint, tracks: List<TauonTrack>, batchKey: String? = null) =
        saveTracks(context, endpoint, tracks, batchKey)

    /**
     * Each copy in [pairs] is saved again as a fresh copy of the live song it matched ([matchRetryTracks]),
     * never by resuming its old row. An old row is removed by the same checked removal as Delete only after
     * its new save has been handed to the manager.
     */
    fun retry(context: Context, endpoint: ServerEndpoint, pairs: List<Pair<SavedRef, TauonTrack>>, skippedChanged: Int = 0) {
        if (pairs.isEmpty()) {
            if (skippedChanged > 0) notice(context, retryChangedMessage(skippedChanged))
            return
        }
        // By instance: two old rows matched to the same live song get one new copy and both go.
        val replaces = java.util.IdentityHashMap<TauonTrack, MutableList<SavedRef>>()
        val tracks = ArrayList<TauonTrack>()
        for ((ref, track) in pairs) {
            val refs = replaces[track]
            if (refs != null) refs += ref else { replaces[track] = arrayListOf(ref); tracks += track }
        }
        val oldRefs = replaces.values.flatten()
        saveTracks(context, endpoint, tracks, noticeSuffix = retrySkippedText(skippedChanged), undoable = false) { app, store ->
            removeRetried(app, store, oldRefs)
        }
    }

    private fun saveTracks(
        context: Context,
        endpoint: ServerEndpoint,
        tracks: List<TauonTrack>,
        batchKey: String? = null,
        noticeSuffix: String = "",
        undoable: Boolean = true,
        onHandedOver: (Context, Store) -> Unit = { _, _ -> },
    ) {
        val store = commandStore(context) ?: return
        val shelf = when (target(store)) {
            DownloadTarget.Phone -> store.phone
            DownloadTarget.Card -> store.card ?: return
            DownloadTarget.CardUnavailable -> {
                notice(context, CARD_SAVE_UNAVAILABLE, toSettings = true)
                return
            }
        }
        val playable = tracks.filter { it.playable }
        if (playable.isEmpty()) return
        val app = context.applicationContext
        saver.execute {
            val existing = activeOrCompleteDownloadKeys(store.shelves)
            val seen = HashSet<SavedSongKey>()
            val saves = ArrayList<Pair<DownloadRequest, SavedSongKey>>(playable.size)
            var alreadySaved = 0
            var title = ""
            for (track in playable) {
                val key = SavedSongKey.of(track)
                if (!seen.add(key)) continue
                if (key in existing) { alreadySaved++; continue }
                val id = newSaveId()
                val request = DownloadRequest.Builder(id, Uri.parse(endpoint.url("/api1/fileopus/${track.id}")))
                    .setCustomCacheKey(id)
                    .setData(encodeSong(track))
                    .build()
                if (saves.isEmpty()) title = track.title
                saves += request to key
            }
            val ids = saves.map { (request) -> request.id }
            // Track before posting so quick taps and Clear downloads see every save before it hits SQLite.
            shelf.trackPendingAdds(saves.associate { (request, key) -> request.id to key })
            Handler(Looper.getMainLooper()).post {
                if (saves.isNotEmpty()) runCatching { DownloadService.start(app, shelf.service) }
                if (batchKey != null) SaveBatches.accepted(batchKey, ids)
                for ((request) in saves) shelf.manager.addDownload(request)
                // The names are new, so only this save's own copies can go.
                val undo = { for (id in ids) shelf.manager.removeDownload(id) }.takeIf { undoable && ids.isNotEmpty() }
                notice(app, saveResultMessage(saves.size, alreadySaved, title, noticeSuffix), undo)
                onHandedOver(app, store)
            }
        }
    }

    /** Drops the running batch's unfinished songs and keeps its finished ones. Main thread only. */
    fun stopSaving(context: Context) {
        val batch = SaveBatches.batch?.takeIf { it.active } ?: return
        val store = commandStore(context) ?: return
        SaveBatches.clear(batch)
        // Asked of both stores: each name is new, and the choice between them may have changed since.
        for (shelf in store.shelves) for (id in batch.requestIds - batch.settled) shelf.manager.removeDownload(id)
        notice(context, if (batch.doneCount == 0) "Stopped saving." else "Stopped saving. Finished songs are kept.", replaces = true)
    }

    /**
     * The download rows on the phone and on the card while it is available, and the complete played
     * copies, each as its own entry however many share a track number or tags. Unknown or unreadable tags
     * are kept, not dropped. An unavailable card's copies are not listed: they could not play from it.
     * A shelf that fails to read throws. Reads the indexes: call it off the main thread.
     */
    fun savedEntries(context: Context, checkpoint: () -> Unit = {}): List<SavedEntry> =
        listSavedEntries(context, checkpoint)

    /**
     * Those of [refs] that name a saved copy: a row on its shelf whose key is the one named, or a played copy
     * in the phone's cache. Reads the indexes, so it is called off the main thread. It doesn't ask whether
     * the card is in: [OfflineDataSource] does.
     */
    fun admitsSaved(context: Context, refs: Set<SavedRef>): Set<SavedRef> = admitSavedRefs(context, refs)

    /**
     * The song of every download on the card, by request ID. The list of them is kept on the phone, so it can
     * be read while the card is out. Reads an index, so it is called off the main thread.
     */
    fun cardSongs(): Map<String, SavedSongKey> = runCatching {
        buildMap {
            val store = current() ?: return@buildMap
            DefaultDownloadIndex(store.database, "card").getDownloads().use { rows ->
                while (rows.moveToNext()) rows.download.songKey()?.let { put(rows.download.request.id, it) }
            }
        }
    }.getOrDefault(emptyMap())

    /** A saved copy's own cover for a [savedArtUrl] or [playedArtUrl]; null for anything else. Reads a file. */
    fun savedCover(url: String): ByteArray? = readSavedCover(url)

    /** Tauon's plain lyrics kept for the saved copy [handle] names, or null. Reads a file. */
    fun savedLyrics(handle: String): String? = readSavedLyrics(handle)

    /** Whether [savedLyrics] has a file to read for [handle]; checks without reading it. */
    fun hasSavedLyrics(handle: String): Boolean = hasSavedLyricsFile(handle)

    /** The downloads Media3 is fetching now, by request ID. Main thread; reads no index. */
    fun activeDownloadProgress(): Map<String, ActiveDownloadProgress> = listActiveDownloadProgress()

    internal enum class SavedRemoval { Sent, Unavailable, NotOwned, Failed }

    internal fun removePlayedCopy(key: String, cache: Cache, removable: (String) -> Boolean): SavedRemoval {
        val allowed = try { removable(key) } catch (_: PlayedClaimsUnavailable) { return SavedRemoval.Unavailable }
        if (!allowed) return SavedRemoval.NotOwned
        return try { cache.removeResource(key); SavedRemoval.Sent } catch (_: Exception) { SavedRemoval.Failed }
    }

    /**
     * Null only when [ref]'s own row is the sole owner of its bytes ([soleOwner]). A missing, mismatched or
     * shared row is [SavedRemoval.NotOwned]; an unreadable index is [SavedRemoval.Unavailable].
     */
    internal fun legacyRemovalRefusal(index: DownloadIndex, ref: SavedRef): SavedRemoval? {
        // One candidate, every index row: do not retain unrelated names just to remove this copy.
        val owner = runCatching { IndexNameProbe.read(index, ref.requestId) }
            .getOrElse { return SavedRemoval.Unavailable }
        val row = owner.row
        return if (row == null || row.key != ref.key || !owner.soleOwner) SavedRemoval.NotOwned else null
    }

    /**
     * A download row goes only when its shelf is available and a census of that shelf's index finds it the
     * sole owner of its bytes ([soleOwner]); a played copy only when no download row names its key
     * ([PlayedClaims]). A refusal leaves it as it was.
     */
    fun removeSaved(context: Context, ref: SavedRef) = removeSaved(context, listOf(ref))

    fun removeSaved(context: Context, refs: Collection<SavedRef>) {
        val store = commandStore(context) ?: return
        val app = context.applicationContext
        saver.execute {
            val byShelf = LinkedHashMap<Shelf, MutableList<String>>()
            var failureNotice: String? = null
            fun report(message: String) { if (failureNotice == null) failureNotice = message }
            for (ref in refs) {
                if (ref.source == SavedSource.Played) {
                    store.playedClaims.prepareRemoval(store.phone.manager.downloadIndex)
                    when (removePlayedCopy(ref.key, store.phoneCache, store.playedClaims::removableForRemoval)) {
                        SavedRemoval.Sent -> store.playedExtras?.forget(ref.key)
                        SavedRemoval.Unavailable -> report(PHONE_UNREADABLE)
                        SavedRemoval.NotOwned -> report(NOT_SOLE_OWNER)
                        SavedRemoval.Failed -> report("Muon couldn't remove that saved song. Restart Muon before retrying.")
                    }
                    continue
                }
                val unavailable = if (ref.shelf == SavedShelf.Card) CARD_UNREADABLE else PHONE_UNREADABLE
                val shelf = (if (ref.shelf == SavedShelf.Card) store.card else store.phone)?.takeIf { it.available() }
                if (shelf == null) { report(unavailable); continue }
                when (legacyRemovalRefusal(shelf.manager.downloadIndex, ref)) {
                    SavedRemoval.Unavailable -> report(unavailable)
                    SavedRemoval.NotOwned -> report(NOT_SOLE_OWNER)
                    else -> byShelf.getOrPut(shelf) { ArrayList() } += ref.requestId
                }
            }
            Handler(Looper.getMainLooper()).post {
                for ((shelf, ids) in byShelf) {
                    runCatching { DownloadService.start(app, shelf.service) }
                    for (id in ids) shelf.manager.removeDownload(id)
                }
                failureNotice?.let { notice(app, it) }
            }
        }
    }

    /** An unavailable card keeps its downloads, and shared bytes stay ([soleOwner]). */
    fun removeAll(context: Context) {
        val store = commandStore(context) ?: return
        val app = context.applicationContext
        saver.execute {
            val targets = ArrayList<Pair<Shelf, List<String>>>()
            var kept = 0
            var unreadable = 0
            for (shelf in availableShelves(store.shelves)) {
                // Snapshot before reading the index so a save reaching SQLite mid-scan is in one or both.
                val pending = shelf.snapshotPendingAdds()
                val census = runCatching { IndexCensus.read(shelf.manager.downloadIndex) }.getOrNull()
                if (census == null) { unreadable++; continue }
                val ids = LinkedHashSet<String>()
                for (row in census.rows) {
                    if (row.state == Download.STATE_REMOVING) continue
                    if (census.soleOwner(row)) ids += row.id else kept++
                }
                for (id in pending) if (census.row(id)?.state != Download.STATE_REMOVING) ids += id
                if (ids.isNotEmpty()) targets += shelf to ids.toList()
            }
            Handler(Looper.getMainLooper()).post {
                var sent = 0
                for ((shelf, ids) in targets) {
                    runCatching { DownloadService.start(app, shelf.service) }
                    for (id in ids) shelf.manager.removeDownload(id)
                    sent += ids.size
                }
                if (sent > 0) {
                    val removing = if (sent == 1) "Removing 1 saved song." else "Removing $sent saved songs."
                    notice(app, removing + if (unreadable > 0) " $BULK_REMOVAL_UNREADABLE" else "")
                } else if (unreadable > 0) {
                    notice(app, BULK_REMOVAL_UNREADABLE)
                }
                if (!store.phone.available()) notice(app, PHONE_UNREADABLE)
                else if (store.card?.available() == false)
                    notice(app, "The SD card isn't available, so its saved songs weren't removed.")
                if (kept > 0) notice(app, "$kept saved ${if (kept == 1) "song was" else "songs were"} kept: " +
                    "Muon can't safely remove them in their current state.")
            }
        }
    }

    private fun removeRetried(app: Context, store: Store, refs: List<SavedRef>) {
        if (refs.isEmpty()) return
        saver.execute {
            val censuses = HashMap<Shelf, IndexCensus?>()
            val byShelf = LinkedHashMap<Shelf, MutableList<String>>()
            var kept = 0
            for (ref in refs) {
                val shelf = (if (ref.shelf == SavedShelf.Card) store.card else store.phone)?.takeIf { it.available() }
                val census = shelf?.let { censuses.getOrPut(it) { runCatching { IndexCensus.read(it.manager.downloadIndex) }.getOrNull() } }
                val row = census?.row(ref.requestId)
                val owned = ref.source == SavedSource.Download && census != null && row != null && row.key == ref.key &&
                    row.state != Download.STATE_REMOVING && census.soleOwner(row)
                if (shelf != null && owned) byShelf.getOrPut(shelf) { ArrayList() } += ref.requestId else kept++
            }
            Handler(Looper.getMainLooper()).post {
                for ((shelf, ids) in byShelf) {
                    runCatching { DownloadService.start(app, shelf.service) }
                    for (id in ids) shelf.manager.removeDownload(id)
                }
                if (kept > 0) notice(app, "Some unfinished saves were kept.")
            }
        }
    }

    /** Starts services for available shelves once storage is ready; retained unfinished rows stay stopped. */
    fun resume(context: Context) {
        availableShelves((current() ?: return).shelves).forEach { runCatching { DownloadService.start(context, it.service) } }
    }
}
