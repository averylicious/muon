@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import android.content.Context
import android.os.Environment
import android.os.Handler
import android.os.Looper
import androidx.media3.database.DatabaseProvider
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.DefaultDownloadIndex
import androidx.media3.exoplayer.offline.DefaultDownloaderFactory
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadIndex
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadService
import androidx.media3.exoplayer.offline.DownloaderFactory
import java.io.File
import java.util.concurrent.Executors

private const val SAVE_MAX_CONSECUTIVE_FAILURES = 8

/**
 * Where downloads are kept: the phone's own storage, or a removable SD card. Each has its own cache, its
 * own download index and its own service. A card that is unavailable is skipped by new decisions
 * ([ShelfState]); whether its downloads survive removal is not established.
 */
internal class Shelf(val cache: SimpleCache, val manager: DownloadManager,
    val service: Class<out DownloadService>, val audio: SavedAudio, private val present: () -> Boolean = { true }) : ShelfState {
    constructor(cache: SimpleCache, manager: DownloadManager, service: Class<out DownloadService>,
        present: () -> Boolean = { true }) : this(cache, manager, service, LegacySavedAudio(cache), present)

    // Save IDs handed to the manager and not yet reported back by onDownloadChanged, with their song key.
    private val pendingAdds = HashMap<String, SavedSongKey>()
    fun trackPendingAdds(entries: Map<String, SavedSongKey>) = synchronized(pendingAdds) { pendingAdds.putAll(entries) }
    fun clearPendingAdd(id: String) = synchronized(pendingAdds) { pendingAdds.remove(id) }
    fun snapshotPendingAdds(): List<String> = synchronized(pendingAdds) { pendingAdds.keys.toList() }
    fun snapshotPendingKeys(): Set<SavedSongKey> = synchronized(pendingAdds) { pendingAdds.values.toSet() }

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
internal data class DownloadStatus(val id: String, val state: Int, val bytesDownloaded: Long,
    val song: SavedSongKey? = null) {
    companion object {
        fun of(download: Download) = DownloadStatus(download.request.id, download.state, download.bytesDownloaded,
            download.songKey())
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

internal fun prepareLegacyStorage(context: Context): OfflineStore.PreparedStorage {
    check(Looper.myLooper() != Looper.getMainLooper()) { "Native storage preparation requires a worker" }
    deleteRetiredStorageFiles(context.noBackupFilesDir)
    val prefs = context.getSharedPreferences("storage", Context.MODE_PRIVATE)
    val database = StandaloneDatabaseProvider(context)
    val limit = prefs.getLong("cacheLimit", DEFAULT_CACHE_LIMIT)
    val main = Handler(Looper.getMainLooper())
    val files = context.filesDir.canonicalFile
    val workers = Executors.newSingleThreadExecutor()
    val extras = PlayedExtras(
        DownloadArt(File(files, "played-art"), salt = PLAYED_ENTRY_SALT),
        SavedLyrics(File(files, "played-lyrics"), PLAYED_ENTRY_SALT),
        workers,
    ) { url, identity -> ArtworkStore.disk(context).read(url, identity) }
    extras.report = { bytes -> main.post { PlayedCacheState.extras = bytes } }
    // Nothing played is evicted until the phone index has been read ([PlayedClaims]).
    val claims = PlayedClaims()
    val played = PlayedSongEvictor(limit, claims::removable, side = extras) { used -> main.post { PlayedCacheState.audio = used } }
    fun sweep(cache: SimpleCache, index: String, spare: (String) -> Boolean) {
        // No manager, download or reader exists yet. The raw index, since RetainedDownloadIndex rewrites rows.
        runCatching { sweepOrphans(cache, DefaultDownloadIndex(database, index), spare) }
    }
    val phoneCache = SimpleCache(File(context.filesDir, "downloads"), played, database)
    phoneCache.checkInitialization() // Includes the real cache initializer; never wait on main.
    sweep(phoneCache, "") { it.startsWith(PLAYED_PREFIX) }
    runCatching { extras.sweep(phoneCache.keys.filter { it.startsWith(PLAYED_PREFIX) }) }
    extras.cache = phoneCache
    val phone = OfflineStore.PreparedShelf(phoneCache, "", MuonDownloadService::class.java) { true }
    val folder = cardFolder(context)
    val card = folder?.let { dir ->
        openCardCacheShelf(File(dir, "downloads"), database)?.let { cache ->
            sweep(cache, "card") { false }
            OfflineStore.PreparedShelf(cache, "card", MuonCardDownloadService::class.java) { cardPresent(dir) }
        }
    }
    val art = DownloadArt(File(files, "downloads-art"))
    val artwork = DownloadArtworkWork(workers, art::fetchEntry, art::removeEntry)
    val lyrics = SavedLyrics(File(files, "downloads-lyrics"), SAVED_ENTRY_SALT)
    sweepDownloadExtras(database, art, lyrics)
    val lyricsWork = DownloadArtworkWork(workers, lyrics::fetch, lyrics::remove)
    return OfflineStore.PreparedStorage(
        context, prefs, database, limit, claims, played, phone, card, folder, art, artwork,
        lyrics, lyricsWork, extras,
    )
}

/**
 * Sweeps orphaned per-entry covers and lyrics at startup against both indexes (including the card's
 * even while it is out). Older per-track covers lack the `entry-` prefix and stay untouched; any
 * failed index read skips both sweeps.
 */
internal fun sweepDownloadExtras(database: DatabaseProvider, art: DownloadArt, lyrics: SavedLyrics) {
    val ids = runCatching {
        HashSet<String>().also { found ->
            for (index in listOf("", "card")) forEachIndexRow(DefaultDownloadIndex(database, index)) { found += it.id }
        }
    }.getOrNull() ?: return
    runCatching { art.sweep(ids) }
    runCatching { lyrics.sweep(ids) }
}

internal fun bindPreparedStorage(
    ready: OfflineStore.PreparedStorage,
    watch: (Shelf, OfflineStore.Store, Handler) -> Unit = ::watchShelf,
): OfflineStore.Store {
    check(Looper.myLooper() == Looper.getMainLooper()) { "Download managers require main" }
    val context = ready.context; val prefs = ready.prefs; val database = ready.database
    val limit = ready.limit; val claims = ready.claims; val played = ready.played; val art = ready.art
    val artwork = ready.artwork; val lyricsWork = ready.lyricsWork; val main = Handler(Looper.getMainLooper())
    PlayedCacheState.limit = limit
    fun shelf(prepared: OfflineStore.PreparedShelf): Shelf {
        val index = prepared.index; val cache = prepared.cache
        val tauon = OkHttpDataSource.Factory(Transport.client)
        val downloaders = DownloaderFactory { request ->
            val listedMs = readableSavedSong(request.data)?.durationMs ?: 0L
            val downloads = CacheDataSource.Factory().setCache(cache)
                .setUpstreamDataSourceFactory { WholeSongSource(tauon.createDataSource(), listedMs) }
            // Direct executor: each download runs on the manager's own task thread.
            DefaultDownloaderFactory(downloads, java.util.concurrent.Executor { it.run() }).createDownloader(request)
        }
        val manager = DownloadManager(context, RetainedDownloadIndex(DefaultDownloadIndex(database, index)), downloaders)
        manager.maxParallelDownloads = 2
        return Shelf(cache, manager, prepared.service, prepared.present)
    }
    val phone = shelf(ready.phone)
    // Completed rows by request ID; application looper only.
    val completed = HashMap<String, DownloadStatus>()
    // How many completed rows each song has. A row without readable details counts as its own song.
    val copies = HashMap<Any, Int>()
    var totalBytes = 0L
    fun forget(id: String) {
        val row = completed.remove(id) ?: return
        totalBytes -= row.bytesDownloaded
        val song = row.song ?: id
        val left = copies.getValue(song) - 1
        if (left == 0) copies.remove(song) else copies[song] = left
    }
    fun publish() {
        DownloadMarks.done = copies.size.toLong()
        DownloadMarks.bytes = totalBytes
    }
    fun record(download: DownloadStatus) {
        val id = download.id
        DownloadMarks.revision++
        if (download.state == Download.STATE_COMPLETED) {
            forget(id)
            completed[id] = download
            totalBytes += download.bytesDownloaded
            val song = download.song ?: id
            copies[song] = (copies[song] ?: 0) + 1
        } else {
            if (id !in completed) return
            // An older same-ID row on the other shelf can still hold it complete: it stays downloaded.
            if (listOfNotNull(phone, OfflineStore.current()?.card).any { it.completed(id) }) return
            forget(id)
        }
        // No cover is fetched here for an older download: one fetched now by its track number could
        // be another song's. A new save fetches its own when it finishes ([fetchExtras]).
        publish()
    }
    fun removed(download: Download) {
        val id = download.request.id
        DownloadMarks.revision++
        val rows = listOfNotNull(phone, OfflineStore.current()?.card)
            .map { runCatching { it.manager.downloadIndex.getDownload(id) } }
        // Still kept complete under the same ID on the other shelf.
        if (rows.any { it.getOrNull()?.state == Download.STATE_COMPLETED }) return
        // Only a cover this entry owns goes with it, and only once no row of its ID is left anywhere.
        // An older download's cover was kept per track number and may belong to other copies, so it is
        // left where it is.
        if (id.startsWith(NEW_SAVE_PREFIX) && rows.all { it.isSuccess && it.getOrNull() == null }) {
            artwork.remove(id)
            lyricsWork.remove(id)
        }
        forget(id)
        publish()
    }
    val made = OfflineStore.Store(
        phone, art, played, prefs, database, ::record, ::removed, artwork, claims,
        ready.lyrics, lyricsWork, ready.extras, notify = { OfflineStore.notice(context, it) },
    )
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
    var consecutiveFailures = 0
    shelf.manager.addListener(object : DownloadManager.Listener {
        override fun onDownloadChanged(m: DownloadManager, download: Download, finalException: Exception?) {
            val id = download.request.id
            changed?.add(id)
            shelf.clearPendingAdd(id)
            store.record(DownloadStatus.of(download))
            if (saveSettled(download.state)) SaveBatches.settled(id)
            when (download.state) {
                Download.STATE_COMPLETED -> {
                    consecutiveFailures = 0
                    fetchExtras(store, download)
                }
                Download.STATE_FAILED -> {
                    consecutiveFailures++
                    val unavailable = !shelf.available()
                    if (unavailable || consecutiveFailures >= SAVE_MAX_CONSECUTIVE_FAILURES) {
                        consecutiveFailures = 0
                        if (stopActiveSaves(shelf)) store.notify(
                            if (unavailable) "The SD card isn't available, so saving stopped."
                            else "Stopped saving after repeated download failures.")
                    }
                }
            }
        }
        override fun onDownloadRemoved(m: DownloadManager, download: Download) {
            val id = download.request.id
            changed?.add(id)
            shelf.clearPendingAdd(id)
            SaveBatches.settled(id)
            confirmDownloadRemovalCallback(shelf.manager.downloadIndex, id, {
                store.removed(download)
            }) {
                DownloadMarks.countsKnown = false; DownloadMarks.bytesKnown = false
                DownloadMarks.summary = DownloadSummaryStatus.Unavailable
            }
        }
    })
    fun finish(statuses: List<DownloadStatus>?) {
        if (statuses != null) {
            val newer = requireNotNull(changed)
            for (status in statuses) if (status.id !in newer) store.record(status)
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

// Once the audio is here Tauon is answering; asked for earlier, a dropout would lose them for good.
private fun fetchExtras(store: OfflineStore.Store, download: Download) {
    val uri = download.request.uri
    val origin = savedOrigin(uri.toString()) ?: return
    val track = uri.lastPathSegment ?: return
    store.lyricsWork.fetch(download.request.id, "$origin/$track")
    store.artwork.fetch(download.request.id, "$origin/api1/pic/medium/$track")
}

private fun stopActiveSaves(shelf: Shelf): Boolean {
    val ids = LinkedHashSet<String>()
    for (download in shelf.manager.currentDownloads) {
        if (download.state == Download.STATE_QUEUED || download.state == Download.STATE_DOWNLOADING) {
            ids += download.request.id
        }
    }
    ids.addAll(shelf.snapshotPendingAdds())
    for (id in ids) shelf.manager.setStopReason(id, RETAINED_STOP_REASON)
    return ids.isNotEmpty()
}

// Media3 emits onDownloadRemoved even after an index-removal failure; verify the row is gone first.
private fun confirmDownloadRemovalCallback(
    index: DownloadIndex,
    id: String,
    confirmed: () -> Unit,
    unavailable: () -> Unit,
) {
    val gone = try { index.getDownload(id) == null } catch (_: Exception) { false }
    if (gone) confirmed() else unavailable()
}
