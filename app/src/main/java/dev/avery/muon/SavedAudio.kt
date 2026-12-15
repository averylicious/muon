@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata

/** Suppresses THIS key only: inventory may omit it. Generic storage/read failures must still abort
 * an atomic refresh. */
internal class SavedCopyRetired(val key: String) : java.io.IOException("Saved copy has a removal disposition")

/** Read boundary for one shelf. Callers receive one resource's state, never its native Cache/owner. */
internal interface SavedAudio {
    val source: DataSource.Factory
    fun inspect(key: String): SavedAudioState
    fun contains(key: String): Boolean
    fun forEachKey(visit: (String) -> Boolean)
}

/** [touchedMs] is the latest last-touch time of the key's spans, 0 when unknown. */
internal data class SavedAudioState(val coverage: SavedCoverage, val bytes: Long,
    val metadata: ContentMetadata, val displayMetadataLimited: Boolean = false, val touchedMs: Long = 0L)

/** Reads an already-open native cache, whose index and keys remain unbounded.
 * CacheDataSource is read-only: missing bytes cannot reach Tauon or create replacement cache files.
 * The optional file factory is for real-source close/containment controls, not another upstream.
 */
internal class LegacySavedAudio(private val cache: Cache, files: DataSource.Factory? = null) : SavedAudio {
    override val source: DataSource.Factory = DataSource.Factory { savedCacheReader(cache, files) }

    override fun inspect(key: String): SavedAudioState = savedAudioState(cache, key)
    override fun contains(key: String): Boolean = key in cache.keys
    override fun forEachKey(visit: (String) -> Boolean) {
        // Stable inventory ordering.
        for (key in cache.keys.sorted()) if (!visit(key)) break
    }
}

/** Scalar coverage query; metadata is the immutable value returned by Media3, not an open reader. */
internal fun savedAudioState(cache: Cache, key: String): SavedAudioState {
    val bytes = cache.getCachedBytes(key, 0, Long.MAX_VALUE)
    check(bytes >= 0) { "Invalid cached byte total" }
    val metadata = cache.getContentMetadata(key)
    // Downloads use startTimeMs; only played copies need span touch times, keeping coverage scalar for downloads.
    val touched = if (key.startsWith(PLAYED_PREFIX)) cache.getCachedSpans(key).maxOfOrNull { it.lastTouchTimestamp } ?: 0L else 0L
    return savedAudioState(bytes, metadata) { length -> cache.isCached(key, 0, length) }.copy(touchedMs = touched)
}

/** Pure coverage calculation from an already observed extent/metadata snapshot. The owner still
 * validates before publishing/using it. */
internal fun savedAudioState(bytes: Long, metadata: ContentMetadata,
    displayMetadataLimited: Boolean = false, full: (Long) -> Boolean): SavedAudioState {
    check(bytes >= 0) { "Invalid cached byte total" }
    val length = ContentMetadata.getContentLength(metadata)
    val coverage = when {
        bytes == 0L -> SavedCoverage.Missing
        length == C.LENGTH_UNSET.toLong() || length <= 0 -> SavedCoverage.UnknownLength
        full(length) -> SavedCoverage.Full
        else -> SavedCoverage.Partial
    }
    return SavedAudioState(coverage, bytes, metadata, displayMetadataLimited)
}
