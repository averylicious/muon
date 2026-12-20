@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import android.content.Context
import android.content.Intent
import android.os.Looper
import androidx.media3.datasource.cache.Cache
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadIndex
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.DownloadService

private const val BULK_REMOVAL_UNREADABLE = "Couldn't check all saved copies. Check storage and retry."
private const val RETRY_KEPT_OLD = "Some unfinished copies stayed in On this device. Delete them when current work finishes."

// Media3 commands Muon never passes on: they would reach only the rows the manager holds.
private val unsupportedDownloadActions = setOf(DownloadService.ACTION_REMOVE_ALL_DOWNLOADS, DownloadService.ACTION_SET_STOP_REASON)

/**
 * Do not release admission merely because the UI closes; it covers the pending task and its actual exit,
 * before bounded service delivery.
 */
internal fun prepareOfflineRemoval(app: Context, store: OfflineStore.Store, refused: String? = null, work: () -> Unit) {
    // No blanket removalDelivery.busy refusal here: played copies do not need a service batch, so
    // the download route checks it itself.
    if (!store.removalPreparation.compareAndSet(false, true)) {
        OfflineStore.notice(app, refused ?: "A removal is already pending. Try again when it finishes.")
        return
    }
    try {
        OfflineStore.saver.execute {
            try { work() }
            finally { store.removalPreparation.set(false) }
        }
    } catch (_: java.util.concurrent.RejectedExecutionException) {
        store.removalPreparation.set(false)
        OfflineStore.notice(app, refused ?: "Muon couldn't queue that removal. Try again.")
    }
}

// retry's old rows, after their new saves were accepted; anything not removed stays listed.
internal fun removeRetriedCopies(app: Context, store: OfflineStore.Store, refs: List<SavedRef>) {
    if (refs.isEmpty()) return
    prepareOfflineRemoval(app, store, RETRY_KEPT_OLD) {
        if (!removeRetriedCopiesNow(app, refs)) OfflineStore.notice(app, RETRY_KEPT_OLD)
    }
}

internal fun removeRetriedCopiesNow(context: Context, refs: List<SavedRef>): Boolean {
    val store = OfflineStore.current() ?: return false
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
    val begun = store.removalDelivery.begin(selection.targets, sendRemovalIntent(context)) { result ->
        if (result.accepted < result.requested) OfflineStore.notice(app, RETRY_KEPT_OLD)
    }
    return begun && kept == 0
}

internal fun removeSavedCopy(context: Context, ref: SavedRef) {
    val store = OfflineStore.commandStore(context) ?: return
    val app = context.applicationContext
    prepareOfflineRemoval(app, store) {
        when (removeSavedCopyNow(app, ref)) {
            // Its outcome is said once the service has answered ([removalDeliveryMessage]).
            OfflineStore.SavedRemoval.Sent -> Unit
            OfflineStore.SavedRemoval.Waiting ->
                OfflineStore.notice(app, "Saved copies are still being removed, so that copy wasn't. " +
                    "Try again when that finishes.")
            OfflineStore.SavedRemoval.Unavailable -> OfflineStore.notice(app, if (ref.shelf == SavedShelf.Card)
                "SD card unavailable or unreadable. Check the card and try again."
                else "Saved copies couldn't be read. Try again or restart Muon.")
            OfflineStore.SavedRemoval.NotOwned ->
                OfflineStore.notice(app, "Muon can't tell that copy's bytes belong to it alone, so it was kept.")
            OfflineStore.SavedRemoval.Busy ->
                OfflineStore.notice(app, "Saved storage is busy, so that copy wasn't removed. Try again later.")
            OfflineStore.SavedRemoval.Failed ->
                OfflineStore.notice(app, "Muon couldn't confirm that saved copy was removed. Restart Muon before retrying.")
        }
    }
}

internal fun confirmDownloadRemovalCallback(
    index: DownloadIndex,
    id: String,
    confirmed: () -> Unit,
    unavailable: () -> Unit,
) {
    val gone = try { index.getDownload(id) == null } catch (_: Exception) { false }
    if (gone) confirmed() else unavailable()
}

