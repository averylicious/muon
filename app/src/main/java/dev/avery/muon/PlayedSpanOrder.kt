@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import androidx.media3.datasource.cache.CacheSpan
import java.util.TreeSet

/** Eviction ordering only. */
internal interface PlayedSpanOrder {
    val count: Long
    fun add(span: CacheSpan)
    fun remove(span: CacheSpan)
    fun oldest(keep: String?, removable: (String) -> Boolean): String?
}

internal class MemoryPlayedSpanOrder : PlayedSpanOrder {
    private val spans = TreeSet<CacheSpan> { a, b ->
        if (a.lastTouchTimestamp != b.lastTouchTimestamp) a.lastTouchTimestamp.compareTo(b.lastTouchTimestamp) else a.compareTo(b)
    }
    override val count: Long get() = spans.size.toLong()
    override fun add(span: CacheSpan) { spans.add(span) }
    override fun remove(span: CacheSpan) { spans.remove(span) }
    override fun oldest(keep: String?, removable: (String) -> Boolean): String? =
        spans.firstOrNull { it.key != keep && removable(it.key) }?.key
}
