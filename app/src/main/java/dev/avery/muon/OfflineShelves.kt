@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import android.content.Context
import android.os.Environment
import android.os.Handler
import android.os.Looper
import androidx.media3.database.DatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadService
import java.io.File
import java.util.concurrent.Executors

/**
 * Where downloads are kept: the phone's own storage, or a removable SD card. Each has its own cache, its
 * own download index and its own service. A card that is unavailable is skipped by new decisions
 * ([ShelfState]); whether its downloads survive removal is not established.
 */
internal class Shelf(val cache: SimpleCache, val manager: DownloadManager,
    val service: Class<out DownloadService>, val audio: SavedAudio, private val present: () -> Boolean = { true }) : ShelfState {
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

    override fun available(): Boolean = runCatching(present).getOrDefault(false)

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
        fun of(download: Download) = DownloadStatus(download.request.id, download.state, download.bytesDownloaded)
    }
}

/** A mounted removable SD card's folder for Muon, if there is one. Muon needs no permission for it. */
internal fun cardFolder(context: Context): File? = context.getExternalFilesDirs(null).drop(1).firstOrNull {
    it != null && runCatching { Environment.isExternalStorageRemovable(it) &&
        Environment.getExternalStorageState(it) == Environment.MEDIA_MOUNTED }.getOrDefault(false)
}

/** The card's name as Android shows it ("SanDisk SD card"), or a plain one. */
internal fun cardDescription(context: Context, folder: File): String = runCatching {
    context.getSystemService(android.os.storage.StorageManager::class.java)?.getStorageVolume(folder)?.getDescription(context)
}.getOrNull() ?: "SD card"

/**
 * The card's cache, or null when it cannot open (foreign files, I/O error): Muon then runs with no card
 * shelf rather than losing the phone's too. A cache that failed to initialize is released, which
 * frees its folder for a later start.
 */
internal fun openCardCacheShelf(folder: File, database: DatabaseProvider): SimpleCache? {
    var cache: SimpleCache? = null
    return try {
        SimpleCache(folder, NoOpCacheEvictor(), database).also { cache = it; it.checkInitialization() }
    } catch (_: Exception) {
        cache?.let { runCatching { it.release() } }
        null
    }
}

internal fun prepareLegacyStorage(
    context: Context,
    owner: StorageStartup<OfflineStore.PreparedStorage>.Opening,
): OfflineStore.PreparedStorage {
    check(Looper.myLooper() != Looper.getMainLooper()) { "Native storage preparation requires a worker" }
    deleteRetiredStorageFiles(context.noBackupFilesDir)
    val prefs = context.getSharedPreferences("storage", Context.MODE_PRIVATE)
    val database = owner.own { PreservingMediaDatabase(context) }
    val limit = prefs.getLong("cacheLimit", DEFAULT_CACHE_LIMIT)
    val main = Handler(Looper.getMainLooper())
    val files = context.filesDir.canonicalFile
    val workers = owner.own { Executors.newSingleThreadExecutor() }
    val extras = owner.own {
        PlayedExtras(
            DownloadArt(File(files, "played-art"), salt = PLAYED_ENTRY_SALT),
            SavedLyrics(File(files, "played-lyrics"), PLAYED_ENTRY_SALT),
            workers,
        ) { url, identity -> ArtworkStore.disk(context).read(url, identity) }
    }
    extras.report = { bytes -> main.post { PlayedCacheState.extras = bytes } }
    // Nothing played is evicted until the phone index has been read ([PlayedClaims]).
    val claims = PlayedClaims()
    val played = owner.own {
        PlayedSongEvictor(limit, claims::removable, side = extras) { used -> main.post { PlayedCacheState.audio = used } }
    }
    fun sweep(cache: SimpleCache, index: String, spare: (String) -> Boolean) {
        // No manager, download or reader exists yet. The raw index, since RetainedDownloadIndex rewrites rows.
        runCatching { sweepOrphans(cache, DefaultDownloadIndex(database, index), spare) }
    }
    val phoneCache = owner.own { SimpleCache(File(context.filesDir, "downloads"), played, database) }
    phoneCache.checkInitialization() // Includes the real cache initializer; never wait on main.
    sweep(phoneCache, "") { it.startsWith(PLAYED_PREFIX) }
    runCatching { extras.sweep(phoneCache.keys.filter { it.startsWith(PLAYED_PREFIX) }) }
    extras.cache = phoneCache
    val phone = OfflineStore.PreparedShelf(phoneCache, "", MuonDownloadService::class.java) { true }
    val folder = cardFolder(context)
    val card = folder?.let { dir ->
        openCardCacheShelf(File(dir, "downloads"), database)?.let { cache ->
            owner.own { cache }
            sweep(cache, "card") { false }
            OfflineStore.PreparedShelf(cache, "card", MuonCardDownloadService::class.java) { cardPresent(dir) }
        }
    }
    val art = owner.own { DownloadArt(File(files, "downloads-art")) }
    val artwork = owner.own {
        DownloadArtworkWork(workers, art::fetchEntry, art::removeEntry, knownRejectionBeforeSubmission = true)
    }
    val lyrics = owner.own { SavedLyrics(File(files, "downloads-lyrics"), SAVED_ENTRY_SALT) }
    // Both indexes, the card's even while it is out; a failed read keeps every file.
    runCatching {
        val ids = HashSet<String>()
        for (index in listOf("", "card")) forEachIndexRow(DefaultDownloadIndex(database, index)) { ids += it.id }
        lyrics.sweep(ids)
    }
    val lyricsWork = owner.own {
        DownloadArtworkWork(workers, lyrics::fetch, lyrics::remove, knownRejectionBeforeSubmission = true)
    }
    return OfflineStore.PreparedStorage(
        context, prefs, database, limit, claims, played, phone, card, folder, art, artwork,
        lyrics, lyricsWork, extras,
    )
}

