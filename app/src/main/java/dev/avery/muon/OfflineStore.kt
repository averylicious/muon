package dev.avery.muon

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.DatabaseProvider
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor

private const val BULK_REMOVAL_UNREADABLE = "Couldn't check all saved copies. Check storage and retry."
private const val RETRY_KEPT_OLD = "Some unfinished copies stayed in On this device. Delete them when current work finishes."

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
        /** Also holds the played-song copies. */
        val phoneCache: SimpleCache get() = phone.cache
        /** Only one bounded new-save preparation may wait on/run in the saver at a time. */
        val savePreparation = java.util.concurrent.atomic.AtomicBoolean()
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
    private fun commandStore(context:Context):Store?=current() ?: run {
        notice(context,initialization.unavailable().message ?: "Saved storage unavailable")
        null
    }

    private fun target(store: Store): DownloadTarget = downloadTarget(store.card, store.prefs.getBoolean("onCard", false))

    /** The card Muon opened with; false with none. */
    fun cardAvailable(): Boolean = current()?.card?.available() == true

    private fun notice(context: Context, text: String) {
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
    fun add(context: Context, endpoint: ServerEndpoint, tracks: List<TauonTrack>, batchKey: String? = null) {
        val main = Handler(Looper.getMainLooper())
        fun onMain(action: () -> Unit) {
            if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post(action)
        }
        // Run synchronously on main inside deliverCommand so accepted() always precedes onDownloadChanged().
        queueSaves(context, endpoint, tracks, { id, _ -> if (batchKey != null) onMain { SaveBatches.accepted(batchKey, id) } }) { app, result ->
            if (batchKey != null) onMain { SaveBatches.delivered(batchKey) }
            notice(app, saveDeliveryMessage(result))
        }
    }

    /**
     * Retry save: each copy in [pairs] is saved again as a fresh [add] of the live song it was matched to
     * ([matchRetryTrack]), never by resuming its old row, whose partial bytes are under a key Tauon's
     * reused IDs make unsafe to append to. An old row is removed, by the same checked removal as Delete,
     * only once its new save was accepted; a refused one stays where it is.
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
        // Written and read under the save delivery's lock.
        val replaced = ArrayList<SavedRef>()
        queueSaves(context, endpoint, tracks, { _, track -> replaces[track]?.let { replaced += it } }) { app, result ->
            notice(app, saveDeliveryMessage(result) + retrySkippedText(skippedChanged))
            current()?.let { removeRetried(app, it, replaced.toList()) }
        }
    }

    // accepted runs on main for each request the service accepted; finished once the batch ends, on any thread.
    private fun queueSaves(context: Context, endpoint: ServerEndpoint, tracks: List<TauonTrack>,
        accepted: (requestId: String, track: TauonTrack) -> Unit, finished: (Context, SaveDeliveryResult) -> Unit) {
        val store = commandStore(context) ?: return
        val shelf = when (target(store)) {
            DownloadTarget.Phone -> store.phone
            DownloadTarget.Card -> store.card ?: return
            DownloadTarget.CardUnavailable -> {
                notice(context, "The SD card isn't available, so nothing was saved. Try again when it's back, " +
                    "or turn off Store on SD card in Settings to save to the phone.")
                return
            }
        }
        val playable = newSaveBatch(tracks)
        if (playable == null) {
            notice(context, "That save selection or its metadata is too large. Nothing was queued. Select fewer songs.")
            return
        }
        if (playable.isEmpty()) return
        if (!store.savePreparation.compareAndSet(false, true)) {
            notice(context, "Muon is preparing or queuing saved copies. That selection wasn't queued. Retry when it finishes.")
            return
        }
        try {
            saver.execute {
                var handedOff = false
                try {
                    // Asked only of this Tauon, and only for songs it says have lyrics.
                    val lyricsFrom = HashMap<String, String>()
                    val trackOf = HashMap<String, TauonTrack>()
                    val requests = runCatching {
                        val budget = DownloadRequestBudget(DOWNLOAD_REQUEST_BYTES)
                        takenNames(store).let { taken ->
                            playable.map { track ->
                                newSaveRequest(taken, endpoint, track).also { (request, _) ->
                                    check(budget.fits(request)) { "Save request budget exceeded" }
                                    budget.commit(request)
                                    if (track.hasLyrics) lyricsFrom[request.id] = downloadId(endpoint.origin, track.id)
                                    trackOf[request.id] = track
                                }
                            }
                        }
                    }.getOrNull()
                    if (requests == null) {
                        notice(context, "Muon couldn't prepare these copies. Nothing was queued. Try again or select fewer songs.")
                        return@execute
                    }
                    val app = context.applicationContext
                    val tokens = store.saveDelivery.begin(shelf, requests, { id, cover ->
                        trackOf[id]?.let { track -> runCatching { accepted(id, track) } }
                        lyricsFrom[id]?.let { store.lyricsWork.fetch(id, it) }
                        store.artwork.fetch(id, cover)
                    }) { result ->
                        store.savePreparation.set(false)
                        finished(app, result)
                    }
                    if (tokens == null) {
                        notice(context, "Muon couldn't queue this save selection. Nothing was queued. Select fewer songs or retry later.")
                        return@execute
                    }
                    handedOff = true
                    requests.forEachIndexed { index, (request, _) ->
                        val token = tokens[index]
                        if (store.saveDelivery.pending(token)) {
                            val intent = DownloadService.buildAddDownloadIntent(context, shelf.service, request, false)
                                .putExtra(SAVE_DELIVERY_TOKEN, token)
                            if (runCatching { context.startService(intent) != null }.getOrDefault(false).not())
                                store.saveDelivery.complete(token, false)
                        }
                    }
                } finally { if (!handedOff) store.savePreparation.set(false) }
            }
        } catch (failure: Exception) {
            store.savePreparation.set(false)
            notice(context, "Muon couldn't queue this save selection. Try again later.")
        }
    }

    /**
     * Every name a new save must not take: each row's request ID and cache key in the phone's and the
     * card's index (both kept in the app's own database, read even while the card is out), and each key in
     * either cache. Off the main thread. A failed read fails the save rather than guessing.
     */
    internal fun takenNames(store: Store): MutableSet<String> = HashSet<String>().also { taken ->
        for (shelf in store.shelves) {
            forEachIndexRow(shelf.manager.downloadIndex) { taken.add(it.id); taken.add(it.key) }
            taken.addAll(shelf.cache.keys)
        }
    }

    /**
     * The request, under a fresh name not in [taken] (then added to it), and the cover address it is saved
     * from. The name says nothing about the audio.
     */
    internal fun newSaveRequest(taken: MutableSet<String>, endpoint: ServerEndpoint, track: TauonTrack): Pair<DownloadRequest, String> {
        val id = newSaveId { it in taken }
        taken.add(id)
        val request = DownloadRequest.Builder(id, Uri.parse(endpoint.url("/api1/fileopus/${track.id}")))
            .setCustomCacheKey(id).setData(encodeSong(track)).build()
        return request to endpoint.url("/api1/pic/medium/${track.id}")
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

    /** Do not release admission merely because the UI closes; it covers the pending task and its actual exit,
     * before bounded service delivery.
     */
    private fun prepareRemoval(app: Context, store: Store, refused: String? = null, work: () -> Unit) {
        // No blanket removalDelivery.busy refusal here: played copies do not need a service batch, so
        // the download route checks it itself.
        if (!store.removalPreparation.compareAndSet(false, true)) {
            notice(app, refused ?: "A removal is already pending. Try again when it finishes.")
            return
        }
        try {
            saver.execute {
                try { work() }
                finally { store.removalPreparation.set(false) }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            store.removalPreparation.set(false)
            notice(app, refused ?: "Muon couldn't queue that removal. Try again.")
        }
    }

    // retry's old rows, after their new saves were accepted; anything not removed stays listed.
    private fun removeRetried(app: Context, store: Store, refs: List<SavedRef>) {
        if (refs.isEmpty()) return
        prepareRemoval(app, store, RETRY_KEPT_OLD) { if (!removeRetriedNow(app, refs)) notice(app, RETRY_KEPT_OLD) }
    }

    /**
     * Calling thread. One checked removal batch for [refs]: each must still be its own row on an available
     * shelf and the sole owner of its bytes ([soleOwner]), as for Delete. False when any was kept.
     */
    internal fun removeRetriedNow(context: Context, refs: List<SavedRef>): Boolean {
        val store = current() ?: return false
        if (store.removalDelivery.busy) return false
        val censuses = HashMap<Shelf, IndexCensus?>()
        val selection = RemovalSelection()
        var kept = 0
        for (ref in refs) {
            val shelf = (if (ref.shelf == SavedShelf.Card) store.card else store.phone)?.takeIf { it.available() }
            val census = shelf?.let { censuses.getOrPut(it) { runCatching { IndexCensus.read(it.manager.downloadIndex) }.getOrNull() } }
            val row = census?.row(ref.requestId)
            val owned = ref.source == SavedSource.Download && census != null && row != null && row.key == ref.key &&
                row.state != Download.STATE_REMOVING && census.soleOwner(row)
            if (shelf == null || !owned || !selection.take(shelf, ref.requestId)) kept++
        }
        if (selection.targets.isEmpty()) return kept == 0
        val app = context.applicationContext
        val begun = store.removalDelivery.begin(selection.targets, sendRemoval(context)) { result ->
            if (result.accepted < result.requested) notice(app, RETRY_KEPT_OLD)
        }
        return begun && kept == 0
    }

    /** The downloads Media3 is fetching now, by request ID. Main thread; reads no index. */
    fun activeDownloadProgress(): Map<String, ActiveDownloadProgress> = listActiveDownloadProgress()

    /**
     * A download row goes only when its shelf is available and a census of that shelf's index finds it the
     * sole owner of its bytes ([soleOwner]); a played copy only when no download row names its key
     * ([PlayedClaims]). A refusal leaves the copy as it was. A played copy being made is under its own fresh
     * key and is not listed, so removing a listed one cannot cut into it. The census is a snapshot; why it
     * holds until Media3 removes the bytes is set out at [soleOwner].
     */
    fun removeSaved(context: Context, ref: SavedRef) {
        val store = commandStore(context) ?: return
        val app = context.applicationContext
        prepareRemoval(app, store) {
            when (removeSavedNow(app, ref)) {
                // Its outcome is said once the service has answered ([removalDeliveryMessage]).
                SavedRemoval.Sent -> Unit
                SavedRemoval.Waiting ->
                    notice(app, "Saved copies are still being removed, so that copy wasn't. " +
                        "Try again when that finishes.")
                SavedRemoval.Unavailable -> notice(app, if (ref.shelf == SavedShelf.Card)
                    "SD card unavailable or unreadable. Check the card and try again."
                    else "Saved copies couldn't be read. Try again or restart Muon.")
                SavedRemoval.NotOwned ->
                    notice(app, "Muon can't tell that copy's bytes belong to it alone, so it was kept.")
                SavedRemoval.Busy ->
                    notice(app, "Saved storage is busy, so that copy wasn't removed. Try again later.")
                SavedRemoval.Failed ->
                    notice(app, "Muon couldn't confirm that saved copy was removed. Restart Muon before retrying.")
            }
        }
    }

    /** [Sent]: handed to the service for acknowledgement, not yet removed. [Waiting]: another removal batch pending. */
    internal enum class SavedRemoval { Sent, Unavailable, NotOwned, Busy, Waiting, Failed }

    /** Media3 emits onDownloadRemoved even after an index-removal failure. Verify the actual
     * source row is gone before erasing app-owned state. */
    internal fun confirmRemovalCallback(index:androidx.media3.exoplayer.offline.DownloadIndex,id:String,
        confirmed:()->Unit,unavailable:()->Unit) {
        val gone=try { index.getDownload(id)==null } catch(_:Exception) { false }
        if(gone) confirmed() else unavailable()
    }

    internal fun removePlayedCopy(key:String,cache:androidx.media3.datasource.cache.Cache,
        removable:(String)->Boolean):SavedRemoval {
        val allowed=try { removable(key) } catch(_:PlayedClaimsUnavailable) { return SavedRemoval.Unavailable }
        if(!allowed) return SavedRemoval.NotOwned
        return try { cache.removeResource(key); SavedRemoval.Sent } catch(_:Exception) { SavedRemoval.Failed }
    }

    /** Calling thread; reads one index row. */
    internal fun removeSavedNow(context: Context, ref: SavedRef): SavedRemoval {
        val store = current() ?: return SavedRemoval.Busy
        if (ref.source == SavedSource.Played) {
            store.playedClaims.prepareRemoval(store.phone.manager.downloadIndex)
            return removePlayedCopy(ref.key,store.phoneCache,store.playedClaims::removableForRemoval).also {
                if (it == SavedRemoval.Sent) store.playedExtras?.forget(ref.key)
            }
        }
        val shelf = (if (ref.shelf == SavedShelf.Card) store.card else store.phone)
            ?.takeIf { it.available() } ?: return SavedRemoval.Unavailable
        legacyRemovalRefusal(shelf.manager.downloadIndex, ref)?.let { return it }
        if (store.removalDelivery.busy) return SavedRemoval.Waiting
        val app = context.applicationContext
        val begun = store.removalDelivery.begin(listOf(RemovalTarget(shelf, ref.requestId)), sendRemoval(context)) { result ->
            removalDeliveryMessage(result, single = true)?.let { notice(app, it) }
        }
        return if (begun) SavedRemoval.Sent else SavedRemoval.Waiting
    }

    /**
     * [removeSavedNow]'s ownership check for a download row: null only when [ref]'s own row is the sole
     * owner of its bytes. A missing, mismatched or shared row is [SavedRemoval.NotOwned]. A census that could
     * not be read or closed says nothing about ownership, so it is [SavedRemoval.Unavailable]: refused just
     * the same, but not reported as shared bytes.
     */
    internal fun legacyRemovalRefusal(index: androidx.media3.exoplayer.offline.DownloadIndex, ref: SavedRef): SavedRemoval? {
        // One candidate, every index row: do not retain unrelated names just to remove this copy.
        val owner = runCatching { IndexNameProbe.read(index, ref.requestId) }
            .getOrElse { return SavedRemoval.Unavailable }
        val row = owner.row
        return if (row == null || row.key != ref.key || !owner.soleOwner) SavedRemoval.NotOwned else null
    }

    /** True only when Android accepted the start request. */
    private fun sendRemoval(context: Context): (RemovalTarget, String) -> Boolean = { target, token ->
        val intent = DownloadService.buildRemoveDownloadIntent(context, target.shelf.service, target.id, false)
            .putExtra(REMOVAL_DELIVERY_TOKEN, token)
        context.startService(intent) != null
    }

    /**
     * Starts services for current-process saves. Retained unfinished operations are stopped by
     * RetainedDownloadIndex; they never fetch replacement audio or resume an old deletion.
     */
    fun resume(context: Context) {
        // An unavailable card's service is not started here, so its queued downloads are not resumed onto
        // missing storage. A card service already running, or restarted by the system, is not covered.
        availableShelves((current() ?: return).shelves).forEach { runCatching { DownloadService.start(context, it.service) } }
    }

    /** Media3 commands Muon never passes on: they would reach only the rows the manager holds. */
    private val unsupportedActions = setOf(DownloadService.ACTION_REMOVE_ALL_DOWNLOADS, DownloadService.ACTION_SET_STOP_REASON)

    /**
     * New saves are acknowledged only after the actual service passes the admitted request to Media3.
     * Untagged commands retain their existing policy.
     * Unknown/expired/replayed or wrong-shelf requests never touch command budgets.
     */
    internal fun deliverCommand(context: Context, intent: Intent?, shelf: Shelf?, start: (Intent?) -> Int): Int {
        if (intent?.hasExtra(REMOVAL_DELIVERY_TOKEN) == true) return deliverRemoval(context, intent, shelf, start)
        if (intent?.hasExtra(SAVE_DELIVERY_TOKEN) != true)
            return start(admitCommand(context, intent, shelf))
        val token = intent.getStringExtra(SAVE_DELIVERY_TOKEN)
        val current = current()
        val request = if (intent.action == DownloadService.ACTION_ADD_DOWNLOAD)
            intent.getParcelableExtra<DownloadRequest>(DownloadService.KEY_DOWNLOAD_REQUEST) else null
        if (token == null || current == null ||
            intent.getIntExtra(DownloadService.KEY_STOP_REASON, Download.STOP_REASON_NONE) != Download.STOP_REASON_NONE ||
            !current.saveDelivery.claim(token, shelf, request)) {
            // A malformed copy must not consume a valid request or claim it was saved.
            return start(Intent(intent).setAction(DownloadService.ACTION_INIT))
        }
        var accepted = false
        var forwarding = false
        try {
            val admitted = admitCommand(context, intent, shelf)
            forwarding = admitted?.action == DownloadService.ACTION_ADD_DOWNLOAD
            val result = start(admitted)
            accepted = forwarding
            return result
        } finally {
            // A service can throw after manager.addDownload: do not claim its audio was refused.
            current.saveDelivery.complete(token, accepted, unconfirmed = forwarding && !accepted)
        }
    }

    /**
     * A checked removal from [DownloadRemovalDelivery]: the token must name this exact shelf and ID, once,
     * before admission. It then passes the same admission as any removal (budget).
     * Acknowledged only after the real Media3 onStartCommand returned with the removal admitted.
     */
    private fun deliverRemoval(context: Context, intent: Intent, shelf: Shelf?, start: (Intent?) -> Int): Int {
        val token = intent.getStringExtra(REMOVAL_DELIVERY_TOKEN)
        val current = current()
        if (token == null || current == null || intent.action != DownloadService.ACTION_REMOVE_DOWNLOAD ||
            intent.hasExtra(SAVE_DELIVERY_TOKEN) ||
            !current.removalDelivery.claim(token, shelf, intent.getStringExtra(DownloadService.KEY_CONTENT_ID))) {
            // A malformed, replayed or retired copy must not consume a valid removal or change anything.
            return start(Intent(intent).setAction(DownloadService.ACTION_INIT))
        }
        var accepted = false
        var forwarding = false
        try {
            val admitted = admitCommand(context, intent, shelf)
            forwarding = admitted?.action == DownloadService.ACTION_REMOVE_DOWNLOAD
            val result = start(admitted)
            accepted = forwarding
            return result
        } finally {
            // A service can throw after manager.removeDownload: never report that row as unchanged.
            current.removalDelivery.complete(token, accepted, unconfirmed = forwarding && !accepted)
        }
    }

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
    @Suppress("DEPRECATION")
    internal fun admitCommand(context: Context, intent: Intent?, shelf: Shelf? = null): Intent? {
        check(Looper.myLooper() == Looper.getMainLooper()) { "Download command admission requires main" }
        val action = intent?.action ?: return intent
        fun refused(message: String): Intent {
            notice(context, message)
            return Intent(intent).setAction(DownloadService.ACTION_INIT)
        }
        // Never reaches Media3, token or no token: with retained rows left out of the manager
        // ([ManagerStartupIndex]) these bulk commands would act on only part of the index. Muon sends
        // neither; its Remove all sends a checked removal per row.
        if (action in unsupportedActions)
            return refused("Muon doesn't support that download command, so nothing was changed.")
        // Read the old row as well: Media3 Add/Remove can hydrate a row omitted at startup. Failure
        // refuses the command, rather than accounting only the small new Add or the Remove's ID.
        if (action == DownloadService.ACTION_ADD_DOWNLOAD || action == DownloadService.ACTION_REMOVE_DOWNLOAD) {
            val incoming = if (action == DownloadService.ACTION_ADD_DOWNLOAD)
                intent.getParcelableExtra<DownloadRequest>(DownloadService.KEY_DOWNLOAD_REQUEST) else null
            val id = incoming?.id ?: intent.getStringExtra(DownloadService.KEY_CONTENT_ID)
            val admitted = shelf != null && shelf.manager.isInitialized && id != null &&
                (action != DownloadService.ACTION_ADD_DOWNLOAD || incoming != null) && runCatching {
                    val previous = shelf.manager.downloadIndex.getDownload(id)?.request
                    shelf.serviceCommandBudget.admit(shelf.manager, incoming, previous)
                }.getOrDefault(false)
            if (!admitted) {
                return refused("Saved-copy work is initializing or at its limit. That change wasn't queued; " +
                    "existing copies were kept. Retry when current work finishes, or select fewer songs.")
            }
        }
        return intent
    }

    /** An unavailable card keeps its downloads, and shared bytes stay ([soleOwner]). */
    fun removeAll(context: Context) {
        val store=commandStore(context) ?: return
        if (store.removalDelivery.busy) {
            notice(context, "Saved copies are still being removed, so nothing more was. Try again when that finishes.")
            return
        }
        val app = context.applicationContext
        prepareRemoval(app, store) {
            val plan = removeAllNow(app)
            if (plan.busy) notice(app, "Saved storage is busy, so some copies could not be removed. Try again later.")
            if (!store.phone.available())
                notice(app, "Saved copies couldn't be read. Try again or restart Muon.")
            else if (store.card?.available() == false)
                notice(app, "The SD card isn't available, so its saved copies weren't removed.")
            if (plan.kept > 0) notice(app, "${plan.kept} saved ${if (plan.kept == 1) "copy was" else "copies were"} kept: " +
                "Muon can't safely remove them in their current state.")
            if (plan.later > 0 && plan.sent == 0) notice(app, "${plan.later} saved " +
                "${if (plan.later == 1) "copy wasn't" else "copies weren't"} removed and " +
                "${if (plan.later == 1) "is" else "are"} unchanged. Try again later.")
            if (plan.unreadableShelves > 0) notice(app, BULK_REMOVAL_UNREADABLE)
        }
    }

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
    internal fun removeAllNow(context: Context): RemoveAllPlan {
        val store = current() ?: return RemoveAllPlan(0, 0, busy = true)
        if (store.removalDelivery.busy) return RemoveAllPlan(0, 0, busy = true)
        val selection = RemovalSelection()
        var kept = 0
        var later = 0
        var unreadable = 0
        for (shelf in availableShelves(store.shelves)) {
            // A whole census is required; a partial read sends nothing from this shelf.
            val local = RemovalSelection()
            var localKept = 0
            var localLater = 0
            val complete = runCatching {
                val census = IndexCensus.read(shelf.manager.downloadIndex)
                for (row in census.rows) {
                    if (row.state == Download.STATE_REMOVING) continue
                    if (!census.soleOwner(row.id)) localKept++
                    else if (!local.take(shelf, row.id)) localLater++
                }
            }.isSuccess
            if (!complete) { unreadable++; continue }
            kept += localKept
            later += localLater
            for (target in local.targets) if (!selection.take(target.shelf, target.id)) later++
        }
        val targets = selection.targets
        if (targets.isEmpty()) return RemoveAllPlan(0, kept, later, false, unreadable)
        val app = context.applicationContext
        val count = targets.size
        val begun = store.removalDelivery.begin(targets, sendRemoval(context)) { result ->
            removalDeliveryMessage(result, single = false, later = later)?.let {
                notice(app, it + if (unreadable > 0) " $BULK_REMOVAL_UNREADABLE" else "")
            }
        }
        return if (begun) RemoveAllPlan(count, kept, later, false, unreadable)
            else RemoveAllPlan(0, kept, later + count, true, unreadable)
    }
}
