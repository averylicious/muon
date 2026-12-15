package dev.avery.muon

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Call
import okhttp3.Request

private const val BULK_REMOVAL_UNREADABLE = "Couldn't check all saved copies. Check storage and retry."

/**
 * Where downloads are kept: the phone's own storage, or a removable SD card. Each has its own cache, its
 * own download index and its own service. A card that is unavailable is skipped by new decisions
 * ([ShelfState]); whether its downloads survive removal is not established.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class Shelf(val cache: SimpleCache, val manager: DownloadManager,
    val service: Class<out DownloadService>, val audio: SavedAudio, private val present: () -> Boolean = { true }) : ShelfState {
    private var admission:SavedStorageBarrier?=null // Bound once by the construction factory, before exposure.
    internal val storagePaused:Boolean get()=admission?.allowsShared==false
    internal val storageAdmission:SavedStorageBarrier? get()=admission
    companion object {
        fun ownedLegacy(cache:SimpleCache,manager:DownloadManager,service:Class<out DownloadService>,
            barrier:SavedStorageBarrier,present:()->Boolean={true},files:DataSource.Factory?=null)=
            Shelf(cache,manager,service,BarrierSavedAudio(LegacySavedAudio(cache,files),barrier),present).also { it.admission=barrier }
    }
    constructor(cache: SimpleCache, manager: DownloadManager, service: Class<out DownloadService>,
        present: () -> Boolean = { true }) : this(cache, manager, service, LegacySavedAudio(cache), present)
    /** Current-process service command/request retention; main-thread use only. */
    internal var serviceCommandBudget = DownloadCommandBudget()

    /**
     * No cache is read or written at all, so no kept copy, even one whose key is exactly the live address,
     * can answer for a live song. Replaceable only by fixtures.
     */
    @Volatile var stream: DataSource.Factory = OkHttpDataSource.Factory(Transport.client)

    /** Reads one saved copy and nothing else: no upstream and no sink, so a missing byte fails. */
    val savedSource: DataSource.Factory get() = audio.source

    @Volatile private var playedSourceUncertain:PlayedCopyWriter?=null
    internal val hasUncertainPlayedSource:Boolean get()=playedSourceUncertain!=null
    internal fun retainUncertainPlayedSource(owner:PlayedCopyWriter) { if(playedSourceUncertain==null) playedSourceUncertain=owner }
    /** Physical/owner availability for a controller already checking its actual exclusive lease.
     * Ordinary commands use [available], which also refuses a held storage gate. */
    internal fun physicallyAvailable():Boolean = playedSourceUncertain==null && runCatching(present).getOrDefault(false)
    override fun available(): Boolean = !storagePaused && physicallyAvailable()

    override fun completed(id: String): Boolean =
        runCatching { manager.downloadIndex.getDownload(id)?.state == Download.STATE_COMPLETED }.getOrDefault(false)

    override fun holds(id: String): Boolean =
        runCatching { manager.downloadIndex.getDownload(id) != null }.getOrDefault(false)
}

/**
 * Holds no reference to the row it was read from, so a status waiting to be published does not keep the
 * row's request, URI or stored song record alive.
 */
internal data class DownloadStatus(val id: String, val state: Int, val bytesDownloaded: Long) {
    companion object {
        @androidx.annotation.OptIn(UnstableApi::class)
        fun of(download: Download) = DownloadStatus(download.request.id, download.state, download.bytesDownloaded)
    }
}

