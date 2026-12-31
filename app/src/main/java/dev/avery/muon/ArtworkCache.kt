package dev.avery.muon

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import android.content.Context
import androidx.media3.common.MediaItem
import java.io.File
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.nio.file.Files
import java.nio.file.LinkOption
import java.nio.file.attribute.BasicFileAttributes
import java.util.PriorityQueue
import okio.buffer
import okio.source

/** Roughly a large library's list pictures, about 15–25 kB each, plus some covers. */
internal const val ARTWORK_DISK_BYTES = 128L * 1024 * 1024
// A byte cap alone permits arbitrarily many tiny files.
internal const val ARTWORK_DISK_ENTRIES = 8_192

/** Above the 4 MiB cap on server covers because a smaller scaled PNG can exceed its input size.
 * Oversized entries are misses. */
internal const val ARTWORK_DISK_ENTRY_BYTES = 8L * 1024 * 1024

/**
 * Only bounds how long a cover changed in Tauon for the same song keeps showing the old one: a track
 * number reused for a different song is already a miss.
 */
internal const val ARTWORK_MAX_AGE_MS = 90L * 24 * 60 * 60 * 1000

/**
 * Keyed by the exact address the app requests. Tauon renumbers tracks after a library rebuild, so the
 * address alone could name a different song than the one whose picture was stored.
 */
internal fun artworkIdentities(endpoint: ServerEndpoint, tracks: List<TauonTrack>): Map<String, String> {
    val identities = HashMap<String, String>(tracks.size)
    for (track in tracks) identities[endpoint.url("/api1/pic/medium/${track.id}")] = artworkIdentity(track)
    return identities
}

/** The same from queued songs, which carry their own records. */
internal fun artworkIdentities(queued: List<MediaItem>): Map<String, String> = buildMap {
    for (item in queued) {
        val url = item.mediaMetadata.artworkUri?.toString() ?: continue
        val track = item.mediaMetadata.extras?.getByteArray(SONG_EXTRA)?.let(::decodeSong) ?: continue
        put(canonicalArtworkUrl(url), artworkIdentity(track))
    }
}

internal fun artworkIdentity(track: TauonTrack): String = buildString {
    appendArtworkField(track.title)
    appendArtworkField(track.artist)
    appendArtworkField(track.album)
}

// A length belongs to the field it precedes, even when the field contains a colon or NUL.
private fun StringBuilder.appendArtworkField(value: String) {
    append(value.length).append(':').append(value)
}

internal data class ArtworkRequest(val url: String, val identity: String?) {
    fun memoryKey(size: Int) = ArtworkMemoryKey(url, identity, size)
}

internal data class ArtworkMemoryKey(val url: String, val identity: String?, val size: Int)

/**
 * Publish a library's identities before any artwork of it loads. An address with no known identity is
 * never read from or written to disk; it is still fetched and kept in memory.
 */
internal object ArtworkIdentities {
    // Observable by Artwork and ArtworkTheme; an equal library snapshot does not restart loads.
    private var current by mutableStateOf<Map<String, String>>(emptyMap())
    @Synchronized fun publish(identities: Map<String, String>) { current = identities }
    fun request(url: String): ArtworkRequest {
        val canonical = canonicalArtworkUrl(url)
        return ArtworkRequest(canonical, current[canonical])
    }

    /** Short memory/publication operations only. Disk IO stays outside this lock. */
    @Synchronized fun <T> ifCurrent(request: ArtworkRequest, block: () -> T): T? =
        if (current[request.url] == request.identity) block() else null
}

/**
 * Files are named by a hash of the full URL, whose origin keeps two servers from sharing a picture, and the
 * song's identity, so a reused track number never matches. Past [maxBytes] or [maxEntries] the oldest files
 * go first. The totals are counted once and then kept, so a first scroll through a large library does not
 * list the directory for every picture it stores. Every failure is a miss.
 */