internal fun bindPreparedStorage(
    ready: OfflineStore.PreparedStorage,
    owner: StorageStartup<OfflineStore.Store>.Opening,
    watch: (Shelf, OfflineStore.Store, Handler) -> Unit,
): OfflineStore.Store {
    check(Looper.myLooper() == Looper.getMainLooper()) { "Download managers require main" }
    owner.own { ready } // Retain the complete prepared root even if binding fails partway.
    val context = ready.context; val prefs = ready.prefs; val database = ready.database
    val limit = ready.limit; val claims = ready.claims; val played = ready.played; val art = ready.art
    val artwork = ready.artwork; val lyricsWork = ready.lyricsWork; val main = Handler(Looper.getMainLooper())
    PlayedCacheState.limit = limit
    fun shelf(prepared: OfflineStore.PreparedShelf): Shelf {
        val index = prepared.index; val cache = prepared.cache
        val downloads = CacheDataSource.Factory().setCache(cache)
            .setUpstreamDataSourceFactory(OkHttpDataSource.Factory(Transport.client))
        val manager = owner.own {
            DownloadManager(
                context,
                ManagerStartupIndex(
                    RetainedDownloadIndex(
                        DefaultDownloadIndex(database, index),
                        File(context.cacheDir, "muon-retained-startup-${index.ifEmpty { "phone" }}.ids"),
                    ),
                ),
                // Direct executor: each download runs on the manager's own task thread.
                DefaultDownloaderFactory(downloads, java.util.concurrent.Executor { it.run() }),
            )
        }
        manager.maxParallelDownloads = 2
        return Shelf(cache, manager, prepared.service, prepared.present)
    }
    val phone = shelf(ready.phone)
    lateinit var made: OfflineStore.Store
    val summary = DownloadSummaryTracker(
        phone = phone,
        otherCard = { made.card },
        removeOwnExtras = { id ->
            artwork.remove(id)
            lyricsWork.remove(id)
        },
        publishMarks = { done, bytes ->
            DownloadMarks.revision++
            DownloadMarks.done = done
            DownloadMarks.bytes = bytes
        },
    )
    made = OfflineStore.Store(
        phone, art, played, prefs, database,
        { summary.record(null, it) },
        { summary.removed(null, it) },
        artwork, claims, ready.lyrics, lyricsWork, ready.extras,
    )
    made.summary = summary
    ready.card?.let { made.card = shelf(it); made.cardFolder = ready.cardFolder }
    watch(phone, made, main)
    made.card?.let { watch(it, made, main) }
    OfflineStore.saver.execute {
        claims.read(phone.manager.downloadIndex)
        if (claims.known) OfflineStore.playedWork.resize { played.resize(limit) }
    }
    return made
}

