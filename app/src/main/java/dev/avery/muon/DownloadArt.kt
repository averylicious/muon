package dev.avery.muon

import java.io.File
import java.io.FileOutputStream
import java.io.FileInputStream
import java.io.InputStream
import java.io.IOException
import java.nio.file.Files
import okio.source
import okio.buffer
import java.io.OutputStream
import okhttp3.Call
import java.security.MessageDigest
import java.nio.file.LinkOption
import okhttp3.Request

internal const val SAVED_ENTRY_SALT = "muon-saved-entry"
internal const val PLAYED_ENTRY_SALT = "muon-played-copy"
internal const val SAVED_COVER_BYTES = 4L * 1024 * 1024

/** One flat file name for any ID, whatever its characters; [salt] keeps one store's names apart from another's. */
internal fun savedEntryName(salt: String, id: String): String {
    val digest = MessageDigest.getInstance("SHA-256").digest("$salt\u0000$id".toByteArray(Charsets.UTF_8))
    return "entry-" + digest.joinToString("") { "%02x".format(it) }
}

/**
 * Saved copies keep their own covers because the artwork cache is trimmed by size and age, and
 * Disconnect clears it.
 *
 * Each new save owns its cover, named from that entry's own request ID, fetched once when the save is
 * asked for and removed with it. Older downloads kept one cover per track number, shared by every copy
 * of that number and possibly fetched after the number had moved to another song; those files are
 * neither shown for a saved copy, served for a live song, adopted by a new save nor deleted.
 *
 * A played copy's cover is kept the same way in its own folder, named by its played-copy key under
 * [PLAYED_ENTRY_SALT].
 */