internal fun removePlayedCopyResource(key: String, cache: Cache, removable: (String) -> Boolean): OfflineStore.SavedRemoval {
    val allowed = try { removable(key) } catch (_: PlayedClaimsUnavailable) { return OfflineStore.SavedRemoval.Unavailable }
    if (!allowed) return OfflineStore.SavedRemoval.NotOwned
    return try { cache.removeResource(key); OfflineStore.SavedRemoval.Sent } catch (_: Exception) { OfflineStore.SavedRemoval.Failed }
}

internal fun removeSavedCopyNow(context: Context, ref: SavedRef): OfflineStore.SavedRemoval {
    val store = OfflineStore.current() ?: return OfflineStore.SavedRemoval.Busy
    if (ref.source == SavedSource.Played) {
        store.playedClaims.prepareRemoval(store.phone.manager.downloadIndex)
        return removePlayedCopyResource(ref.key, store.phoneCache, store.playedClaims::removableForRemoval).also {
            if (it == OfflineStore.SavedRemoval.Sent) store.playedExtras?.forget(ref.key)
        }
    }
    val shelf = (if (ref.shelf == SavedShelf.Card) store.card else store.phone)
        ?.takeIf { it.available() } ?: return OfflineStore.SavedRemoval.Unavailable
    checkLegacyRemovalRefusal(shelf.manager.downloadIndex, ref)?.let { return it }
    if (store.removalDelivery.busy) return OfflineStore.SavedRemoval.Waiting
    val app = context.applicationContext
    val begun = store.removalDelivery.begin(listOf(RemovalTarget(shelf, ref.requestId)), sendRemovalIntent(context)) { result ->
        removalDeliveryMessage(result, single = true)?.let { OfflineStore.notice(app, it) }
    }
    return if (begun) OfflineStore.SavedRemoval.Sent else OfflineStore.SavedRemoval.Waiting
}

internal fun checkLegacyRemovalRefusal(index: DownloadIndex, ref: SavedRef): OfflineStore.SavedRemoval? {
    // One candidate, every index row: do not retain unrelated names just to remove this copy.
    val owner = runCatching { IndexNameProbe.read(index, ref.requestId) }
        .getOrElse { return OfflineStore.SavedRemoval.Unavailable }
    val row = owner.row
    return if (row == null || row.key != ref.key || !owner.soleOwner) OfflineStore.SavedRemoval.NotOwned else null
}

// True only when Android accepted the start request.
private fun sendRemovalIntent(context: Context): (RemovalTarget, String) -> Boolean = { target, token ->
    val intent = DownloadService.buildRemoveDownloadIntent(context, target.shelf.service, target.id, false)
        .putExtra(REMOVAL_DELIVERY_TOKEN, token)
    context.startService(intent) != null
}

@Suppress("DEPRECATION")
internal fun deliverDownloadCommand(context: Context, intent: Intent?, shelf: Shelf?, start: (Intent?) -> Int): Int {
    if (intent?.hasExtra(REMOVAL_DELIVERY_TOKEN) == true) return deliverDownloadRemoval(context, intent, shelf, start)
    if (intent?.hasExtra(SAVE_DELIVERY_TOKEN) != true)
        return start(admitDownloadCommand(context, intent, shelf))
    val token = intent.getStringExtra(SAVE_DELIVERY_TOKEN)
    val current = OfflineStore.current()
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
        val admitted = admitDownloadCommand(context, intent, shelf)
        forwarding = admitted?.action == DownloadService.ACTION_ADD_DOWNLOAD
        val result = start(admitted)
        accepted = forwarding
        return result
    } finally {
        // A service can throw after manager.addDownload: do not claim its audio was refused.
        current.saveDelivery.complete(token, accepted, unconfirmed = forwarding && !accepted)
    }
}

