@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService

internal fun queueOfflineAdd(context: Context, endpoint: ServerEndpoint, tracks: List<TauonTrack>, batchKey: String? = null) {
    val main = Handler(Looper.getMainLooper())
    fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post(action)
    }
    // Run synchronously on main inside deliverCommand so accepted() always precedes onDownloadChanged().
    queueOfflineSaves(context, endpoint, tracks, { id, _ -> if (batchKey != null) onMain { SaveBatches.accepted(batchKey, id) } }) { app, result ->
        if (batchKey != null) onMain { SaveBatches.delivered(batchKey) }
        OfflineStore.notice(app, saveDeliveryMessage(result))
    }
}

internal fun queueOfflineRetry(context: Context, endpoint: ServerEndpoint, pairs: List<Pair<SavedRef, TauonTrack>>, skippedChanged: Int = 0) {
    if (pairs.isEmpty()) {
        if (skippedChanged > 0) OfflineStore.notice(context, retryChangedMessage(skippedChanged))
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
    queueOfflineSaves(context, endpoint, tracks, { _, track -> replaces[track]?.let { replaced += it } }) { app, result ->
        OfflineStore.notice(app, saveDeliveryMessage(result) + retrySkippedText(skippedChanged))
        OfflineStore.current()?.let { removeRetriedCopies(app, it, replaced.toList()) }
    }
}

// accepted runs on main for each request the service accepted; finished once the batch ends, on any thread.
private fun queueOfflineSaves(
    context: Context,
    endpoint: ServerEndpoint,
    tracks: List<TauonTrack>,
    accepted: (requestId: String, track: TauonTrack) -> Unit,
    finished: (Context, SaveDeliveryResult) -> Unit,
) {
    val store = OfflineStore.commandStore(context) ?: return
    val shelf = when (OfflineStore.target(store)) {
        DownloadTarget.Phone -> store.phone
        DownloadTarget.Card -> store.card ?: return
        DownloadTarget.CardUnavailable -> {
            OfflineStore.notice(
                context,
                "The SD card isn't available, so nothing was saved. Try again when it's back, " +
                    "or turn off Store on SD card in Settings to save to the phone.",
            )
            return
        }
    }
    val playable = newSaveBatch(tracks)
    if (playable == null) {
        OfflineStore.notice(context, "That save selection or its metadata is too large. Nothing was queued. Select fewer songs.")
        return
    }
    if (playable.isEmpty()) return
    if (!store.savePreparation.compareAndSet(false, true)) {
        OfflineStore.notice(context, "Muon is preparing or queuing saved copies. That selection wasn't queued. Retry when it finishes.")
        return
    }
    try {
        OfflineStore.saver.execute {
            var handedOff = false
            try {
                // Asked only of this Tauon, and only for songs it says have lyrics.
                val lyricsFrom = HashMap<String, String>()
                val trackOf = HashMap<String, TauonTrack>()
                val requests = runCatching {
                    val budget = DownloadRequestBudget(DOWNLOAD_REQUEST_BYTES)
                    collectTakenNames(store).let { taken ->
                        playable.map { track ->
                            buildSaveRequest(taken, endpoint, track).also { (request, _) ->
                                check(budget.fits(request)) { "Save request budget exceeded" }
                                budget.commit(request)
                                if (track.hasLyrics) lyricsFrom[request.id] = downloadId(endpoint.origin, track.id)
                                trackOf[request.id] = track
                            }
                        }
                    }
                }.getOrNull()
                if (requests == null) {
                    OfflineStore.notice(context, "Muon couldn't prepare these copies. Nothing was queued. Try again or select fewer songs.")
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
                    OfflineStore.notice(context, "Muon couldn't queue this save selection. Nothing was queued. Select fewer songs or retry later.")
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
        OfflineStore.notice(context, "Muon couldn't queue this save selection. Try again later.")
    }
}

internal fun collectTakenNames(store: OfflineStore.Store): MutableSet<String> = HashSet<String>().also { taken ->
    for (shelf in store.shelves) {
        forEachIndexRow(shelf.manager.downloadIndex) { taken.add(it.id); taken.add(it.key) }
        taken.addAll(shelf.cache.keys)
    }
}

internal fun buildSaveRequest(taken: MutableSet<String>, endpoint: ServerEndpoint, track: TauonTrack): Pair<DownloadRequest, String> {
    val id = newSaveId { it in taken }
    taken.add(id)
    val request = DownloadRequest.Builder(id, Uri.parse(endpoint.url("/api1/fileopus/${track.id}")))
        .setCustomCacheKey(id).setData(encodeSong(track)).build()
    return request to endpoint.url("/api1/pic/medium/${track.id}")
}
