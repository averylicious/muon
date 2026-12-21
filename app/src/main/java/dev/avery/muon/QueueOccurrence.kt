package dev.avery.muon

import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import java.util.UUID

private const val QUEUE_OCCURRENCE_EXTRA = "dev.avery.muon.queueOccurrence"

/** Call for each queue construction/insertion. Extras survive controller serialization and source updates. */
internal fun queueOccurrence(item: MediaItem): MediaItem =
    queueOccurrenceWithKey(item, UUID.randomUUID().toString())

/** Preserves a valid persisted occurrence UUID, or assigns a fresh one if malformed. */
internal fun queueOccurrenceWithKey(item: MediaItem, key: String?): MediaItem {
    val valid = key?.takeIf { runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false) }
        ?: UUID.randomUUID().toString()
    val extras = item.mediaMetadata.extras?.let(::Bundle) ?: Bundle()
    extras.putString(QUEUE_OCCURRENCE_EXTRA, valid)
    return item.buildUpon().setMediaMetadata(item.mediaMetadata.buildUpon().setExtras(extras).build()).build()
}

/** Temporary playlist occurrence identity only: not a media/cache/song ID or an authentication token. */
internal fun queueOccurrenceKey(item: MediaItem): String? =
    item.mediaMetadata.extras?.getString(QUEUE_OCCURRENCE_EXTRA)?.takeIf {
        runCatching { UUID.fromString(it).toString() == it }.getOrDefault(false)
    }

/** Null if any key is missing or repeated: ambiguous rows cannot establish ownership for a deferred Undo. */
internal fun queueOccurrences(player: Player): List<Pair<String, String>>? {
    val keys = ArrayList<Pair<String, String>>(player.mediaItemCount)
    val seen = HashSet<String>()
    for (i in 0 until player.mediaItemCount) {
        val item = player.getMediaItemAt(i)
        val key = queueOccurrenceKey(item) ?: return null
        if (!seen.add(key)) return null
        keys += item.mediaId to key
    }
    return keys
}

/** Always unique, but stable only when every occurrence key is present and distinct. */
internal fun queueRowKeys(items: List<MediaItem>): List<String> {
    val keys = items.map(::queueOccurrenceKey)
    return if (keys.all { it != null } && keys.toSet().size == keys.size) keys.map { "occurrence:$it" }
    else occurrenceKeys(items.map { it.mediaId }).map { "legacy:$it" }
}