// A checked removal from DownloadRemovalDelivery: token must name this exact shelf and ID once before
// admission, then passes the same budget check and acknowledges only after Media3 onStartCommand returns.
private fun deliverDownloadRemoval(context: Context, intent: Intent, shelf: Shelf?, start: (Intent?) -> Int): Int {
    val token = intent.getStringExtra(REMOVAL_DELIVERY_TOKEN)
    val current = OfflineStore.current()
    if (token == null || current == null || intent.action != DownloadService.ACTION_REMOVE_DOWNLOAD ||
        intent.hasExtra(SAVE_DELIVERY_TOKEN) ||
        !current.removalDelivery.claim(token, shelf, intent.getStringExtra(DownloadService.KEY_CONTENT_ID))) {
        // A malformed, replayed or retired copy must not consume a valid removal or change anything.
        return start(Intent(intent).setAction(DownloadService.ACTION_INIT))
    }
    var accepted = false
    var forwarding = false
    try {
        val admitted = admitDownloadCommand(context, intent, shelf)
        forwarding = admitted?.action == DownloadService.ACTION_REMOVE_DOWNLOAD
        val result = start(admitted)
        accepted = forwarding
        return result
    } finally {
        // A service can throw after manager.removeDownload: never report that row as unchanged.
        current.removalDelivery.complete(token, accepted, unconfirmed = forwarding && !accepted)
    }
}

@Suppress("DEPRECATION")
internal fun admitDownloadCommand(context: Context, intent: Intent?, shelf: Shelf? = null): Intent? {
    check(Looper.myLooper() == Looper.getMainLooper()) { "Download command admission requires main" }
    val action = intent?.action ?: return intent
    fun refused(message: String): Intent {
        OfflineStore.notice(context, message)
        return Intent(intent).setAction(DownloadService.ACTION_INIT)
    }
    // Never reaches Media3, token or no token: with retained rows left out of the manager
    // ([ManagerStartupIndex]) these bulk commands would act on only part of the index. Muon sends
    // neither; its Remove all sends a checked removal per row.
    if (action in unsupportedDownloadActions)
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

internal fun removeAllCopies(context: Context) {
    val store = OfflineStore.commandStore(context) ?: return
    store.cancelActiveSave?.invoke()
    if (store.removalDelivery.busy) {
        OfflineStore.notice(context, "Saved copies are still being removed, so nothing more was. Try again when that finishes.")
        return
    }
    val app = context.applicationContext
    prepareOfflineRemoval(app, store) {
        val plan = removeAllCopiesNow(app)
        if (plan.busy) OfflineStore.notice(app, "Saved storage is busy, so some copies could not be removed. Try again later.")
        if (!store.phone.available())
            OfflineStore.notice(app, "Saved copies couldn't be read. Try again or restart Muon.")
        else if (store.card?.available() == false)
            OfflineStore.notice(app, "The SD card isn't available, so its saved copies weren't removed.")
        if (plan.kept > 0) OfflineStore.notice(app, "${plan.kept} saved ${if (plan.kept == 1) "copy was" else "copies were"} kept: " +
            "Muon can't safely remove them in their current state.")
        if (plan.later > 0 && plan.sent == 0) OfflineStore.notice(app, "${plan.later} saved " +
            "${if (plan.later == 1) "copy wasn't" else "copies weren't"} removed and " +
            "${if (plan.later == 1) "is" else "are"} unchanged. Try again later.")
        if (plan.unreadableShelves > 0) OfflineStore.notice(app, BULK_REMOVAL_UNREADABLE)
    }
}

internal fun removeAllCopiesNow(context: Context): OfflineStore.RemoveAllPlan {
    val store = OfflineStore.current() ?: return OfflineStore.RemoveAllPlan(0, 0, busy = true)
    if (store.removalDelivery.busy) return OfflineStore.RemoveAllPlan(0, 0, busy = true)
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
    if (targets.isEmpty()) return OfflineStore.RemoveAllPlan(0, kept, later, false, unreadable)
    val app = context.applicationContext
    val count = targets.size
    val begun = store.removalDelivery.begin(targets, sendRemovalIntent(context)) { result ->
        removalDeliveryMessage(result, single = false, later = later)?.let {
            OfflineStore.notice(app, it + if (unreadable > 0) " $BULK_REMOVAL_UNREADABLE" else "")
        }
    }
    return if (begun) OfflineStore.RemoveAllPlan(count, kept, later, false, unreadable)
        else OfflineStore.RemoveAllPlan(0, kept, later + count, true, unreadable)
}
