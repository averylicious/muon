@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import androidx.media3.datasource.cache.Cache
import androidx.media3.exoplayer.offline.DownloadIndex

/**
 * Removes every [cache] key that no [index] row names, in any state, unless [spare]. Media3 deletes
 * unindexed span files itself when the cache opens, but never a still-indexed key whose row is gone.
 * Only before any manager, download, removal or reader can use [cache]: a key written after the snapshot
 * would look orphaned. A failed index read throws before anything is removed. Returns how many keys went.
 */
internal fun sweepOrphans(cache: Cache, index: DownloadIndex, spare: (String) -> Boolean): Int {
    val keys = cache.keys
    val owned = HashSet<String>()
    forEachIndexRow(index) { owned += it.key }
    var swept = 0
    for (key in keys) if (key !in owned && !spare(key)) {
        cache.removeResource(key)
        swept++
    }
    return swept
}
