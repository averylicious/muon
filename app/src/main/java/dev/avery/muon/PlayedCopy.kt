package dev.avery.muon

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheWriter
import java.io.InterruptedIOException

/** Blocking opportunistic copy only; explicit downloads must never use this policy. */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun copyPlayedWithinLimit(
    source: CacheDataSource,
    spec: DataSpec,
    onWriterCreated: (CacheWriter) -> Unit = {},
    limit: () -> Long,
) {
    val key = requireNotNull(spec.key)
    require(key.startsWith(PLAYED_PREFIX)) { "Only played copies may be budget-limited" }
    var overLimit = false
    lateinit var writer: CacheWriter
    writer = CacheWriter(source, spec, null) { length, cached, _ ->
        val maximum = limit().coerceAtLeast(0L)
        if (cached > maximum || (length != C.LENGTH_UNSET.toLong() && length > maximum)) {
            overLimit = true
            writer.cancel()
        }
    }
    onWriterCreated(writer)
    try {
        writer.cache()
        if (overLimit) throw InterruptedIOException("Played song exceeds the selected cache limit")
    } catch (failure: Throwable) {
        runCatching { source.cache.removeResource(key) }
        throw failure
    }
}
