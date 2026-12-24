package dev.avery.muon

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.Base64
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

internal const val MAX_PERSISTED_QUEUE_ITEMS = 1_000
internal const val MAX_PERSISTED_QUEUE_BYTES = 2 * 1024 * 1024
internal val LIVE_FILE_PATH = Regex("/api1/file/[0-9]+")

internal data class PersistedQueue(
    val items: List<MediaItem>,
    val index: Int,
    val positionMs: Long,
)

internal data class QueueWindow(
    val start: Int,
    val count: Int,
    val index: Int,
)

internal fun queueWindow(totalCount: Int, index: Int, limit: Int = MAX_PERSISTED_QUEUE_ITEMS): QueueWindow {
    if (totalCount <= 0 || limit <= 0) return QueueWindow(0, 0, 0)
    val clamped = index.coerceIn(0, totalCount - 1)
    if (totalCount <= limit) return QueueWindow(0, totalCount, clamped)
    val half = limit / 2
    val start = (clamped - half).coerceIn(0, totalCount - limit)
    return QueueWindow(start, limit, clamped - start)
}

/** Windows large queues around [index] so disk and restore work stay bounded. */
internal fun windowQueue(items: List<MediaItem>, index: Int, limit: Int = MAX_PERSISTED_QUEUE_ITEMS): Pair<List<MediaItem>, Int> {
    val window = queueWindow(items.size, index, limit)
    if (window.count == 0) return emptyList<MediaItem>() to 0
    return items.subList(window.start, window.start + window.count) to window.index
}

internal fun capturePersistedQueue(player: Player): PersistedQueue? =
    capturePersistedQueue(player, MAX_PERSISTED_QUEUE_ITEMS)

internal fun capturePersistedQueue(player: Player, limit: Int): PersistedQueue? {
    val count = player.mediaItemCount
    if (count <= 0) return null
    val window = queueWindow(count, player.currentMediaItemIndex, limit)
    if (window.count == 0) return null
    val windowed = List(window.count) { offset -> player.getMediaItemAt(window.start + offset) }
    return PersistedQueue(windowed, window.index, player.currentPosition.coerceAtLeast(0L))
}

/** Coalesces rapid queue snapshots on one worker so only the newest unsaved state hits disk. */
internal class LatestQueueWriter(
    private val write: (PersistedQueue?) -> Unit,
    private val executor: ExecutorService = Executors.newSingleThreadExecutor(),
) {
    private val lock = Any()
    private var hasPending = false
    private var pending: PersistedQueue? = null
    private var scheduled = false
    private var closed = false

    fun submit(queue: PersistedQueue?) {
        synchronized(lock) {
            if (closed) return
            pending = queue
            hasPending = true
            if (scheduled) return
            scheduled = true
            try {
                executor.execute(::drain)
            } catch (_: RejectedExecutionException) {
                scheduled = false
                hasPending = false
                pending = null
            }
        }
    }

    private fun drain() {
        var exitedNormally = false
        try {
            while (true) {
                val next = synchronized(lock) {
                    if (!hasPending) {
                        scheduled = false
                        exitedNormally = true
                        return
                    }
                    hasPending = false
                    val value = pending
                    pending = null
                    value
                }
                write(next)
            }
        } finally {
            if (!exitedNormally) synchronized(lock) { scheduled = false }
        }
    }

    fun close(timeoutMs: Long = 1_500L) {
        synchronized(lock) {
            closed = true
            executor.shutdown()
        }
        runCatching { executor.awaitTermination(timeoutMs, TimeUnit.MILLISECONDS) }
    }
}

/** Matches [PlaybackSessionCallback.onAddMediaItems] URI admission rules before restoring a queue. */
internal fun isValidPersistedUri(mediaId: String, uri: Uri): Boolean {
    if (uri.scheme == SAVED_SCHEME) {
        val ref = SavedRef.parse(uri.toString()) ?: return false
        return mediaId == ref.handle
    }
    val endpoint = runCatching { ServerEndpoint.parse("${uri.scheme}://${uri.encodedAuthority}") }.getOrNull() ?: return false
    return uri.toString().startsWith(endpoint.origin + "/api1/file/") &&
        LIVE_FILE_PATH.matches(uri.path.orEmpty()) &&
        uri.query == null && uri.fragment == null
}

/** Drops saved copies that no longer exist on disk, adjusting [PersistedQueue.index] cleanly. */
internal fun filterAdmittedQueue(queue: PersistedQueue, admitSaved: (SavedRef) -> Boolean): PersistedQueue? {
    val kept = ArrayList<MediaItem>(queue.items.size)
    var nextIndex = queue.index
    var droppedCurrent = false
    queue.items.forEachIndexed { i, item ->
        val keep = if (isSavedHandle(item.mediaId)) {
            SavedRef.parse(item.mediaId)?.let(admitSaved) == true
        } else true
        if (keep) {
            kept += item
        } else {
            if (i < queue.index) nextIndex--
            else if (i == queue.index) droppedCurrent = true
        }
    }
    if (kept.isEmpty()) return null
    val finalIndex = nextIndex.coerceIn(0, kept.lastIndex)
    val finalPos = if (droppedCurrent) 0L else queue.positionMs.coerceAtLeast(0L)
    return PersistedQueue(kept, finalIndex, finalPos)
}

/**
 * Atomic JSON store for the playback queue, current index and position so idle service stops keep
 * the user's place. Corrupt or oversized files read as null rather than crashing the service.
 */
internal class PersistedQueueStore(private val file: File) {
    private val lock = Any()

