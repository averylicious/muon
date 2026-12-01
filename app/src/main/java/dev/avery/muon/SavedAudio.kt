@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata

/** Maximum UTF-16 byte length for saved download/cover/played keys. */
internal const val MIGRATION_KEY_BYTES = 16 * 1024

/** Suppresses THIS key only: inventory may omit it. Generic storage/read failures must still abort
 * an atomic refresh. */
internal class SavedCopyRetired(val key: String) : java.io.IOException("Saved copy has a removal disposition")

/** Read boundary for one shelf. Callers receive one resource's state, never its native Cache/owner.
 * A leased implementation ([BarrierSavedAudio]) must hold its lease for inspection and keep a source's
 * lease until actual close. This interface grants no write, completion, removal or remote-identity
 * authority.
 */
internal interface SavedAudio {
    val source: DataSource.Factory
    fun inspect(key: String): SavedAudioState
    fun contains(key: String): Boolean
    fun forEachKey(visit: (String) -> Boolean)
}

internal data class SavedAudioState(val coverage: SavedCoverage, val bytes: Long,
    val metadata: ContentMetadata, val displayMetadataLimited: Boolean = false)

/** Reads an already-open native cache, whose index and keys remain unbounded.
 * CacheDataSource is read-only: missing bytes cannot reach Tauon or create replacement cache files.
 * The optional file factory is for real-source close/containment controls, not another upstream.
 */
internal class LegacySavedAudio(private val cache: Cache, files: DataSource.Factory? = null) : SavedAudio {
    override val source: DataSource.Factory = DataSource.Factory { savedCacheReader(cache, files) }

    override fun inspect(key: String): SavedAudioState = savedAudioState(cache, key)
    override fun contains(key: String): Boolean = key in cache.keys
    override fun forEachKey(visit: (String) -> Boolean) {
        // Stable inventory ordering; production played inventory supplies its disk order instead.
        for (key in cache.keys.sorted()) if (!visit(key)) break
    }
}

/** Scalar coverage query; metadata is the immutable value returned by Media3, not an open reader. */
internal fun savedAudioState(cache: Cache, key: String): SavedAudioState {
    val bytes = cache.getCachedBytes(key, 0, Long.MAX_VALUE)
    check(bytes >= 0) { "Invalid cached byte total" }
    val metadata = cache.getContentMetadata(key)
    return savedAudioState(bytes, metadata) { length -> cache.isCached(key, 0, length) }
}

/** Pure coverage calculation from an already observed extent/metadata snapshot. It grants no
 * future read or removal authority; the owner still validates before publishing/using it. */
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
