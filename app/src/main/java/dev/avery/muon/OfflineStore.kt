package dev.avery.muon

import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.DatabaseProvider
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadIndex
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor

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
        /** A new save's Tauon lyrics, by request ID; null in fixtures. */
        val lyrics: SavedLyrics? = null,
        /** Fixtures leave it doing nothing. */
        val lyricsWork: DownloadArtworkWork = DownloadArtworkWork(java.util.concurrent.Executor { it.run() }, { _, _ -> }, {}),
        val playedExtras: PlayedExtras? = null) {
        var bootstrapPending = 0 // Application looper only.
        var bootstrapFailed = false
        internal var summary: DownloadSummaryTracker? = null
        /** Also holds the played-song copies. */
        val phoneCache: SimpleCache get() = phone.cache
        /** Only one bounded new-save preparation may wait on/run in the saver at a time. */
        val savePreparation = java.util.concurrent.atomic.AtomicBoolean()
        /** Stops further waves of an active multi-wave save (e.g. when Clear downloads starts). */
        @Volatile var cancelActiveSave: (() -> Unit)? = null
        /** One user removal check may wait on/run in saver, shared by single and Remove all. */
        val removalPreparation = java.util.concurrent.atomic.AtomicBoolean()
        /** At most one bounded new-save batch awaiting exact service delivery. */
        val saveDelivery = DownloadSaveDelivery()
        /** At most one bounded batch of checked removals awaiting exact service delivery. */
        val removalDelivery = DownloadRemovalDelivery()
        @Volatile var card: Shelf? = null
        /** For the card's name and free space; null without a card. */
        @Volatile var cardFolder: File? = null
        val shelves: List<Shelf> get() = listOfNotNull(phone, card)
    }

    /** Set while the library shows only what is on the phone; played songs are not copied meanwhile. */
    @Volatile var phoneOnlyView = false

    private val copier = Executors.newSingleThreadExecutor()
    private val copyDeadlines = ScheduledThreadPoolExecutor(1).apply { removeOnCancelPolicy = true }
    internal val playedWork = PlayedCopyWork(copier, copyDeadlines, knownRejectionBeforeSubmission=true)

    @Volatile private var store: Store? = null

    /** The store, if something has already made it; never makes one. */
    fun current(): Store? = store

    // Neither a screen cancellation nor a cold service restart may allocate a second native owner.
    private val preparation = StorageStartup<PreparedStorage>()
    private val startup = StorageStartup<Store>()
    private val initialization = StorageInitialization(
        kotlinx.coroutines.CoroutineScope(kotlinx.coroutines.SupervisorJob()+kotlinx.coroutines.Dispatchers.Main.immediate),
        kotlinx.coroutines.Dispatchers.Main.immediate,kotlinx.coroutines.Dispatchers.IO,
        prepare={ preparation.open { prepareLegacy(requireNotNull(startupContext),it) } },
        bind={ ready:PreparedStorage -> startup.open { bindStorage(ready,it) }.also { store=it } })
    @Volatile private var startupContext:Context?=null
    val availability:kotlinx.coroutines.flow.StateFlow<StorageAvailability> get()=initialization.availability
    suspend fun await(context:Context):Store {
        current()?.let { return it }
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main.immediate) {
            if(startupContext==null) startupContext=context.applicationContext
            initialization.await()
        }
    }
    /** Never allocates on a random caller/looper or blocks main waiting for background preparation. */
    @Suppress("UNUSED_PARAMETER")
    fun get(context:Context):Store=store ?: throw initialization.unavailable()

    internal class PreparedShelf(val cache:SimpleCache,val index:String,
        val service:Class<out DownloadService>,val present:()->Boolean)
    internal class PreparedStorage(val context:Context,val prefs:android.content.SharedPreferences,
        val database:StandaloneDatabaseProvider,val limit:Long,val claims:PlayedClaims,val played:PlayedSongEvictor,
        val phone:PreparedShelf,val card:PreparedShelf?,val cardFolder:File?,val art:DownloadArt,
        val artwork:DownloadArtworkWork,val lyrics:SavedLyrics,val lyricsWork:DownloadArtworkWork,val extras:PlayedExtras)

    internal fun prepareLegacy(context: Context, owner: StorageStartup<PreparedStorage>.Opening): PreparedStorage =
        prepareLegacyStorage(context, owner)

    internal fun openCardCache(folder: File, database: DatabaseProvider): SimpleCache? =
        openCardCacheShelf(folder, database)

    internal fun bindStorage(ready: PreparedStorage, owner: StorageStartup<Store>.Opening): Store =
        bindPreparedStorage(ready, owner, ::watch)

    private fun watch(shelf: Shelf, store: Store, main: Handler) = watchShelf(shelf, store, main)

    /** UI commands are known refusals while startup is pending/failed, never uncaught callbacks. */
    internal fun commandStore(context: Context): Store? = current() ?: run {
        notice(context, initialization.unavailable().message ?: "Saved storage unavailable")
        null
    }

    internal fun target(store: Store): DownloadTarget = downloadTarget(store.card, store.prefs.getBoolean("onCard", false))

    /** The card Muon opened with; false with none. */
    fun cardAvailable(): Boolean = current()?.card?.available() == true

    internal fun notice(context: Context, text: String) {
        Handler(Looper.getMainLooper()).post { Toast.makeText(context.applicationContext, text, Toast.LENGTH_LONG).show() }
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
     * Keeps a new played copy under its own fresh key, unless a complete one saved from the same address
     * with the same details is already kept. An older copy under the song's number is never resumed or
     * reused. Runs behind playback; a copy that does not finish is removed unless its close is uncertain.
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
     * Every copy is a new, independent entry with its own request ID and cache key, never one already used
     * by a row or a cached resource on either shelf, so an older copy of the same track number is neither
     * replaced nor merged into, and its bytes stay. Its cover is fetched once accepted, from the address it
     * is saved from, and kept as that entry's own. With the card unavailable, nothing is queued.
     */
    fun add(context: Context, endpoint: ServerEndpoint, tracks: List<TauonTrack>, batchKey: String? = null) =
        queueOfflineAdd(context, endpoint, tracks, batchKey)

    /**
     * Retry save: each copy in [pairs] is saved again as a fresh [add] of the live song it was matched to
     * ([matchRetryTrack]), never by resuming its old row, whose partial bytes are under a key Tauon's
     * reused IDs make unsafe to append to. An old row is removed, by the same checked removal as Delete,
     * only once its new save was accepted; a refused one stays where it is.
     */
    fun retry(context: Context, endpoint: ServerEndpoint, pairs: List<Pair<SavedRef, TauonTrack>>, skippedChanged: Int = 0) =
        queueOfflineRetry(context, endpoint, pairs, skippedChanged)

    /**
     * Every name a new save must not take: each row's request ID and cache key in the phone's and the
     * card's index (both kept in the app's own database, read even while the card is out), and each key in
     * either cache. Off the main thread. A failed read fails the save rather than guessing.
     */
    internal fun takenNames(store: Store): MutableSet<String> = collectTakenNames(store)

    /**
     * The request, under a fresh name not in [taken] (then added to it), and the cover address it is saved
     * from. The name says nothing about the audio.
     */
    internal fun newSaveRequest(taken: MutableSet<String>, endpoint: ServerEndpoint, track: TauonTrack): Pair<DownloadRequest, String> =
        buildSaveRequest(taken, endpoint, track)

    /**
     * The download rows on the phone and on the card while it is available, and the complete played
     * copies, each as its own entry however many share a track number or tags. Unknown or unreadable tags
     * are kept, not dropped. An unavailable card's copies are not listed: they could not play from it.
     * A shelf that fails to read throws. Reads the indexes: call it off the main thread.
     */
    fun savedEntries(context: Context, checkpoint: () -> Unit = {}): List<SavedEntry> =
        listSavedEntries(context, checkpoint)

    /**
     * Whether [ref] names a saved copy that is here now: a row on its shelf whose key is the one named, or
     * a played copy in the phone's cache. Reads one index row, so it is called off the main thread. Existence
     * only: it says nothing about what the audio is.
     */
    fun admitsSaved(context: Context, ref: SavedRef): Boolean = admitSavedRef(context, ref)

    /** A saved copy's own cover for a [savedArtUrl] or [playedArtUrl]; null for anything else. Reads a file. */
    fun savedCover(url: String): ByteArray? = readSavedCover(url)

    /** Tauon's plain lyrics kept for the saved copy [handle] names, or null. Reads a file. */
    fun savedLyrics(handle: String): String? = readSavedLyrics(handle)

    /** Whether [savedLyrics] has a file to read for [handle]; checks without reading it. */
    fun hasSavedLyrics(handle: String): Boolean = hasSavedLyricsFile(handle)

    /**
     * Calling thread. One checked removal batch for [refs]: each must still be its own row on an available
     * shelf and the sole owner of its bytes ([soleOwner]), as for Delete. False when any was kept.
     */
    internal fun removeRetriedNow(context: Context, refs: List<SavedRef>): Boolean =
        removeRetriedCopiesNow(context, refs)

    /** The downloads Media3 is fetching now, by request ID. Main thread; reads no index. */
    fun activeDownloadProgress(): Map<String, ActiveDownloadProgress> = listActiveDownloadProgress()

    /**
     * A download row goes only when its shelf is available and a census of that shelf's index finds it the
     * sole owner of its bytes ([soleOwner]); a played copy only when no download row names its key
     * ([PlayedClaims]). A refusal leaves the copy as it was. A played copy being made is under its own fresh
     * key and is not listed, so removing a listed one cannot cut into it. The census is a snapshot; why it
     * holds until Media3 removes the bytes is set out at [soleOwner].
     */
    fun removeSaved(context: Context, ref: SavedRef) = removeSavedCopy(context, ref)

    /** [Sent]: handed to the service for acknowledgement, not yet removed. [Waiting]: another removal batch pending. */
    internal enum class SavedRemoval { Sent, Unavailable, NotOwned, Busy, Waiting, Failed }

    /** Media3 emits onDownloadRemoved even after an index-removal failure. Verify the actual
     * source row is gone before erasing app-owned state. */
    internal fun confirmRemovalCallback(index: DownloadIndex, id: String, confirmed: () -> Unit, unavailable: () -> Unit) =
        confirmDownloadRemovalCallback(index, id, confirmed, unavailable)

    internal fun removePlayedCopy(key: String, cache: Cache, removable: (String) -> Boolean): SavedRemoval =
        removePlayedCopyResource(key, cache, removable)

    /** Calling thread; reads one index row. */
    internal fun removeSavedNow(context: Context, ref: SavedRef): SavedRemoval = removeSavedCopyNow(context, ref)

    /**
     * [removeSavedNow]'s ownership check for a download row: null only when [ref]'s own row is the sole
     * owner of its bytes. A missing, mismatched or shared row is [SavedRemoval.NotOwned]. A census that could
     * not be read or closed says nothing about ownership, so it is [SavedRemoval.Unavailable]: refused just
     * the same, but not reported as shared bytes.
     */
    internal fun legacyRemovalRefusal(index: DownloadIndex, ref: SavedRef): SavedRemoval? =
        checkLegacyRemovalRefusal(index, ref)

    /**
     * Starts services for current-process saves. Retained unfinished operations are stopped by
     * RetainedDownloadIndex; they never fetch replacement audio or resume an old deletion.
     */
    fun resume(context: Context) {
        // An unavailable card's service is not started here, so its queued downloads are not resumed onto
        // missing storage. A card service already running, or restarted by the system, is not covered.
        availableShelves((current() ?: return).shelves).forEach { runCatching { DownloadService.start(context, it.service) } }
    }

    /**
     * New saves are acknowledged only after the actual service passes the admitted request to Media3.
     * Untagged commands retain their existing policy.
     * Unknown/expired/replayed or wrong-shelf requests never touch command budgets.
     */
    internal fun deliverCommand(context: Context, intent: Intent?, shelf: Shelf?, start: (Intent?) -> Int): Int =
        deliverDownloadCommand(context, intent, shelf, start)

    /** A card service bound to a different manager cannot acknowledge the new save. */
    internal fun refusedSaveCommand(intent: Intent) {
        intent.getStringExtra(SAVE_DELIVERY_TOKEN)?.let { current()?.saveDelivery?.complete(it, false) }
    }

    /** A card service bound to a different manager refused this removal before Media3; the row is unchanged. */
    internal fun refusedRemovalCommand(intent: Intent, shelf: Shelf?) {
        intent.getStringExtra(REMOVAL_DELIVERY_TOKEN)?.let { current()?.removalDelivery?.refused(it, shelf) }
    }

    /**
     * The command a download service may pass on to Media3 now. A refused command becomes a copy that
     * changes nothing, with the same extras (so a foreground start still shows its notification), and the
     * refusal is said; it is not kept to run later. Called on the main thread, before
     * DownloadService.onStartCommand; never makes a store. Add/Remove require initialized, bounded
     * manager admission.
     */
    internal fun admitCommand(context: Context, intent: Intent?, shelf: Shelf? = null): Intent? =
        admitDownloadCommand(context, intent, shelf)

    /** An unavailable card keeps its downloads, and shared bytes stay ([soleOwner]). */
    fun removeAll(context: Context) = removeAllCopies(context)

    /**
     * What [removeAllNow] did. [sent]: checked removals handed to one acknowledged delivery batch, not yet
     * removed; [kept]: rows not the sole owner of their bytes; [later]: sole owners beyond the batch's bounds,
     * unchanged and left for another Remove all; [busy]: storage/another removal was busy. [unreadableShelves]
     * counts failed whole censuses, not guessed copy counts: those shelves sent no removals.
     */
    internal data class RemoveAllPlan(val sent: Int, val kept: Int, val later: Int = 0, val busy: Boolean = false,
        val unreadableShelves: Int = 0)

    /**
     * [removeAll]'s commands, on the calling thread: every row on each available shelf that a census finds
     * the sole owner of its bytes ([soleOwner]), up to one bounded batch. Media3's own Remove all would also
     * delete bytes a kept played copy or an unknown row shares.
     */
    internal fun removeAllNow(context: Context): RemoveAllPlan = removeAllCopiesNow(context)
}
