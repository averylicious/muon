@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import android.content.Context
import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.offline.Download
import java.util.concurrent.atomic.AtomicReference
import okhttp3.Call
import okhttp3.Request

internal fun copyPlayedCopy(id: String, song: ByteArray?, lyrics: Boolean = false) {
    if (song == null || isSavedHandle(id)) return
    val store = OfflineStore.current() ?: return
    OfflineStore.playedWork.copy(id) { owner ->
        runCatching {
            // Not before the phone index has been read: a fresh key must be one no row names.
            if (owner.isCancelled || !store.playedClaims.known) return@runCatching
            val origin = id.substringBeforeLast('/')
            val number = id.substringAfterLast('/')
            val endpoint = ServerEndpoint.parse(origin)
            val details = readableSavedSong(song)
            val songKey = details?.let(SavedSongKey::of)
            if (songKey in activeOrCompleteDownloadKeys(store.shelves)) return@runCatching
            fun extras(key: String) =
                store.playedExtras?.queue(key, endpoint.url("/api1/pic/medium/$number"), id.takeIf { lyrics })
            playedCopyFrom(store, songKey)?.let { kept -> extras(kept); return@runCatching }
            val call = AtomicReference<Call?>()
            val writer = AtomicReference<CacheWriter?>()
            owner.onCancel { writer.get()?.cancel(); call.get()?.cancel() }
            val url = endpoint.url("/api1/fileopus/$number")
            val key = playedKey(newSaveId())
            val upstream = OkHttpDataSource.Factory(object : Call.Factory {
                override fun newCall(request: Request): Call {
                    val made = Transport.client.newCall(request)
                    call.set(made)
                    if (owner.isCancelled) made.cancel()
                    return made
                }
            })
            store.phoneCache.applyContentMetadataMutations(
                key,
                ContentMetadataMutations().set(SONG_METADATA, song).set(SAVED_FROM_METADATA, id),
            )
            val source = CacheDataSource.Factory().setCache(store.phoneCache)
                .setUpstreamDataSourceFactory { WholeSongSource(upstream.createDataSource(), details?.durationMs ?: 0L) }
                .createDataSourceForDownloading()
            // The key was made for this copy alone, so nothing else owns what a failure removes.
            copyPlayedWithinLimit(
                source,
                DataSpec.Builder().setUri(Uri.parse(url)).setKey(key).build(),
                onWriterCreated = { copy ->
                    writer.set(copy)
                    if (owner.isCancelled) copy.cancel()
                },
            ) { store.prefs.getLong("cacheLimit", DEFAULT_CACHE_LIMIT) }
            if (!owner.isCancelled) extras(key)
        }
    }
}

private fun playedCopyFrom(store: OfflineStore.Store, target: SavedSongKey?): String? {
    if (target == null) return null
    return runCatching {
        fun matches(key: String): Boolean {
            // An older copy was filed by track number, so its audio may be another song's.
            if (!key.startsWith(playedKey(NEW_SAVE_PREFIX))) return false
            val state = store.phone.audio.inspect(key)
            if (state.coverage != SavedCoverage.Full) return false
            val songData = state.metadata.get(SONG_METADATA, null as ByteArray?) ?: return false
            return readableSavedSong(songData)?.let(SavedSongKey::of) == target
        }
        store.phoneCache.keys.firstOrNull(::matches)
    }.getOrNull()
}

internal fun listSavedEntries(context: Context, checkpoint: () -> Unit = {}): List<SavedEntry> {
    val store = OfflineStore.get(context)
    val shelves = listOfNotNull(
        SavedShelf.Phone to store.phone,
        store.card?.takeIf { it.available() }?.let { SavedShelf.Card to it },
    )
    val entries = ArrayList<SavedEntry>()
    for ((name, shelf) in shelves) {
        checkpoint()
        forEachSavedEntry(
            name,
            shelf.manager.downloadIndex,
            shelf.audio,
            if (name == SavedShelf.Phone) store.playedClaims else null,
            { if (it.startsWith(PLAYED_PREFIX)) store.playedExtras?.art?.hasEntry(it) == true else store.art.hasEntry(it) },
            checkpoint = checkpoint,
        ) { entries += it }
        if (!shelf.available()) throw java.io.IOException("Saved storage changed; refresh your copies")
    }
    return entries
}

internal fun admitSavedRef(context: Context, ref: SavedRef): Boolean = runCatching {
    val store = OfflineStore.get(context)
    when (ref.source) {
        SavedSource.Played -> store.phone.audio.contains(ref.key)
        SavedSource.Download -> {
            val shelf = (if (ref.shelf == SavedShelf.Card) store.card else store.phone) ?: return@runCatching false
            val download = shelf.manager.downloadIndex.getDownload(ref.requestId) ?: return@runCatching false
            download.state != Download.STATE_REMOVING && keyOf(download) == ref.key
        }
    }
}.getOrDefault(false)

