package dev.avery.muon

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import java.util.concurrent.Executor
import java.util.concurrent.RejectedExecutionException

/**
 * A played copy's own cover ([art]) and Tauon's plain lyrics ([lyrics]), named by its played-copy key.
 * Optional: neither is asked for until the copy's audio is kept, and neither failing touches it.
 *
 * Files are written and deleted only on [worker], which must run work on its own thread, never on the
 * caller: the evictor calls [total] and [forget] under the cache's lock, and those change only the
 * byte counts kept here. A cover or lyrics that land after their copy has gone are deleted when they
 * land; one missed even so is swept at the next start ([sweep]).
 *
 * [cachedCover] is the artwork cache's copy of the cover at an address for a song's identity
 * ([artworkIdentity]), tried before Tauon is asked.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class PlayedExtras(val art: DownloadArt, val lyrics: SavedLyrics, private val worker: Executor,
    private val cachedCover: (url: String, identity: String) -> ByteArray? = { _, _ -> null }) : PlayedSideBytes {
    /** The phone's cache, once open. Until then no copy is held, so nothing is fetched or kept. */
    @Volatile var cache: Cache? = null
    /** Told the new [total] whenever it changes, on any thread, possibly under the cache's lock. */
    @Volatile var report: (Long) -> Unit = {}

    private val sizes = HashMap<String, Long>()
    private var sum = 0L

    private val covers = DownloadArtworkWork(worker, ::fetchCover, { key -> art.removeEntry(key); measure(key) },
        knownRejectionBeforeSubmission = true)
    private val words = DownloadArtworkWork(worker, ::fetchLyrics, { key -> lyrics.remove(key); measure(key) },
        knownRejectionBeforeSubmission = true)

    /** After [key]'s audio is kept: its cover from [cover], and its lyrics from [lyricsFrom] ("origin/track") when Tauon has some. */
    fun queue(key: String, cover: String, lyricsFrom: String?) {
        covers.fetch(key, cover)
        if (lyricsFrom != null) words.fetch(key, lyricsFrom)
    }

    override fun total(): Long = synchronized(sizes) { sum }

    override fun forget(key: String) {
        drop(key)
        try { worker.execute { covers.remove(key); words.remove(key) } }
        catch (_: RejectedExecutionException) { /* Swept at the next start. */ }
    }

    /**
     * Only before anything can copy, fetch or remove: deletes covers and lyrics that no key in [keys]
     * owns, and counts the rest.
     */
    fun sweep(keys: Collection<String>) {
        val kept = HashMap<String, Long>()
        runCatching { art.sweep(keys) }.getOrNull()?.forEach { (key, bytes) -> kept[key] = (kept[key] ?: 0L) + bytes }
        runCatching { lyrics.sweep(keys) }.getOrNull()?.forEach { (key, bytes) -> kept[key] = (kept[key] ?: 0L) + bytes }
        val total = synchronized(sizes) {
            sizes.clear(); sizes.putAll(kept)
            sum = kept.values.sum()
            sum
        }
        report(total)
    }

    private fun held(key: String): Boolean = runCatching { cache?.getCachedSpans(key)?.isNotEmpty() == true }.getOrDefault(false)

    private fun song(key: String): TauonTrack? = runCatching {
        cache?.getContentMetadata(key)?.get(SONG_METADATA, null as ByteArray?)?.let(::decodeSong)
    }.getOrNull()

    private fun fetchCover(key: String, url: String) {
        if (!held(key)) return
        if (!art.hasEntry(key)) {
            val kept = song(key)?.let { runCatching { cachedCover(url, artworkIdentity(it)) }.getOrNull() }
            if (kept != null && kept.size.toLong() in 1..SAVED_COVER_BYTES) art.keepEntry(key, kept) else art.fetchEntry(key, url)
        }
        measure(key)
    }

    private fun fetchLyrics(key: String, from: String) {
        if (!held(key)) return
        lyrics.fetch(key, from)
        measure(key)
    }

    // Reads and deletes files: worker only.
    private fun measure(key: String) {
        if (!held(key)) {
            art.removeEntry(key); lyrics.remove(key)
            drop(key)
            return
        }
        val bytes = art.size(key) + lyrics.size(key)
        report(synchronized(sizes) {
            sum += bytes - (sizes.put(key, bytes) ?: 0L)
            sum
        })
    }

    private fun drop(key: String) {
        report(synchronized(sizes) {
            sizes.remove(key)?.let { sum -= it }
            sum
        })
    }
}
