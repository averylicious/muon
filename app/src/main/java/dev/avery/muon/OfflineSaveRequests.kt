@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import android.content.Context
import android.net.Uri
import android.os.Handler
import android.os.Looper
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService
import java.util.ArrayDeque

internal enum class SaveStopReason { Done, Cancelled, CardUnavailable, RepeatedFailures }

internal fun queueOfflineAdd(context: Context, endpoint: ServerEndpoint, tracks: List<TauonTrack>, batchKey: String? = null) {
    val main = Handler(Looper.getMainLooper())
    fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post(action)
    }
    // Run synchronously on main inside deliverCommand so accepted() always precedes onDownloadChanged().
    queueOfflineSaves(
        context = context,
        endpoint = endpoint,
        tracks = tracks,
        started = { total -> if (batchKey != null) onMain { SaveBatches.started(batchKey, total) } },
        accepted = { id, _ -> if (batchKey != null) onMain { SaveBatches.accepted(batchKey, id) } },
        aborted = { if (batchKey != null) onMain { SaveBatches.delivered(batchKey) } },
    ) { app, result, reason ->
        if (batchKey != null) onMain { SaveBatches.delivered(batchKey) }
        saveOutcomeMessage(result, reason)?.let { OfflineStore.notice(app, it) }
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
    queueOfflineSaves(
        context = context,
        endpoint = endpoint,
        tracks = tracks,
        accepted = { _, track -> replaces[track]?.let { replaced += it } },
    ) { app, result, reason ->
        val message = saveOutcomeMessage(result, reason)
        if (message != null) OfflineStore.notice(app, message + retrySkippedText(skippedChanged))
        OfflineStore.current()?.let { removeRetriedCopies(app, it, replaced.toList()) }
    }
}

internal fun saveOutcomeMessage(result: SaveDeliveryResult, reason: SaveStopReason): String? = when (reason) {
    SaveStopReason.Cancelled -> null
    SaveStopReason.CardUnavailable -> if (result.accepted == 0) {
        "The SD card isn't available, so nothing was saved. Try again when it's back, " +
            "or turn off Store on SD card in Settings to save to the phone."
    } else {
        "The SD card isn't available, so saving stopped. ${result.accepted} saved " +
            "${if (result.accepted == 1) "copy was" else "copies were"} queued."
    }
    SaveStopReason.RepeatedFailures ->
        "Stopped saving after repeated download failures. ${result.accepted} saved " +
            "${if (result.accepted == 1) "copy was" else "copies were"} queued."
    SaveStopReason.Done -> saveDeliveryMessage(result)
}

// accepted runs on main for each request the service accepted; finished once the batch ends, on any thread.
private fun queueOfflineSaves(
    context: Context,
    endpoint: ServerEndpoint,
    tracks: List<TauonTrack>,
    started: (total: Int) -> Unit = {},
    accepted: (requestId: String, track: TauonTrack) -> Unit,
    aborted: () -> Unit = {},
    finished: (Context, SaveDeliveryResult, SaveStopReason) -> Unit,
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
    started(playable.size)
    val starter = if (context is android.app.Activity) context.applicationContext else context
    PacedSaveSession(context.applicationContext, starter, store, shelf, endpoint, playable, accepted, aborted, finished).start()
}