/**
 * Same rule as [admitSavedRef], reading each needed download index once when checking more than one
 * song on that shelf; a single song stays one query. Does not check whether the card is in.
 */
internal fun admitSavedRefs(
    context: Context,
    refs: Collection<SavedRef>,
    cancelled: () -> Boolean = { false },
): Set<SavedRef> {
    if (refs.isEmpty() || cancelled()) return emptySet()
    if (refs.size == 1) {
        val single = refs.first()
        return if (admitSavedRef(context, single)) setOf(single) else emptySet()
    }
    val store = runCatching { OfflineStore.get(context) }.getOrNull() ?: return emptySet()
    val admitted = HashSet<SavedRef>(refs.size)
    var phoneDownloads: MutableList<SavedRef>? = null
    var cardDownloads: MutableList<SavedRef>? = null
    var played: MutableList<SavedRef>? = null
    for (ref in refs) {
        when {
            ref.source == SavedSource.Played -> (played ?: ArrayList<SavedRef>().also { played = it }) += ref
            ref.shelf == SavedShelf.Card -> (cardDownloads ?: ArrayList<SavedRef>().also { cardDownloads = it }) += ref
            else -> (phoneDownloads ?: ArrayList<SavedRef>().also { phoneDownloads = it }) += ref
        }
    }
    fun admitShelf(shelf: Shelf?, wanted: List<SavedRef>?) {
        if (wanted.isNullOrEmpty() || shelf == null || cancelled()) return
        if (wanted.size == 1) {
            val ref = wanted[0]
            val ok = runCatching {
                val download = shelf.manager.downloadIndex.getDownload(ref.requestId) ?: return@runCatching false
                download.state != Download.STATE_REMOVING && keyOf(download) == ref.key
            }.getOrDefault(false)
            if (ok) admitted += ref
            return
        }
        val byId = HashMap<String, MutableList<SavedRef>>(wanted.size)
        for (ref in wanted) byId.getOrPut(ref.requestId) { ArrayList(1) } += ref
        runCatching {
            shelf.manager.downloadIndex.getDownloads().use { cursor ->
                while (byId.isNotEmpty() && !cancelled() && cursor.moveToNext()) {
                    val download = cursor.download
                    val matches = byId.remove(download.request.id) ?: continue
                    if (download.state == Download.STATE_REMOVING) continue
                    val key = keyOf(download)
                    for (ref in matches) if (key == ref.key) admitted += ref
                }
            }
        }
    }
    admitShelf(store.phone, phoneDownloads)
    admitShelf(store.card, cardDownloads)
    val playedList = played
    if (!playedList.isNullOrEmpty() && !cancelled()) {
        if (playedList.size == 1) {
            val ref = playedList[0]
            if (runCatching { store.phone.audio.contains(ref.key) }.getOrDefault(false)) admitted += ref
        } else {
            val wanted = playedList.associateByTo(HashMap(playedList.size)) { it.key }
            runCatching {
                store.phone.audio.forEachKey { key ->
                    if (cancelled()) return@forEachKey false
                    wanted.remove(key)?.let { admitted += it }
                    wanted.isNotEmpty()
                }
            }
        }
    }
    return admitted
}

internal fun readSavedCover(url: String): ByteArray? {
    val store = OfflineStore.current() ?: return null
    savedArtRequest(url)?.let { return store.art.forEntry(it) }
    return playedArtRequest(url)?.let { store.playedExtras?.art?.forEntry(it) }
}

internal fun readSavedLyrics(handle: String): String? {
    val ref = SavedRef.parse(handle) ?: return null
    val store = OfflineStore.current() ?: return null
    return when (ref.source) {
        SavedSource.Played -> store.playedExtras?.lyrics?.read(ref.key)
        SavedSource.Download -> store.lyrics?.read(ref.requestId)
    }
}

internal fun hasSavedLyricsFile(handle: String): Boolean {
    val ref = SavedRef.parse(handle) ?: return false
    val store = OfflineStore.current() ?: return false
    return when (ref.source) {
        SavedSource.Played -> store.playedExtras?.lyrics?.has(ref.key) == true
        SavedSource.Download -> store.lyrics?.has(ref.requestId) == true
    }
}

internal fun listActiveDownloadProgress(): Map<String, ActiveDownloadProgress> {
    val store = OfflineStore.current() ?: return emptyMap()
    val progress = HashMap<String, ActiveDownloadProgress>()
    // currentDownloads is in memory; don't check SD card presence on main each second.
    for (shelf in store.shelves) runCatching {
        for (download in shelf.manager.currentDownloads) if (download.state == Download.STATE_DOWNLOADING)
            progress[download.request.id] = ActiveDownloadProgress(download.percentDownloaded, download.bytesDownloaded)
    }
    return progress
}