internal class ArtworkDiskCache(private val dir: File, private val maxBytes: Long = ARTWORK_DISK_BYTES,
    private val maxAgeMs: Long = ARTWORK_MAX_AGE_MS, private val maxEntries: Int = ARTWORK_DISK_ENTRIES,
    private val now: () -> Long = System::currentTimeMillis) {
    init { require(maxBytes >= 0 && maxEntries in 1..ARTWORK_DISK_ENTRIES) }
    private val lock = Any()
    private var total = -1L
    private var entries = -1

    fun read(url: String, identity: String): ByteArray? = runCatching {
        val file = file(url, identity)
        if (!file.isFile) return null
        if (now() - file.lastModified() > maxAgeMs) {
            synchronized(lock) {
                val size = file.length()
                if (file.delete()) {
                    if (total >= 0) total -= size
                    if (entries > 0) entries--
                } else { total = -1; entries = -1 }
            }
            return null
        }
        if (file.length() > ARTWORK_DISK_ENTRY_BYTES) return null
        // Check the opened stream too: length can change between the size observation and read.
        file.source().buffer().use { source ->
            if (source.request(ARTWORK_DISK_ENTRY_BYTES + 1)) null
            else source.readByteArray(source.buffer.size)
        }
    }.getOrNull()

    fun write(url: String, identity: String, bytes: ByteArray) {
        if (bytes.size.toLong() > ARTWORK_DISK_ENTRY_BYTES) return
        runCatching {
            dir.mkdirs()
            val target = file(url, identity)
            // A name of its own, so two loads of the same picture never write into one temporary file.
            val temp = File.createTempFile(target.name, ".tmp", dir)
            temp.writeBytes(bytes)
            synchronized(lock) {
                val existed = target.isFile
                val replaced = if (existed) target.length() else 0L
                if (!temp.renameTo(target)) { temp.delete(); return }
                if (total >= 0) total += bytes.size - replaced
                if (entries >= 0 && !existed) entries++
                if (total < 0 || entries < 0 || total > maxBytes || entries > maxEntries) trim()
            }
        }
    }

    // Never descends into a directory or link.
    fun clear() {
        synchronized(lock) {
            total = -1; entries = -1
            runCatching {
                var complete = true
                Files.newDirectoryStream(dir.toPath()).use { paths ->
                    for (path in paths) if (!path.toFile().delete()) complete = false
                }
                if (complete) { total = 0; entries = 0 }
            }
        }
    }

    private data class Candidate(val file: File, val bytes: Long, val modified: Long)

    // Called with the lock held. Streams the directory rather than listing or sorting all of it,
    // retaining at most the newest maxEntries + 1 candidates. A failed observation or deletion leaves
    // accounting unknown, so the next write retries.
    private fun trim() {
        total = -1; entries = -1
        val newest = PriorityQueue<Candidate>(compareBy<Candidate> { it.modified }.thenBy { it.file.name })
        var sum = 0L
        var complete = true
        fun discard(candidate: Candidate) {
            sum -= candidate.bytes
            if (!candidate.file.delete()) complete = false
        }
        Files.newDirectoryStream(dir.toPath()).use { paths ->
            for (path in paths) {
                val attributes = Files.readAttributes(path, BasicFileAttributes::class.java, LinkOption.NOFOLLOW_LINKS)
                val file = path.toFile()
                if (attributes.isSymbolicLink) {
                    if (!file.delete()) complete = false
                } else if (attributes.isRegularFile) {
                    if (file.name.endsWith(".tmp")) {
                        if (now() - attributes.lastModifiedTime().toMillis() > 60_000 && !file.delete()) complete = false
                    } else if (attributes.size() > ARTWORK_DISK_ENTRY_BYTES) {
                        if (!file.delete()) complete = false
                    } else {
                        newest.add(Candidate(file, attributes.size(), attributes.lastModifiedTime().toMillis()))
                        sum += attributes.size()
                        if (newest.size > maxEntries) discard(newest.remove())
                    }
                }
            }
        }
        while (sum > maxBytes && newest.isNotEmpty()) discard(newest.remove())
        if (complete) { total = sum; entries = newest.size }
    }

    private fun file(url: String, identity: String) = File(dir, key(url, identity))

    companion object {
        fun key(url: String, identity: String): String {
            val input = ByteBuffer.allocate(1 + 2 * Int.SIZE_BYTES + (url.length + identity.length) * Char.SIZE_BYTES)
            input.put(2) // Key version: older names are intentionally misses.
            input.putArtworkField(url)
            input.putArtworkField(identity)
            return MessageDigest.getInstance("SHA-256").digest(input.array()).joinToString("") { "%02x".format(it) }
        }

        // Write raw UTF-16 code units. Charset encoders can replace different unpaired surrogates
        // with the same bytes, even when the original strings compare unequal.
        private fun ByteBuffer.putArtworkField(value: String) {
            putInt(value.length)
            for (unit in value) putChar(unit)
        }
    }
}

internal object ArtworkStore {
    @Volatile private var disk: ArtworkDiskCache? = null

    fun disk(context: Context): ArtworkDiskCache = disk ?: synchronized(this) {
        disk ?: ArtworkDiskCache(File(context.applicationContext.cacheDir, "artwork")).also { disk = it }
    }
}
