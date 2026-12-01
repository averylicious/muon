package dev.avery.muon

/**
 * [next] must be the player's own answer (`Timeline.getNextWindowIndex` with repeat off), so shuffle
 * follows the shuffled order, not the list's. Stops at anything out of range and at a loop, so a
 * malformed order can never hang the screen.
 */
internal fun upNextOrder(current: Int, count: Int, next: (Int) -> Int): List<Int> {
    if (current !in 0 until count) return emptyList()
    val order = ArrayList<Int>()
    val seen = HashSet<Int>().apply { add(current) }
    var index = next(current)
    while (index in 0 until count && seen.add(index)) {
        order += index
        index = next(index)
    }
    return order
}

internal data class QueueLength(val millis: Long, val complete: Boolean)

/** Null, zero and negative lengths are unknown: they make the total incomplete. */
internal fun queueLength(durations: List<Long?>): QueueLength {
    var total = 0L
    var complete = true
    for (duration in durations) {
        if (duration == null || duration <= 0) { complete = false; continue }
        if (duration > Long.MAX_VALUE - total) {
            total = Long.MAX_VALUE
            complete = false // The representable total is only a lower bound.
        } else total += duration
    }
    return QueueLength(total, complete)
}

internal fun queueSummary(count: Int, length: QueueLength): String {
    val songs = "$count ${if (count == 1) "song" else "songs"}"
    if (count == 0 || length.millis <= 0) return songs
    // Divide before rounding: adding 30 seconds first can overflow.
    val minutes = (length.millis / 60_000 + if (length.millis % 60_000 >= 30_000) 1 else 0).coerceAtLeast(1)
    val time = if (minutes < 60) "$minutes ${if (minutes == 1L) "minute" else "minutes"}"
        else "${minutes / 60} ${if (minutes / 60 == 1L) "hour" else "hours"}" +
            (if (minutes % 60 > 0) " ${minutes % 60} min" else "")
    return if (length.complete) "$songs, $time" else "$songs, at least $time"
}

/**
 * An item read back from the player may come without its address, and the playback service accepts
 * only addresses it can validate. A saved copy returns its own exact handle, never a
 * stream address rebuilt from a track number. Null when the ID is not one Muon made.
 */
internal fun restoreUrl(mediaId: String): String? {
    if (isSavedHandle(mediaId)) return SavedRef.parse(mediaId)?.handle
    val id = mediaId.substringAfterLast('/', "").toLongOrNull()?.takeIf { it >= 0 } ?: return null
    val endpoint = runCatching { ServerEndpoint.parse(mediaId.substringBeforeLast('/')) }.getOrNull() ?: return null
    return if (endpoint.origin + "/$id" == mediaId) endpoint.url("/api1/file/$id") else null
}

/** Rows before "Show all"; the count and total beside *Next up* still cover the whole queue. */
internal const val QUEUE_WINDOW = 50

/**
 * Keyed by occurrence rather than list position, so other rows keep their state (a swipe in progress,
 * their place on screen) when a song is removed or moved.
 */
internal fun occurrenceKeys(mediaIds: List<String>): List<String> {
    val seen = HashMap<String, Int>()
    return mediaIds.map { id ->
        val n = seen.merge(id, 1, Int::plus)!!
        "$id#$n"
    }
}

internal fun <T> List<T>.moved(from: Int, to: Int): List<T> {
    if (from !in indices || to !in indices || from == to) return this
    return toMutableList().apply { add(to, removeAt(from)) }
}

/**
 * Player (from, to) indices for a move between shown positions, null for no move. [indices] holds the
 * player index of each shown position when the drag began, and must be consecutive: do not offer
 * reordering with shuffle on, where list and playing order differ.
 */
internal fun queueMove(indices: List<Int>, from: Int, to: Int): Pair<Int, Int>? {
    if (from !in indices.indices || to !in indices.indices || from == to) return null
    return indices[from] to indices[to]
}

/**
 * Pixels to scroll this frame, negative toward [start], up to [max]. [top] and [bottom] are the dragged
 * row's edges; [start] and [end] are the list's visible bounds; [edge] is the band's depth in pixels.
 */
internal fun edgeScroll(top: Float, bottom: Float, start: Float, end: Float, edge: Float, max: Float): Float = when {
    edge <= 0f -> 0f
    top < start + edge -> -max * ((start + edge - top) / edge).coerceIn(0f, 1f)
    bottom > end - edge -> max * ((bottom - (end - edge)) / edge).coerceIn(0f, 1f)
    else -> 0f
}