/** A mounted removable SD card's folder for Muon, if there is one. Muon needs no permission for it. */
internal fun cardFolder(context: Context): File? = context.getExternalFilesDirs(null).drop(1).firstOrNull {
    it != null && runCatching { Environment.isExternalStorageRemovable(it) &&
        Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED }.getOrDefault(false)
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
        val marks: DownloadMarkLedger? = null,
        /** Same process gate for phone/card saved readers and writers. */
        val storageBarrier:SavedStorageBarrier=SavedStorageBarrier()) {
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
    private val playedWork = PlayedCopyWork(copier, copyDeadlines, knownRejectionBeforeSubmission=true)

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

    internal class PreparedShelf(val cache:SimpleCache,val evictor:androidx.media3.datasource.cache.CacheEvictor,
        val index:String,val service:Class<out DownloadService>,val present:()->Boolean)
    internal class PreparedStorage(val context:Context,val prefs:android.content.SharedPreferences,
        val barrier:SavedStorageBarrier,val database:StandaloneDatabaseProvider,val limit:Long,
        val claims:PlayedClaims,val played:PlayedSongEvictor,val phone:PreparedShelf,val card:PreparedShelf?,
        val cardFolder:File?,val art:DownloadArt,val artwork:DownloadArtworkWork,val sizes:DownloadByteTotals,
        val marks:DownloadMarkLedger)

    internal fun prepareLegacy(context:Context,owner:StorageStartup<PreparedStorage>.Opening):PreparedStorage {
        check(Looper.myLooper()!=Looper.getMainLooper()) { "Native storage preparation requires a worker" }
        val prefs=context.getSharedPreferences("storage",Context.MODE_PRIVATE)
        val barrier=owner.own { SavedStorageBarrier() }
        val database=owner.own { PreservingMediaDatabase(context) }
        val limit=prefs.getLong("cacheLimit",DEFAULT_CACHE_LIMIT)
        val main=Handler(Looper.getMainLooper())
        val claims=owner.own { PlayedClaims(context) }
        val order=owner.own { DiskPlayedSpanOrder(File(context.noBackupFilesDir,"played-span-order-v1.db")) }
        val played=owner.own { PlayedSongEvictor(limit,claims::removable,order) { used -> main.post { PlayedCacheState.used=used } } }
        fun native(folder:File,evictor:androidx.media3.datasource.cache.CacheEvictor,index:String,
            service:Class<out DownloadService>,spare:(String)->Boolean,present:()->Boolean={true}):PreparedShelf {
            val cache=owner.own { SimpleCache(folder,evictor,database) }
            cache.checkInitialization() // Includes the real cache initializer; never wait on main.
            // No manager, download or reader exists yet. The raw index, since RetainedDownloadIndex rewrites rows.
            runCatching { sweepOrphans(cache,DefaultDownloadIndex(database,index),spare) }
            return PreparedShelf(cache,evictor,index,service,present)
        }
        val phone=native(File(context.filesDir,"downloads"),played,"",MuonDownloadService::class.java,
            spare={ it.startsWith(PLAYED_PREFIX) })
        val folder=cardFolder(context)
        // A partial card allocation is not 'no card': keep the failed startup and all actual
        // owners. Retrying with only a phone manager would hide uncertainty over the provider.
        val card=folder?.let { native(File(it,"downloads"),NoOpCacheEvictor(),"card",MuonCardDownloadService::class.java,
            spare={ false }) { cardPresent(it) } }
        val art=owner.own { DownloadArt(File(context.filesDir.canonicalFile,"downloads-art"),barrier=barrier) }
        val workers=owner.own { Executors.newSingleThreadExecutor() }
        val artwork=owner.own { DownloadArtworkWork(workers,art::fetchEntry,art::removeEntry,
            barrier=barrier,knownRejectionBeforeSubmission=true) }
        val sizes=owner.own { DownloadByteTotals(context) }
        val marks=owner.own { DownloadMarkLedger(File(context.noBackupFilesDir,"download-marks-v1.db")) {
            main.post { DownloadMarks.countsKnown=false }
        } }
        return PreparedStorage(context,prefs,barrier,database,limit,claims,played,phone,card,folder,art,artwork,sizes,marks)
    }

    internal fun bindStorage(ready:PreparedStorage,owner:StorageStartup<Store>.Opening):Store {
        check(Looper.myLooper()==Looper.getMainLooper()) { "Download managers require main" }
        owner.own { ready } // Retain the complete prepared root even if binding fails partway.
        val context=ready.context; val prefs=ready.prefs; val barrier=ready.barrier; val database=ready.database
        val limit=ready.limit; val claims=ready.claims; val played=ready.played; val art=ready.art
        val artwork=ready.artwork; val sizes=ready.sizes; val marks=ready.marks; val main=Handler(Looper.getMainLooper())
        PlayedCacheState.limit=limit
        fun shelf(prepared:PreparedShelf):Shelf {
            val index=prepared.index; val evictor=prepared.evictor; val cache=prepared.cache
            val manager=owner.own { DownloadManager(context,ManagerStartupIndex(RetainedDownloadIndex(
                StorageDownloadIndex(DefaultDownloadIndex(database,index),barrier,
                    onUncertain={ (evictor as? PlayedSongEvictor)?.quarantine() }),
                File(context.cacheDir,"muon-retained-startup-${index.ifEmpty { "phone" }}.ids"))),
                LegacyDownloadFactory(cache,OkHttpDataSource.Factory(Transport.client),barrier,
                    onUncertain={ (evictor as? PlayedSongEvictor)?.quarantine() })) }
            manager.maxParallelDownloads=2
            return Shelf.ownedLegacy(cache,manager,prepared.service,barrier,prepared.present)
        }
        val phone=shelf(ready.phone)
        fun record(download: DownloadStatus) {
            val id = download.id
            val mark = when (download.state) {
                Download.STATE_COMPLETED -> DownloadMark.Done
                Download.STATE_QUEUED, Download.STATE_RESTARTING -> DownloadMark.Queued
                Download.STATE_DOWNLOADING -> DownloadMark.Downloading
                else -> null
            }
            DownloadMarks.revision++
            // An older same-ID row on the other shelf can still hold it complete: it stays downloaded.
            if (mark != DownloadMark.Done && listOfNotNull(phone, store?.card).any { it.completed(id) }) return
            marks.put(id, mark)
            DownloadMarks.done = marks.done
            DownloadMarks.countsKnown = marks.known
            if (mark == DownloadMark.Done) sizes.put(id, download.bytesDownloaded) else sizes.remove(id)
            // No cover is fetched here for an older download: one fetched now by its track number could
            // be another song's. A new save fetches its own when it is asked for (see [add]).
            DownloadMarks.bytes = sizes.total
            DownloadMarks.bytesKnown = sizes.known
        }
        fun removed(download: Download) {
            val id = download.request.id
            DownloadMarks.revision++
            // Still kept complete under the same ID on the other shelf.
            if (listOfNotNull(phone, store?.card).any { it.completed(id) }) return
            // Only a cover this entry owns goes with it, and only once no row of its ID is left anywhere.
            // An older download's cover was kept per track number and may belong to other copies, so it is
            // left where it is.
            if (id.startsWith(NEW_SAVE_PREFIX) && listOfNotNull(phone, store?.card).none { it.holds(id) })
                artwork.remove(id)
            marks.put(id, null)
            DownloadMarks.done = marks.done
            DownloadMarks.countsKnown = marks.known
            sizes.remove(id)
            DownloadMarks.bytes = sizes.total
            DownloadMarks.bytesKnown = sizes.known
        }
        val made = Store(phone, art, played, prefs, database, ::record, ::removed, artwork, claims, marks = marks, storageBarrier = barrier)
        ready.card?.let { made.card=shelf(it); made.cardFolder=ready.cardFolder }
        watch(context,phone,made,main)
        made.card?.let { watch(context,it,made,main) }
        saver.execute {
            claims.read(phone.manager.downloadIndex)
            if (claims.known) playedWork.resize(barrier) { played.resize(limit) }
        }
        return made
    }

    /** Reports one shelf's downloads to the UI. */
    private fun watch(context: Context, shelf: Shelf, store: Store, main: Handler) {
        // Live callbacks and publication run on the application/main looper. An index snapshot can
        // already be obsolete when posted; retain newer events until that one bootstrap finishes.
        val snapshot = DownloadBootstrapSnapshot(context)
        store.bootstrapPending++
        DownloadMarks.summary = DownloadSummaryStatus.Loading
        var changed: DownloadBootstrapSnapshot? = snapshot
        shelf.manager.addListener(object : DownloadManager.Listener {
            override fun onDownloadChanged(m: DownloadManager, download: Download, finalException: Exception?) {
                val id = download.request.id
                changed?.changed(id)
                store.record(DownloadStatus.of(download))
            }
            override fun onDownloadRemoved(m: DownloadManager, download: Download) {
                changed?.changed(download.request.id)
                confirmRemovalCallback(shelf.manager.downloadIndex,download.request.id,store.storageBarrier,{
                    store.removed(download)
                }) {
                    DownloadMarks.countsKnown=false; DownloadMarks.bytesKnown=false
                    DownloadMarks.summary=DownloadSummaryStatus.Unavailable
                }
            }
        })
        // One-shot: shut down once the scan is submitted. An orderly shutdown still lets it run and post.
        val bootstrap = Executors.newSingleThreadExecutor()
        try {
            bootstrap.execute {
                // A complete disk spool, then sixteen statuses per main-looper turn. Its separate
                // live-event tombstones cannot be blocked by this worker's native-index cursor.
                snapshot.read(shelf.manager.downloadIndex)
                main.post {
                    fun finish(success: Boolean) {
                        changed = null
                        snapshot.close()
                        store.bootstrapFailed = store.bootstrapFailed || !success
                        store.bootstrapPending--
                        DownloadMarks.summary = when {
                            store.bootstrapPending > 0 -> DownloadSummaryStatus.Loading
                            store.bootstrapFailed -> DownloadSummaryStatus.Unavailable
                            else -> DownloadSummaryStatus.Ready
                        }
                    }
                    fun publish(offset: Long) {
                        try {
                            val batch = snapshot.page(offset)
                            if (batch.isEmpty()) { finish(true); return }
                            for (status in batch) if (snapshot.unchanged(status.id)) store.record(status)
                            if (offset > Long.MAX_VALUE - batch.size) { finish(false); return }
                            main.post { publish(offset + batch.size) }
                        } catch (_: Exception) { finish(false) }
                    }
                    publish(0)
                }
            }
        } finally { bootstrap.shutdown() }
    }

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
     */
    fun copyPlayed(context: Context, id: String, song: ByteArray?) {
        if (song == null || isSavedHandle(id)) return
        val store = current() ?: return
        playedWork.copy(id, store.storageBarrier) { owner ->
            runCatching {
                // Not before the phone index has been read: a fresh key must be one no row names.
                if (owner.isCancelled || !store.playedClaims.known || hasPlayedCopyFrom(store, id, song)) return@runCatching
                val call = AtomicReference<Call?>()
                val writer = AtomicReference<PlayedCopyWriter?>()
                owner.onCancel { writer.get()?.cancel(); call.get()?.cancel() }
                val origin = id.substringBeforeLast('/')
                val number = id.substringAfterLast('/')
                val url = ServerEndpoint.parse(origin).url("/api1/fileopus/$number")
                val key = playedKey(newSaveId { candidate ->
                    store.phone.audio.contains(playedKey(candidate)) || !store.playedClaims.removable(playedKey(candidate))
                })
                val upstream = OkHttpDataSource.Factory(object : Call.Factory {
                    override fun newCall(request: Request): Call {
                        val made = Transport.client.newCall(request)
                        call.set(made)
                        if (owner.isCancelled) made.cancel()
                        return made
                    }
                })
                store.phoneCache.applyContentMetadataMutations(key, ContentMetadataMutations()
                    .set(SONG_METADATA, song).set(SAVED_FROM_METADATA, id))
                val source = CacheDataSource.Factory().setCache(store.phoneCache)
                    .setUpstreamDataSourceFactory(upstream).createDataSourceForDownloading()
                try {
                    copyPlayedWithinLimit(source, DataSpec.Builder().setUri(Uri.parse(url)).setKey(key).build(),
                        onWriterCreated = { copy ->
                            writer.set(copy)
                            if (owner.isCancelled) copy.cancel()
                        }) { store.prefs.getLong("cacheLimit", DEFAULT_CACHE_LIMIT) }
                } catch (failure: Throwable) {
                    if(failure is PlayedCopyCloseUncertain) {
                        store.storageBarrier.invalidate()
                        store.phone.retainUncertainPlayedSource(failure.owner)
                        store.played.quarantine()
                        playedWork.quarantine(failure.owner)
                        throw failure // Unknown close grants no deletion, retry or live owner swap.
                    }
                    // The key was made for this copy alone, on this worker, in no cache and named by no row,
                    // and no Muon writer gives a row a played-copy key, so nothing else owns it.
                    if (store.playedClaims.removable(key)) runCatching { store.phoneCache.removeResource(key) }
                    throw failure
                }
            }
        }
    }

    private fun hasPlayedCopyFrom(store: Store, id: String, song: ByteArray): Boolean = runCatching {
        fun matches(key: String): Boolean {
            if (!key.startsWith(playedKey(NEW_SAVE_PREFIX))) return false
            val state=store.phone.audio.inspect(key)
            return state.metadata.get(SAVED_FROM_METADATA, null as String?) == id &&
                state.metadata.get(SONG_METADATA, null as ByteArray?)?.contentEquals(song) == true &&
                state.coverage==SavedCoverage.Full
        }
        if (store.played.hasDiskOrder) store.played.anyKey(::matches) else store.phoneCache.keys.any(::matches)
    }.getOrDefault(false)

    fun setCacheLimit(context: Context, limit: Long) {
        val store = commandStore(context) ?: return
        store.prefs.edit().putLong("cacheLimit", limit).apply()
        PlayedCacheState.limit = limit
        playedWork.resize(store.storageBarrier) { store.played.resize(limit) }
    }

    /**
     * Downloads stay. A played-copy key a download row also names is kept ([PlayedClaims]): its bytes are
     * that row's too. Before the phone index is read, nothing goes.
     */
    fun clearPlayed(context: Context) {
        val store = commandStore(context) ?: return
        val cache = store.phoneCache
        playedWork.clear(store.storageBarrier) {
            runCatching {
                if (store.played.hasDiskOrder) store.played.clear()
                else cache.keys.filter { it.startsWith(PLAYED_PREFIX) && store.playedClaims.removable(it) }.forEach(cache::removeResource)
            }
        }
    }

    /** Every row, in every state, as names and states only. A failed read throws. Off the main thread. */
    private fun readCensus(context: Context, shelf: Shelf): DiskOwnershipCensus =
        DiskOwnershipCensus.read(context, shelf.manager.downloadIndex,shelf.storageAdmission)

    private val saver = Executors.newSingleThreadExecutor()

    /**
     * Every copy is a new, independent entry with its own request ID and cache key, never one already used
     * by a row or a cached resource on either shelf, so an older copy of the same track number is neither
     * replaced nor merged into, and its bytes stay. Its cover is fetched once the save is accepted, from the
     * address it is saved from, and kept as that entry's own. With the card chosen but unavailable, nothing
     * is queued anywhere.
     */
    fun add(context: Context, endpoint: ServerEndpoint, tracks: List<TauonTrack>) {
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
                    val requests = runCatching {
                        val budget = DownloadRequestBudget(DOWNLOAD_REQUEST_BYTES)
                        takenNames(context, store).use { taken ->
                            playable.map { track ->
                                newSaveRequest(taken, endpoint, track).also { (request, _) ->
                                    check(budget.fits(request)) { "Save request budget exceeded" }
                                    budget.commit(request)
                                }
                            }
                        }
                    }.getOrNull()
                    if (requests == null) {
                        notice(context, "Muon couldn't prepare these copies. Nothing was queued. Try again or select fewer songs.")
                        return@execute
                    }
                    val app = context.applicationContext
                    val tokens = store.saveDelivery.begin(shelf, requests, store.artwork::fetch) { result ->
                        store.savePreparation.set(false)
                        notice(app, saveDeliveryMessage(result))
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
    internal fun takenNames(context: Context, store: Store): SavedNameRegistry {
        val taken = SavedNameRegistry.open(context,store.storageBarrier)
        try {
            for (shelf in store.shelves) {
                forEachIndexRow(shelf.manager.downloadIndex) { taken.add(it.id); taken.add(it.key) }
                // Media3 copies its native key set here. Insert one name at a time rather than
                // unioning that snapshot with every other shelf's names in a second Java HashSet.
                for (key in shelf.cache.keys) taken.add(key)
            }
            return taken
        } catch (failure: Throwable) {
            taken.close()
            throw failure
        }
    }

    /**
     * The request, under a fresh name not in [taken] (then added to it), and the cover address it is saved
     * from. The name says nothing about the audio.
     */
    internal fun newSaveRequest(taken: SavedNameRegistry, endpoint: ServerEndpoint, track: TauonTrack): Pair<DownloadRequest, String> {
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
     * A shelf that fails to read is left out. Reads the indexes: call it off the main thread.
     */
    fun savedEntries(context: Context): List<SavedEntry> {
        val store = get(context)
        val entries = ArrayList<SavedEntry>()
        val shelves = listOfNotNull(SavedShelf.Phone to store.phone,
            store.card?.takeIf { it.available() }?.let { SavedShelf.Card to it })
        for ((name, shelf) in shelves) runCatching {
            entries += savedInventory(name, shelf.manager.downloadIndex, shelf.audio,
                played = store.playedClaims.takeIf { name == SavedShelf.Phone }) { store.art.hasEntry(it) }
        }
        return sortSaved(entries)
    }

    /** Stream the current display inventory, optionally hydrating only a bounded locator set. Off main.
     * Failure propagates so a catalog rebuild/page never publishes a partial shelf as success.
     */
    internal fun projectSavedEntries(context: Context, include: (SavedRef) -> Boolean = { true },
        checkpoint: () -> Unit = {}, emit: (SavedEntry) -> Unit) {
        val store = get(context)
        val shelves = listOfNotNull(SavedShelf.Phone to store.phone,
            store.card?.takeIf { it.available() }?.let { SavedShelf.Card to it })
        for ((name, shelf) in shelves) {
            checkpoint()
            forEachSavedEntry(name, shelf.manager.downloadIndex, shelf.audio,
                if (name == SavedShelf.Phone) store.playedClaims else null,
                { store.art.hasEntry(it) }, include, checkpoint,
                playedKeys = if (name == SavedShelf.Phone && store.played.hasDiskOrder) store.played::forEachKey else null,
                emit = { entry -> emit(if (entry.ref.source == SavedSource.Download)
                    entry.copy(mark = store.marks?.get(entry.ref.requestId)) else entry) })
            if (!shelf.available()) throw java.io.IOException("Saved storage changed; refresh your copies")
        }
    }

    /** Connect's playable-copy count, without constructing a sorted saved library. Off main. */
    fun savedCompleteCount(context: Context): Long {
        val store = get(context)
        val shelves = listOfNotNull(SavedShelf.Phone to store.phone,
            store.card?.takeIf { it.available() }?.let { SavedShelf.Card to it })
        return shelves.sumOf { (name, shelf) ->
            // Match savedEntries: a failed shelf contributes nothing, never its partial scan.
            runCatching { countCompleteSavedCopies(name, shelf.manager.downloadIndex, shelf.audio,
                includePlayed = name == SavedShelf.Phone,
                playedKeys = if (name == SavedShelf.Phone && store.played.hasDiskOrder) store.played::forEachKey else null) }.getOrDefault(0L)
        }
    }

    /**
     * Whether [ref] names a saved copy that is here now: a row on its shelf whose key is the one named, or
     * a played copy in the phone's cache. Reads one index row, so it is called off the main thread. Existence
     * only: it says nothing about what the audio is.
     */
    fun admitsSaved(context: Context, ref: SavedRef): Boolean = runCatching {
        val store = get(context)
        when (ref.source) {
            SavedSource.Played -> store.phone.audio.contains(ref.key)
            SavedSource.Download -> {
                val shelf = (if (ref.shelf == SavedShelf.Card) store.card else store.phone) ?: return@runCatching false
                if (!shelf.available()) return@runCatching false
                val download = shelf.manager.downloadIndex.getDownload(ref.requestId) ?: return@runCatching false
                download.state != Download.STATE_REMOVING &&
                    (download.request.customCacheKey ?: download.request.uri.toString()) == ref.key
            }
        }
    }.getOrDefault(false)

    /** Do not release admission merely because the UI closes; it covers the pending task and its actual exit,
     * before bounded service delivery.
     */
    private fun prepareRemoval(app: Context, store: Store, work: () -> Unit) {
        // No blanket removalDelivery.busy refusal here: played copies do not need a service batch, so
        // the download route checks it itself.
        if (!store.removalPreparation.compareAndSet(false, true)) {
            notice(app, "A removal is already pending. Try again when it finishes.")
            return
        }
        try {
            saver.execute {
                try { work() }
                finally { store.removalPreparation.set(false) }
            }
        } catch (_: java.util.concurrent.RejectedExecutionException) {
            store.removalPreparation.set(false)
            notice(app, "Muon couldn't queue that removal. Try again.")
        }
    }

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
     * source row is gone before erasing app-owned marks/cover decisions. */
    internal fun confirmRemovalCallback(index:androidx.media3.exoplayer.offline.DownloadIndex,id:String,
        barrier:SavedStorageBarrier,confirmed:()->Unit,unavailable:()->Unit) {
        val permit=try { barrier.shared() } catch(_:java.io.IOException) { unavailable(); return }
        var uncertain=false
        try {
            permit.check()
            if(index.getDownload(id)!=null) { unavailable(); return }
            permit.check(); confirmed(); permit.check()
        } catch(failure:Throwable) {
            uncertain=true; permit.quarantine(arrayOf(index,id,confirmed,failure))
            unavailable()
        } finally { if(!uncertain) permit.close() }
    }

    internal fun removePlayedCopy(key:String,cache:androidx.media3.datasource.cache.Cache,
        barrier:SavedStorageBarrier,removable:(String)->Boolean,onUncertain:()->Unit):SavedRemoval {
        val permit=try { barrier.shared() } catch(_:java.io.IOException) { return SavedRemoval.Busy }
        var uncertain=false
        try {
            permit.check()
            val allowed=try { removable(key) } catch(_:PlayedClaimsUnavailable) { return SavedRemoval.Unavailable }
            if(!allowed) return SavedRemoval.NotOwned
            cache.removeResource(key)
            permit.check()
            return SavedRemoval.Sent
        } catch(failure:Throwable) {
            uncertain=true
            permit.quarantine(arrayOf(cache,key,failure))
            try { onUncertain() } catch(callback:Throwable) { if(callback!==failure) failure.addSuppressed(callback) }
            return SavedRemoval.Failed
        } finally { if(!uncertain) permit.close() }
    }

    /** Calling thread; reads one index row. */
    internal fun removeSavedNow(context: Context, ref: SavedRef): SavedRemoval {
        val store = current() ?: return SavedRemoval.Busy
        if (ref.source == SavedSource.Played) {
            store.playedClaims.prepareRemoval(store.phone.manager.downloadIndex)
            return removePlayedCopy(ref.key,store.phoneCache,store.storageBarrier,store.playedClaims::removableForRemoval) {
                store.played.quarantine()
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

    /** Every service command that can add, remove, start or restart work. */
    private val changingActions = setOf(DownloadService.ACTION_ADD_DOWNLOAD, DownloadService.ACTION_REMOVE_DOWNLOAD,
        DownloadService.ACTION_REMOVE_ALL_DOWNLOADS, DownloadService.ACTION_RESUME_DOWNLOADS,
        DownloadService.ACTION_SET_STOP_REASON, DownloadService.ACTION_SET_REQUIREMENTS)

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
     * before admission. It then passes the same admission as any removal (storage gate and budget).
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
     * The command a download service may pass on to Media3 now. While a shelf's storage gate or played-copy
     * source refuses, a command that could add, remove, start or restart a download becomes a copy that
     * changes nothing, with the same extras (so a foreground start still shows its notification), and the
     * refusal is said; it is not kept to run later. Called on the main thread, before
     * DownloadService.onStartCommand; never makes a store. Pausing passes unchanged; Add/Remove also
     * require initialized, bounded manager admission.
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
        // Refuse before manager budgets are touched.
        if(shelf?.storagePaused==true && action in changingActions) {
            return refused("Saved-copy storage is draining or unavailable, so nothing was changed. " +
                "Existing copies were kept; retry after work finishes or fully restart Muon.")
        }
        if(shelf?.hasUncertainPlayedSource==true && action in changingActions) {
            return refused("Saved-copy storage is paused because a played-copy source couldn't close. " +
                "Existing copies were kept; fully stop Muon before trying again.")
        }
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
            // A whole, closed disk census is required; a partial read/close sends nothing from this shelf.
            val local = RemovalSelection()
            var localKept = 0
            var localLater = 0
            val complete = runCatching {
                readCensus(context, shelf).use { census ->
                    census.forEachRow { row ->
                        if (row.state != Download.STATE_REMOVING) {
                            if (!census.soleOwner(row.id)) localKept++
                            else if (!local.take(shelf, row.id)) localLater++
                        }
                        true
                    }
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

/** The card's name as Android shows it ("SanDisk SD card"), or a plain one. */
internal fun cardDescription(context: Context, folder: File): String = runCatching {
    context.getSystemService(android.os.storage.StorageManager::class.java)?.getStorageVolume(folder)?.getDescription(context)
}.getOrNull() ?: "SD card"