    fun write(queue: PersistedQueue?) = synchronized(lock) {
        if (queue == null || queue.items.isEmpty()) {
            file.delete()
            return@synchronized
        }
        val bytes = encode(queue) ?: return@synchronized
        if (bytes.size > MAX_PERSISTED_QUEUE_BYTES) return@synchronized
        val parent = file.parentFile ?: return@synchronized
        parent.mkdirs()
        val temp = File(parent, file.name + ".tmp")
        try {
            temp.writeBytes(bytes)
            if (!temp.renameTo(file) && !(file.delete() && temp.renameTo(file))) return@synchronized
        } catch (_: IOException) {
            return@synchronized
        } finally {
            temp.delete()
        }
    }

    fun read(): PersistedQueue? = synchronized(lock) {
        if (!file.isFile || file.length() !in 1..MAX_PERSISTED_QUEUE_BYTES.toLong()) return@synchronized null
        return@synchronized try {
            decode(file.readBytes().toString(Charsets.UTF_8))
        } catch (_: Exception) {
            null
        }
    }

    fun clear() = synchronized(lock) { file.delete() }

    private fun encode(queue: PersistedQueue): ByteArray? {
        val array = JSONArray()
        for (item in queue.items) {
            val uri = item.localConfiguration?.uri ?: continue
            if (!isValidPersistedUri(item.mediaId, uri)) continue
            val meta = item.mediaMetadata
            val extras = meta.extras
            val obj = JSONObject()
                .put("id", item.mediaId)
                .put("uri", uri.toString())
            meta.title?.toString()?.let { obj.put("title", it) }
            meta.artist?.toString()?.let { obj.put("artist", it) }
            meta.albumTitle?.toString()?.let { obj.put("album", it) }
            meta.albumArtist?.toString()?.let { obj.put("albumArtist", it) }
            meta.durationMs?.takeIf { it > 0 }?.let { obj.put("durationMs", it) }
            meta.artworkUri?.toString()?.let { obj.put("artworkUri", it) }
            queueOccurrenceKey(item)?.let { obj.put("occ", it) }
            extras?.getByteArray(SONG_EXTRA)?.let {
                obj.put("song", Base64.getEncoder().encodeToString(it))
            }
            if (extras?.getBoolean(LYRICS_EXTRA) == true) obj.put("lyrics", true)
            extras?.getString(SAVED_SOURCE_EXTRA)?.let { obj.put("savedSource", it) }
            extras?.getString(SAVED_SHELF_EXTRA)?.let { obj.put("savedShelf", it) }
            array.put(obj)
        }
        if (array.length() == 0) return null
        val root = JSONObject()
            .put("version", VERSION)
            .put("index", queue.index.coerceIn(0, array.length() - 1))
            .put("positionMs", queue.positionMs.coerceAtLeast(0L))
            .put("items", array)
        return root.toString().toByteArray(Charsets.UTF_8)
    }

    private fun decode(json: String): PersistedQueue? {
        val root = JSONObject(json)
        if (root.optInt("version", -1) != VERSION) return null
        val array = root.optJSONArray("items") ?: return null
        val limit = minOf(array.length(), MAX_PERSISTED_QUEUE_ITEMS)
        val items = ArrayList<MediaItem>(limit)
        val seenKeys = HashSet<String>(limit)
        for (i in 0 until limit) {
            val obj = array.optJSONObject(i) ?: continue
            val id = obj.optString("id", "").takeIf { it.isNotEmpty() } ?: continue
            val uriStr = obj.optString("uri", "").takeIf { it.isNotEmpty() } ?: continue
            val uri = Uri.parse(uriStr)
            if (!isValidPersistedUri(id, uri)) continue
            val extras = Bundle()
            obj.optString("song", "").takeIf { it.isNotEmpty() }?.let { encoded ->
                runCatching { Base64.getDecoder().decode(encoded) }.getOrNull()
                    ?.let { extras.putByteArray(SONG_EXTRA, it) }
            }
            if (obj.optBoolean("lyrics", false)) extras.putBoolean(LYRICS_EXTRA, true)
            obj.optString("savedSource", "").takeIf { it.isNotEmpty() }?.let {
                extras.putString(SAVED_SOURCE_EXTRA, it)
            }
            obj.optString("savedShelf", "").takeIf { it.isNotEmpty() }?.let {
                extras.putString(SAVED_SHELF_EXTRA, it)
            }
            val meta = MediaMetadata.Builder()
                .apply {
                    obj.optString("title", "").takeIf { it.isNotEmpty() }?.let(::setTitle)
                    obj.optString("artist", "").takeIf { it.isNotEmpty() }?.let(::setArtist)
                    obj.optString("album", "").takeIf { it.isNotEmpty() }?.let(::setAlbumTitle)
                    obj.optString("albumArtist", "").takeIf { it.isNotEmpty() }?.let(::setAlbumArtist)
                    obj.optLong("durationMs", 0L).takeIf { it > 0L }?.let(::setDurationMs)
                    obj.optString("artworkUri", "").takeIf { it.isNotEmpty() }?.let { setArtworkUri(Uri.parse(it)) }
                    if (!extras.isEmpty) setExtras(extras)
                }
                .build()
            val rawItem = MediaItem.Builder().setMediaId(id).setUri(uri).setMediaMetadata(meta).build()
            val storedKey = obj.optString("occ", "").takeIf { it.isNotEmpty() && seenKeys.add(it) }
            val keyed = queueOccurrenceWithKey(rawItem, storedKey)
            queueOccurrenceKey(keyed)?.let(seenKeys::add)
            items += keyed
        }
        if (items.isEmpty()) return null
        val index = root.optInt("index", 0).coerceIn(0, items.lastIndex)
        val positionMs = root.optLong("positionMs", 0L).coerceAtLeast(0L)
        return PersistedQueue(items, index, positionMs)
    }

    private companion object {
        const val VERSION = 1
    }
}