// Feeds large save selections in rolling windows so full-library saves neither flood startService
// nor starve cover/lyrics queues, refilling before DownloadManager goes idle so the FGS stays alive.
private class PacedSaveSession(
    private val app: Context,
    private val starter: Context,
    private val store: OfflineStore.Store,
    private val shelf: Shelf,
    private val endpoint: ServerEndpoint,
    tracks: List<TauonTrack>,
    private val accepted: (requestId: String, track: TauonTrack) -> Unit,
    private val aborted: () -> Unit,
    private val finished: (Context, SaveDeliveryResult, SaveStopReason) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val lock = Any()
    private val totalPlanned = tracks.size
    private val remaining = ArrayDeque<TauonTrack>(tracks)
    private val activeIds = HashSet<String>()
    private val cancelHook: () -> Unit = ::cancel

    private var taken: MutableSet<String>? = null
    private var dispatchingWave = false
    private var waveNumber = 0
    private var startedMultiWaveNotice = false
    private var totalAccepted = 0
    private var totalMissingCovers = 0
    private var totalUnconfirmed = 0
    private var totalRefused = 0
    private var consecutiveFailures = 0
    private var cancelled = false
    private var ended = false
    private var listenerAttached = false

    private val listener = object : DownloadManager.Listener {
        override fun onDownloadChanged(downloadManager: DownloadManager, download: Download, finalException: Exception?) {
            if (!saveSettled(download.state)) return
            onActiveSettled(download.request.id, failed = download.state == Download.STATE_FAILED,
                completed = download.state == Download.STATE_COMPLETED)
        }

        override fun onDownloadRemoved(downloadManager: DownloadManager, download: Download) {
            onActiveSettled(download.request.id, failed = false, completed = false)
        }

        override fun onIdle(downloadManager: DownloadManager) {
            if (downloadManager.downloadsPaused || downloadManager.isWaitingForRequirements) return
            if (downloadManager.currentDownloads.any { !saveSettled(it.state) }) return
            maybeAdvance(forceIfIdle = true)
        }
    }

    fun start() {
        store.cancelActiveSave = cancelHook
        synchronized(lock) { dispatchingWave = true }
        onMain { ensureListener() }
        submitWave()
    }

    private fun cancel() {
        val stopNow = synchronized(lock) {
            if (ended) return
            cancelled = true
            !dispatchingWave
        }
        if (stopNow) finish(SaveStopReason.Cancelled) else store.saveDelivery.cancel()
    }

    private fun onMain(action: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) action() else main.post(action)
    }

    private fun ensureListener() {
        val shouldAttach = synchronized(lock) {
            if (ended || listenerAttached) return
            listenerAttached = true
            true
        }
        if (shouldAttach) shelf.manager.addListener(listener)
    }

    private fun detachListener() {
        val shouldDetach = synchronized(lock) {
            if (!listenerAttached) return
            listenerAttached = false
            true
        }
        if (shouldDetach) shelf.manager.removeListener(listener)
    }

    private fun onActiveSettled(id: String, failed: Boolean, completed: Boolean) {
        val removed = synchronized(lock) {
            if (ended || !activeIds.remove(id)) return
            if (completed) consecutiveFailures = 0
            else if (failed) consecutiveFailures++
            true
        }
        if (removed) maybeAdvance(forceIfIdle = false)
    }

    private fun maybeAdvance(forceIfIdle: Boolean) {
        var stopReason: SaveStopReason? = null
        var shouldDispatch = false
        synchronized(lock) {
            if (ended || dispatchingWave || remaining.isEmpty()) return
            when {
                cancelled -> stopReason = SaveStopReason.Cancelled
                !shelf.available() -> stopReason = SaveStopReason.CardUnavailable
                consecutiveFailures >= SAVE_MAX_CONSECUTIVE_FAILURES -> stopReason = SaveStopReason.RepeatedFailures
                forceIfIdle || activeIds.size <= SAVE_REFILL_THRESHOLD -> {
                    dispatchingWave = true
                    shouldDispatch = true
                }
            }
        }
        val reason = stopReason
        when {
            reason != null -> finish(reason)
            shouldDispatch -> submitWave()
        }
    }

    private fun submitWave() {
        try {
            OfflineStore.saver.execute { runWave() }
        } catch (_: Exception) {
            val firstWave = synchronized(lock) { waveNumber == 0 }
            if (firstWave) abort("Muon couldn't queue this save selection. Try again later.")
            else finish(SaveStopReason.Done)
        }
    }

    private fun runWave() {
        val preStop = synchronized(lock) {
            when {
                ended -> return
                cancelled -> SaveStopReason.Cancelled
                !shelf.available() -> SaveStopReason.CardUnavailable
                else -> null
            }
        }
        if (preStop != null) {
            val firstWave = synchronized(lock) { waveNumber == 0 }
            if (firstWave && preStop == SaveStopReason.CardUnavailable) {
                abort("The SD card isn't available, so nothing was saved. Try again when it's back, " +
                    "or turn off Store on SD card in Settings to save to the phone.")
            } else {
                finish(preStop)
            }
            return
        }

        val lyricsFrom = HashMap<String, String>()
        val trackOf = HashMap<String, TauonTrack>()
        val requests = runCatching {
            val takenNames = taken ?: collectTakenNames(store).also { taken = it }
            val budget = DownloadRequestBudget(DOWNLOAD_REQUEST_BYTES)
            val built = ArrayList<Pair<DownloadRequest, String>>()
            var waveBytes = 0L
            while (built.size < SAVE_WINDOW_COUNT) {
                val track = synchronized(lock) { remaining.peekFirst() } ?: break
                val pair = buildSaveRequest(takenNames, endpoint, track)
                val (request, cover) = pair
                val deliveryCost = requestBytes(request) + 2L * cover.length + 256L
                check(commandFits(request) && deliveryCost <= DOWNLOAD_REQUEST_BYTES) { "Save request budget exceeded" }
                if (built.isNotEmpty() && (!budget.fits(request) || deliveryCost > DOWNLOAD_REQUEST_BYTES - waveBytes)) {
                    takenNames.remove(request.id)
                    break
                }
                check(budget.fits(request)) { "Save request budget exceeded" }
                budget.commit(request)
                waveBytes += deliveryCost
                synchronized(lock) { remaining.removeFirst() }
                built += pair
                if (track.hasLyrics) lyricsFrom[request.id] = downloadId(endpoint.origin, track.id)
                trackOf[request.id] = track
            }
            built
        }.getOrNull()

        if (requests == null) {
            val firstWave = synchronized(lock) { waveNumber == 0 }
            if (firstWave) abort("Muon couldn't prepare these copies. Nothing was queued. Try again or select fewer songs.")
            else finish(SaveStopReason.Done)
            return
        }
        if (requests.isEmpty()) {
            finish(SaveStopReason.Done)
            return
        }

        val tokens = store.saveDelivery.begin(shelf, requests, { id, cover ->
            synchronized(lock) { if (!ended) activeIds += id }
            trackOf[id]?.let { track -> runCatching { accepted(id, track) } }
            lyricsFrom[id]?.let { store.lyricsWork.fetch(id, it) }
            store.artwork.fetch(id, cover)
        }) { waveResult ->
            onWaveDelivered(waveResult)
        }
        if (tokens == null) {
            val firstWave = synchronized(lock) { waveNumber == 0 }
            if (firstWave) abort("Muon couldn't queue this save selection. Nothing was queued. Select fewer songs or retry later.")
            else finish(SaveStopReason.Done)
            return
        }

        // Cancelled while this wave was being prepared, before there was anything to retire.
        if (synchronized(lock) { cancelled }) store.saveDelivery.cancel()
        requests.forEachIndexed { index, (request, _) ->
            val token = tokens[index]
            if (store.saveDelivery.pending(token)) {
                val intent = DownloadService.buildAddDownloadIntent(starter, shelf.service, request, false)
                    .putExtra(SAVE_DELIVERY_TOKEN, token)
                if (runCatching { starter.startService(intent) != null }.getOrDefault(false).not())
                    store.saveDelivery.complete(token, false)
            }
        }
    }

    private fun onWaveDelivered(waveResult: SaveDeliveryResult) {
        var stopReason: SaveStopReason? = null
        var shouldDispatch = false
        var announceMultiWave = false
        synchronized(lock) {
            if (ended) return
            dispatchingWave = false
            waveNumber++
            totalAccepted += waveResult.accepted
            totalMissingCovers += waveResult.missingCovers
            totalUnconfirmed += waveResult.unconfirmed
            totalRefused += waveResult.refused
            when {
                cancelled -> stopReason = SaveStopReason.Cancelled
                remaining.isEmpty() -> stopReason = SaveStopReason.Done
                waveResult.accepted == 0 -> stopReason = SaveStopReason.Done
                !shelf.available() -> stopReason = SaveStopReason.CardUnavailable
                consecutiveFailures >= SAVE_MAX_CONSECUTIVE_FAILURES -> stopReason = SaveStopReason.RepeatedFailures
                else -> {
                    if (!startedMultiWaveNotice) {
                        startedMultiWaveNotice = true
                        announceMultiWave = true
                    }
                    if (activeIds.size <= SAVE_REFILL_THRESHOLD) {
                        dispatchingWave = true
                        shouldDispatch = true
                    }
                }
            }
        }
        if (announceMultiWave) {
            OfflineStore.notice(app, "Saving $totalPlanned copies. They'll appear in On this device.")
        }
        val reason = stopReason
        when {
            reason != null -> finish(reason)
            shouldDispatch -> submitWave()
        }
    }

    private fun finish(reason: SaveStopReason) {
        val result = synchronized(lock) {
            if (ended) return
            ended = true
            dispatchingWave = false
            val remainingCount = remaining.size
            remaining.clear()
            activeIds.clear()
            val requested = totalAccepted + totalRefused + totalUnconfirmed + remainingCount
            SaveDeliveryResult(requested, totalAccepted, totalMissingCovers, totalUnconfirmed)
        }
        if (store.cancelActiveSave === cancelHook) store.cancelActiveSave = null
        onMain { detachListener() }
        store.savePreparation.set(false)
        finished(app, result, reason)
    }

    private fun abort(message: String) {
        synchronized(lock) {
            if (ended) return
            ended = true
            dispatchingWave = false
            remaining.clear()
            activeIds.clear()
        }
        if (store.cancelActiveSave === cancelHook) store.cancelActiveSave = null
        onMain { detachListener() }
        store.savePreparation.set(false)
        aborted()
        OfflineStore.notice(app, message)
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