internal class DownloadArt(private val dir: File,
    private val calls:Call.Factory?=null,
    private val outputs:(File)->OutputStream={FileOutputStream(it)},
    private val inputs:(File)->InputStream={FileInputStream(it)},
    private val salt:String=SAVED_ENTRY_SALT) {
    @Volatile private var retained:SavedCoverIo?=null
    private fun retain(owner:SavedCoverIo)=synchronized(this) {
        if(retained==null) retained=owner
    }
    private fun entryFile(requestId: String): File = File(dir, savedEntryName(salt, requestId))

    fun hasEntry(requestId: String): Boolean = try {
        if(retained!=null) false else entryFile(requestId).let { file -> checkCoverPath(file); file.isFile }
    } catch(_:IOException) { false }

    /** Null when absent, over the cover size cap, unreadable or while ownership is uncertain. Never an
     * older per-track cover. */
    fun forEntry(requestId: String): ByteArray? {
        if(retained!=null) return null
        val io=SavedCoverIo()
        try {
            try {
                val file=entryFile(requestId)
                checkCoverPath(file)
                if(!file.isFile || file.length() !in 1..COVER_BYTES) return null
                val input=inputs(file).also { io.input=it }
                val source=input.source().buffer().also { io.source=it }
                if(source.request(COVER_BYTES+1)) return null
                val bytes=source.readByteArray(source.buffer.size)
                checkCoverPath(file)
                return bytes.takeIf { it.isNotEmpty() }
            } finally { io.finish() }
        } catch(failure:SavedCoverCloseUncertain) { retain(failure.owner); return null }
        catch(_:Exception) { return null }
    }

    /** Blocking; call it off the main thread. The finite metadata client's whole-call deadline also
     * bounds a slow-drip response. */
    fun fetchEntry(requestId: String, url: String) {
        retained?.let { throw SavedCoverCloseUncertain(it,null) }
        if (hasEntry(requestId)) return
        try {
            val io=SavedCoverIo()
            val target=entryFile(requestId)
            checkCoverPath(target) // Optional fetch must not follow a pre-existing outside path.
            var temp:File?=null
            var closed=false
            try {
                var failure:Throwable?=null
                try {
                    io.response=(calls ?: Transport.metadataClient).newCall(Request.Builder().url(url).build()).execute()
                    val response=requireNotNull(io.response)
                    val source=response.body?.source()?.also { io.source=it }
                    if(!response.isSuccessful || source==null || source.request(COVER_BYTES+1)) return
                    val bytes=source.readByteArray(source.buffer.size)
                    if(bytes.isEmpty()) return
                    dir.mkdirs()
                    checkCoverPath(target) // Recheck after network work, before creating an output.
                    // Only this fetch owns its temporary; old/uncertain files are not cleanup targets.
                    val pending=File.createTempFile(target.name+".fetch-", ".part",dir)
                    temp=pending; io.disposition=pending
                    val output=outputs(pending).also { io.output=it }
                    output.write(bytes); output.flush()
                } catch(error:Throwable) { failure=error; throw error }
                finally {
                    try { io.finish(); closed=true } catch(unknown:SavedCoverCloseUncertain) {
                        if(failure!=null && failure!==unknown && failure!==unknown.cause) unknown.addSuppressed(failure)
                        throw unknown
                    }
                }
                // Publication is after BOTH observable closes, never after a quiet response close.
                checkCoverPath(target)
                temp?.renameTo(target)
            } finally {
                // A known-closed write/rename failure may leave a partial cover. Never unlink after
                // an unknown close: that exact file/handle belongs to the retained I/O owner.
                if(closed) temp?.let { checkCoverPath(it); it.delete() }
            }
        } catch(unknown:SavedCoverCloseUncertain) { retain(unknown.owner); throw unknown }
        catch(_:Exception) { /* Optional cover failure. */ }
    }

    /** [fetchEntry] for cover bytes already on the phone. Blocking. */
    fun keepEntry(requestId: String, bytes: ByteArray) {
        retained?.let { throw SavedCoverCloseUncertain(it,null) }
        if (bytes.isEmpty() || bytes.size > COVER_BYTES || hasEntry(requestId)) return
        try {
            val io=SavedCoverIo()
            val target=entryFile(requestId)
            checkCoverPath(target)
            dir.mkdirs()
            checkCoverPath(target)
            val pending=File.createTempFile(target.name+".fetch-", ".part",dir)
            io.disposition=pending
            var closed=false
            try {
                var failure:Throwable?=null
                try {
                    val output=outputs(pending).also { io.output=it }
                    output.write(bytes); output.flush()
                } catch(error:Throwable) { failure=error; throw error }
                finally {
                    try { io.finish(); closed=true } catch(unknown:SavedCoverCloseUncertain) {
                        if(failure!=null && failure!==unknown && failure!==unknown.cause) unknown.addSuppressed(failure)
                        throw unknown
                    }
                }
                checkCoverPath(target)
                pending.renameTo(target)
            } finally { if(closed) { checkCoverPath(pending); pending.delete() } }
        } catch(unknown:SavedCoverCloseUncertain) { retain(unknown.owner); throw unknown }
        catch(_:Exception) { /* Optional cover failure. */ }
    }

    /** The stored cover's size in bytes; 0 when there is none or it cannot be checked. */
    fun size(requestId: String): Long = try {
        if(retained!=null) 0L else entryFile(requestId).let { file -> checkCoverPath(file); if(file.isFile) file.length() else 0L }
    } catch(_:IOException) { 0L }

    /**
     * Only before anything can fetch or keep a cover: deletes every entry file and leftover temporary
     * that no ID in [keep] names, and returns the kept IDs' sizes. Files not named `entry-`, such as an
     * older per-track cover, stay.
     */
    fun sweep(keep: Collection<String>): Map<String, Long> {
        if(retained!=null) throw IOException("Saved-cover ownership uncertain; sweep refused")
        val names=keep.associateBy { savedEntryName(salt,it) }
        val sizes=HashMap<String, Long>()
        for(file in dir.listFiles().orEmpty()) {
            if(!file.name.startsWith("entry-") || !Files.isRegularFile(file.toPath(),LinkOption.NOFOLLOW_LINKS)) continue
            checkCoverPath(file)
            val id=names[file.name]
            if(id==null) file.delete() else sizes[id]=file.length()
        }
        return sizes
    }

    /** Any other file, including an older per-track cover, stays. */
    fun removeEntry(requestId: String) {
        if(retained!=null) throw IOException("Saved-cover ownership uncertain; removal refused")
        val file=entryFile(requestId)
        checkCoverPath(file)
        file.delete()
    }

    private fun checkCoverPath(file:File) {
        if(dir.absoluteFile!=dir.canonicalFile || file.absoluteFile!=file.canonicalFile ||
            Files.isSymbolicLink(dir.toPath()) || Files.isSymbolicLink(file.toPath()) ||
            (dir.exists() && !dir.isDirectory)) throw IOException("Saved cover path changed")
    }
    private companion object { const val COVER_BYTES = SAVED_COVER_BYTES }
}
