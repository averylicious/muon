package dev.avery.muon

import java.io.File
import java.security.MessageDigest
import okhttp3.Call
import okhttp3.Request
import okio.buffer
import okio.source

internal const val SAVED_ENTRY_SALT = "muon-saved-entry"
internal const val PLAYED_ENTRY_SALT = "muon-played-copy"
internal const val SAVED_COVER_BYTES = 4L * 1024 * 1024

private val HEX = "0123456789abcdef".toCharArray()

/** One flat file name for any ID, whatever its characters; [salt] keeps one store's names apart from another's. */
internal fun savedEntryName(salt: String, id: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest("$salt\u0000$id".toByteArray(Charsets.UTF_8))
    val chars = CharArray(6 + digest.size * 2)
    "entry-".toCharArray(chars)
    for (i in digest.indices) {
        val b = digest[i].toInt()
        chars[6 + i * 2] = HEX[(b ushr 4) and 0x0f]
        chars[7 + i * 2] = HEX[b and 0x0f]
    }
    return String(chars)
}

/**
 * Saved copies keep their own covers because the artwork cache is trimmed by size and age, and
 * Disconnect clears it.
 *
 * Each new save owns its cover, named from that entry's own request ID, fetched once when the save
 * finishes and removed with it. Older downloads kept one cover per track number, shared by every copy
 * of that number and possibly fetched after the number had moved to another song; those files are
 * neither shown for a saved copy, served for a live song, adopted by a new save nor deleted.
 *
 * A played copy's cover is kept the same way in its own folder, named by its played-copy key under
 * [PLAYED_ENTRY_SALT].
 */
internal class DownloadArt(
    private val dir: File,
    private val calls: Call.Factory? = null,
    private val salt: String = SAVED_ENTRY_SALT,
) {
    private fun entryFile(requestId: String): File = File(dir, savedEntryName(salt, requestId))

    fun hasEntry(requestId: String): Boolean = entryFile(requestId).isFile

    /** Null when absent, over the cover size cap, or unreadable. Never an older per-track cover. */
    fun forEntry(requestId: String): ByteArray? {
        return try {
            val file = entryFile(requestId)
            if (!file.isFile || file.length() !in 1..SAVED_COVER_BYTES) return null
            file.source().buffer().use { source ->
                if (source.request(SAVED_COVER_BYTES + 1)) return null
                source.readByteArray().takeIf { it.isNotEmpty() }
            }
        } catch (_: Exception) {
            null
        }
    }

    /** Blocking; call it off the main thread. The finite metadata client's whole-call deadline also
     * bounds a slow-drip response. */
    fun fetchEntry(requestId: String, url: String) {
        if (hasEntry(requestId)) return
        try {
            val bytes = (calls ?: Transport.metadataClient).newCall(Request.Builder().url(url).build())
                .execute().use { response ->
                    val source = response.body?.source() ?: return
                    if (!response.isSuccessful || source.request(SAVED_COVER_BYTES + 1)) return
                    source.readByteArray()
                }
            writeEntry(requestId, bytes)
        } catch (_: Exception) {
            // Optional cover failure.
        }
    }

    /** [fetchEntry] for cover bytes already on the phone. Blocking. */
    fun keepEntry(requestId: String, bytes: ByteArray) {
        if (hasEntry(requestId)) return
        try {
            writeEntry(requestId, bytes)
        } catch (_: Exception) {
            // Optional cover failure.
        }
    }

    private fun writeEntry(requestId: String, bytes: ByteArray) {
        if (bytes.isEmpty() || bytes.size > SAVED_COVER_BYTES) return
        val target = entryFile(requestId)
        dir.mkdirs()
        val temp = File.createTempFile(target.name + ".fetch-", ".part", dir)
        try {
            temp.writeBytes(bytes)
            temp.renameTo(target)
        } finally {
            temp.delete()
        }
    }

    /** The stored cover's size in bytes; 0 when there is none. */
    fun size(requestId: String): Long = entryFile(requestId).let { if (it.isFile) it.length() else 0L }

    /**
     * Only before anything can fetch or keep a cover: deletes every entry file and leftover temporary
     * that no ID in [keep] names, and returns the kept IDs' sizes. Files not named `entry-`, such as an
     * older per-track cover, stay.
     */
    fun sweep(keep: Collection<String>): Map<String, Long> {
        val names = keep.associateBy { savedEntryName(salt, it) }
        val sizes = HashMap<String, Long>()
        for (file in dir.listFiles().orEmpty()) {
            if (!file.name.startsWith("entry-") || !file.isFile) continue
            val id = names[file.name]
            if (id == null) file.delete() else sizes[id] = file.length()
        }
        return sizes
    }

    /** Any other file, including an older per-track cover, stays. */
    fun removeEntry(requestId: String) {
        entryFile(requestId).delete()
    }
}
