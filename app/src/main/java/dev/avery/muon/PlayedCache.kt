package dev.avery.muon

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan

/**
 * The played-song cache: an Opus copy of each song as it plays, kept up to a limit so recent listening
 * also plays without Tauon. It shares the downloads' storage under its own keys, and only its copies are
 * ever evicted.
 */
internal const val PLAYED_PREFIX = "played:"

internal fun playedKey(id: String): String = PLAYED_PREFIX + id

/** 1 GB is a thousand million bytes, as Android's storage settings count. */
internal const val GIGABYTE = 1_000_000_000L

internal const val DEFAULT_CACHE_LIMIT = 2 * GIGABYTE

internal val CACHE_LIMITS = listOf(1 * GIGABYTE, 2 * GIGABYTE, 5 * GIGABYTE, 10 * GIGABYTE)

/** Full enough that new songs now push the oldest out: within 5% of the limit. */
internal fun cacheFull(used: Long, limit: Long): Boolean = limit > 0 && used >= limit - limit / 20

/** The played-song cache's use and limit, for Compose to read; written on the main thread. */
internal object PlayedCacheState {
    var audio by mutableLongStateOf(0L)
    /** Played copies' own covers and lyrics ([PlayedExtras]). */
    var extras by mutableLongStateOf(0L)
    val used: Long get() = audio + extras
    var limit by mutableLongStateOf(DEFAULT_CACHE_LIMIT)
}

/**
 * Bytes kept beside played copies, which count towards the played-song limit. Called under the cache's
 * own lock, so both are memory only: no file is touched and nothing waits.
 */
internal interface PlayedSideBytes {
    fun total(): Long
    /** [key]'s audio is gone: stop counting its files now, and delete them later on another thread. */
    fun forget(key: String)

    object None : PlayedSideBytes {
        override fun total() = 0L
        override fun forget(key: String) {}
    }
}

/**
 * Least-recently-played eviction for the played-song cache alone, whole songs at a time. Spans under
 * any other key (downloads) are ignored: they neither count towards the limit nor are ever removed.
 * A played-copy key that [removable] refuses, one a download row names or any before the phone index
 * has been read ([PlayedClaims]), is never evicted; the cache may then stay over its limit.
 * Called by the cache under its own lock; [resize] takes that same lock.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PlayedSongEvictor(limit: Long, private val removable: (String) -> Boolean = { true },
    private val order: PlayedSpanOrder = MemoryPlayedSpanOrder(), private val side: PlayedSideBytes = PlayedSideBytes.None,
    private val report: (Long) -> Unit) : CacheEvictor {
    @Volatile private var limit = limit
    private var size = 0L
    private var cache: Cache? = null

    private fun played(span: CacheSpan) = span.key.startsWith(PLAYED_PREFIX)

    override fun requiresCacheSpanTouches() = true
    override fun onCacheInitialized() {
        // Loading spans protects each key as if it were being written. Once startup is complete,
        // there is no writer to protect; trim an oversized played resource left by an older app.
        cache?.let { evict(it, 0, keep = null) }
    }
    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        this.cache = cache
        if (key.startsWith(PLAYED_PREFIX) && length != C.LENGTH_UNSET.toLong()) evict(cache, length, keep = key)
    }
    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        this.cache = cache
        if (!played(span)) return
        order.add(span); size += span.length
        evict(cache, 0, keep = span.key)
        report(size)
    }
    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        if (!played(span)) return
        order.remove(span); size = (size - span.length).coerceAtLeast(0)
        report(size)
    }
    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        onSpanRemoved(cache, oldSpan)
        onSpanAdded(cache, newSpan)
    }

    /** Re-query one eligible resource after each removal; never mutate an open key cursor. */
    fun clear() {
        val active = cache ?: return
        synchronized(active) {
            var guard = order.count
            while (guard-- > 0) {
                val key = order.oldest(null, removable) ?: return
                active.removeResource(key)
                side.forget(key)
            }
        }
    }

    fun resize(newLimit: Long) {
        limit = newLimit
        val cache = cache ?: return
        synchronized(cache) { evict(cache, 0, keep = null) }
    }

    /** Oldest songs first, never the one being written. */
    private fun evict(cache: Cache, required: Long, keep: String?) {
        var guard = order.count
        while (size + side.total() + required > limit && guard-- > 0) {
            val oldest = order.oldest(keep, removable) ?: return
            cache.removeResource(oldest)
            side.forget(oldest)
        }
    }
}