/** Reports one shelf's downloads to the UI. */
internal fun watchShelf(shelf: Shelf, store: OfflineStore.Store, main: Handler) {
    // Live callbacks and publication run on the application/main looper. The index scan can already
    // be obsolete when posted, so a row with a newer event is not overwritten by it.
    store.bootstrapPending++
    DownloadMarks.summary = DownloadSummaryStatus.Loading
    var changed: HashSet<String>? = HashSet()
    shelf.manager.addListener(object : DownloadManager.Listener {
        override fun onDownloadChanged(m: DownloadManager, download: Download, finalException: Exception?) {
            changed?.add(download.request.id)
            shelf.serviceCommandBudget.onDownloadSettled(m, download)
            val status = DownloadStatus.of(download)
            store.summary?.record(shelf, status) ?: store.record(status)
            if (saveSettled(download.state)) SaveBatches.settled(download.request.id)
        }
        override fun onDownloadRemoved(m: DownloadManager, download: Download) {
            changed?.add(download.request.id)
            shelf.serviceCommandBudget.onDownloadRemoved(m, download)
            SaveBatches.settled(download.request.id)
            OfflineStore.confirmRemovalCallback(shelf.manager.downloadIndex, download.request.id, {
                store.summary?.removed(shelf, download) ?: store.removed(download)
            }) {
                DownloadMarks.countsKnown = false; DownloadMarks.bytesKnown = false
                DownloadMarks.summary = DownloadSummaryStatus.Unavailable
            }
        }
    })
    fun finish(statuses: List<DownloadStatus>?) {
        if (statuses != null) {
            val newer = requireNotNull(changed)
            val batch = statuses.filter { it.id !in newer }
            store.summary?.recordBatch(shelf, batch) ?: batch.forEach(store.record)
        }
        changed = null
        store.bootstrapFailed = store.bootstrapFailed || statuses == null
        store.bootstrapPending--
        DownloadMarks.summary = when {
            store.bootstrapPending > 0 -> DownloadSummaryStatus.Loading
            store.bootstrapFailed -> DownloadSummaryStatus.Unavailable
            else -> DownloadSummaryStatus.Ready
        }
    }
    // One-shot: shut down once the scan is submitted. An orderly shutdown still lets it run and post.
    val bootstrap = Executors.newSingleThreadExecutor()
    try {
        bootstrap.execute {
            val statuses = runCatching {
                ArrayList<DownloadStatus>().also { statuses ->
                    shelf.manager.downloadIndex.getDownloads().use { cursor ->
                        while (cursor.moveToNext()) statuses += DownloadStatus.of(cursor.download)
                    }
                }
            }.getOrNull()
            main.post { finish(statuses) }
        }
    } finally { bootstrap.shutdown() }
}

/**
 * Tracks completed download counts and running byte total on the main looper, reading at most the
 * other shelf once when a same-ID row could still exist there.
 */
internal class DownloadSummaryTracker(
    private val phone: Shelf,
    private val otherCard: () -> Shelf?,
    private val removeOwnExtras: (String) -> Unit,
    private val publishMarks: (done: Long, bytes: Long) -> Unit,
) {
    private enum class RowState { Absent, Unfinished, Completed, Unknown }

    private val completed = HashMap<String, Long>()
    private var totalBytes = 0L

    fun record(source: Shelf?, status: DownloadStatus) {
        applyStatus(source, status)
        publishMarks(completed.size.toLong(), totalBytes)
    }

    fun recordBatch(source: Shelf?, statuses: List<DownloadStatus>) {
        if (statuses.isEmpty()) return
        for (status in statuses) applyStatus(source, status)
        publishMarks(completed.size.toLong(), totalBytes)
    }

    fun removed(source: Shelf?, download: Download) {
        val id = download.request.id
        val needsOwnCleanup = id.startsWith(NEW_SAVE_PREFIX)
        val inCompleted = id in completed
        if (!inCompleted && !needsOwnCleanup) {
            publishMarks(completed.size.toLong(), totalBytes)
            return
        }
        val otherState = otherRowState(source, id)
        if (otherState == RowState.Completed) {
            publishMarks(completed.size.toLong(), totalBytes)
            return
        }
        // Only a cover/lyrics this entry owns goes with it, and only once no row of its ID is left anywhere.
        if (needsOwnCleanup && otherState == RowState.Absent) removeOwnExtras(id)
        if (inCompleted) completed.remove(id)?.let { totalBytes -= it }
        publishMarks(completed.size.toLong(), totalBytes)
    }

    private fun applyStatus(source: Shelf?, status: DownloadStatus) {
        val id = status.id
        if (status.state == Download.STATE_COMPLETED) {
            val previous = completed.put(id, status.bytesDownloaded)
            totalBytes += status.bytesDownloaded - (previous ?: 0L)
            return
        }
        if (id !in completed) return
        if (otherRowState(source, id) == RowState.Completed) return
        completed.remove(id)?.let { totalBytes -= it }
    }

    private fun otherRowState(source: Shelf?, id: String): RowState {
        val card = otherCard()
        if (source != null) {
            val other = when {
                source === phone -> card
                card != null && source === card -> phone
                else -> null
            }
            return other?.let { readRow(it, id) } ?: RowState.Absent
        }
        var anyHeld = false
        for (shelf in listOfNotNull(phone, card)) {
            when (readRow(shelf, id)) {
                RowState.Completed -> return RowState.Completed
                RowState.Unfinished, RowState.Unknown -> anyHeld = true
                RowState.Absent -> Unit
            }
        }
        return if (anyHeld) RowState.Unfinished else RowState.Absent
    }

    private fun readRow(shelf: Shelf, id: String): RowState = try {
        when (shelf.manager.downloadIndex.getDownload(id)?.state) {
            null -> RowState.Absent
            Download.STATE_COMPLETED -> RowState.Completed
            else -> RowState.Unfinished
        }
    } catch (_: Exception) {
        RowState.Unknown
    }
}
