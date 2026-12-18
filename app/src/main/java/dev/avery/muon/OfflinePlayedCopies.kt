@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import android.content.Context
import android.net.Uri
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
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
            fun extras(key: String) =
                store.playedExtras?.queue(key, endpoint.url("/api1/pic/medium/$number"), id.takeIf { lyrics })
            playedCopyFrom(store, id, song)?.let { kept -> extras(kept); return@runCatching }
            val call = AtomicReference<Call?>()
            val writer = AtomicReference<PlayedCopyWriter?>()
            owner.onCancel { writer.get()?.cancel(); call.get()?.cancel() }
            val url = endpoint.url("/api1/fileopus/$number")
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
            store.phoneCache.applyContentMetadataMutations(
                key,
                ContentMetadataMutations().set(SONG_METADATA, song).set(SAVED_FROM_METADATA, id),
            )
            val source = CacheDataSource.Factory().setCache(store.phoneCache)
                .setUpstreamDataSourceFactory(upstream).createDataSourceForDownloading()
            try {
                copyPlayedWithinLimit(
                    source,
                    DataSpec.Builder().setUri(Uri.parse(url)).setKey(key).build(),
                    onWriterCreated = { copy ->
                        writer.set(copy)
                        if (owner.isCancelled) copy.cancel()
                    },
                ) { store.prefs.getLong("cacheLimit", DEFAULT_CACHE_LIMIT) }
            } catch (failure: Throwable) {
                if (failure is PlayedCopyCloseUncertain) throw failure // The writer may still hold the key.
                // The key was made for this copy alone, on this worker, in no cache and named by no row,
                // and no Muon writer gives a row a played-copy key, so nothing else owns it.
                if (store.playedClaims.removable(key)) runCatching { store.phoneCache.removeResource(key) }
                throw failure
            }
            if (!owner.isCancelled) extras(key)
        }
    }
}

private fun playedCopyFrom(store: OfflineStore.Store, id: String, song: ByteArray): String? = runCatching {
    fun matches(key: String): Boolean {
        if (!key.startsWith(playedKey(NEW_SAVE_PREFIX))) return false
        val state = store.phone.audio.inspect(key)
        return state.metadata.get(SAVED_FROM_METADATA, null as String?) == id &&
            state.metadata.get(SONG_METADATA, null as ByteArray?)?.contentEquals(song) == true &&
            state.coverage == SavedCoverage.Full
    }
    store.phoneCache.keys.firstOrNull(::matches)
}.getOrNull()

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
            if (!shelf.available()) return@runCatching false
            val download = shelf.manager.downloadIndex.getDownload(ref.requestId) ?: return@runCatching false
            download.state != Download.STATE_REMOVING &&
                (download.request.customCacheKey ?: download.request.uri.toString()) == ref.key
        }
    }
}.getOrDefault(false)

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
    for (shelf in availableShelves(store.shelves)) runCatching {
        for (download in shelf.manager.currentDownloads) if (download.state == Download.STATE_DOWNLOADING)
            progress[download.request.id] = ActiveDownloadProgress(download.percentDownloaded, download.bytesDownloaded)
    }
    return progress
}
