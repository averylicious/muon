@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import androidx.media3.exoplayer.offline.DownloadIndex
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.UUID
import java.nio.file.Files
import java.nio.file.LinkOption

private const val BOOTSTRAP_PAGE_SIZE = 16

/** Complete status spool plus exact live-event tombstones; a derived store, see [DownloadMarkLedger]. */
internal class DownloadBootstrapSnapshot(context: Context) : Closeable {
    private val prefix = reserve(context.noBackupFilesDir)
    private val recordsFile = File("${prefix.path}-records.db")
    private val changedFile = File("${prefix.path}-changed.db")
    private var workerRecords: SQLiteDatabase? = null // Main reads it only after ready is published.
    private var mainChanges: SQLiteDatabase? = null // Separate database from the worker's transaction and I/O.
    @Volatile private var valid = true
    @Volatile private var ready = false

    /** One raw index row at a time. Even a cursor-close failure refuses the entire snapshot. */
    fun read(index: DownloadIndex) {
        try {
            cleanStale(requireNotNull(prefix.parentFile)) // Worker only, before this spool opens files.
            val db = open(recordsFile).also { workerRecords = it }
            db.execSQL("CREATE TABLE statuses(ordinal INTEGER PRIMARY KEY, id BLOB NOT NULL, state INTEGER NOT NULL, bytes INTEGER NOT NULL)")
            var ordinal = 0L
            db.compileStatement("INSERT INTO statuses VALUES(?,?,?,?)").use { insert ->
                index.getDownloads().use { cursor ->
                    while (cursor.moveToNext()) {
                        if (!valid) throw IOException("Download bootstrap invalidated")
                        val status = DownloadStatus.of(cursor.download)
                        insert.bindLong(1,ordinal); insert.bindBlob(2,savedCatalogSortKey(status.id))
                        insert.bindLong(3,status.state.toLong()); insert.bindLong(4,status.bytesDownloaded)
                        insert.executeInsert(); insert.clearBindings()
                        if (ordinal == Long.MAX_VALUE) throw IOException("Download bootstrap count exhausted")
                        ordinal++
                    }
                }
            }
            ready = valid
        } catch (_: Exception) { valid = false; ready = false }
    }

    /** Main-only. No full ID set; an unreadable tombstone invalidates every pending snapshot row. */
    fun changed(id: String) {
        if (!valid) return
        try {
            val db = mainChanges ?: open(changedFile).also {
                mainChanges = it; it.execSQL("CREATE TABLE changed(id BLOB PRIMARY KEY NOT NULL)")
            }
            db.compileStatement("INSERT OR IGNORE INTO changed VALUES(?)").use {
                it.bindBlob(1,savedCatalogSortKey(id)); it.executeInsert()
            }
        } catch (_: Exception) { valid = false }
    }

    /** Main-only. A small page, never a library-sized Runnable payload. */
    fun page(offset: Long): List<DownloadStatus> {
        require(offset >= 0)
        if (!valid || !ready) throw IOException("Download bootstrap unavailable")
        val db = workerRecords ?: throw IOException("Download bootstrap unavailable")
        return db.rawQuery("SELECT id,state,bytes FROM statuses WHERE ordinal>=? ORDER BY ordinal LIMIT " + BOOTSTRAP_PAGE_SIZE,
            arrayOf(offset.toString())).use { cursor ->
            val batch = ArrayList<DownloadStatus>(BOOTSTRAP_PAGE_SIZE)
            while (cursor.moveToNext()) batch += DownloadStatus(savedCatalogText(cursor.getBlob(0)),cursor.getInt(1),cursor.getLong(2))
            batch
        }
    }

    fun unchanged(id: String): Boolean {
        if (!valid || !ready) return false
        val db = mainChanges ?: return true
        return try { db.compileStatement("SELECT EXISTS(SELECT 1 FROM changed WHERE id=?)").use {
            it.bindBlob(1,savedCatalogSortKey(id)); it.simpleQueryForLong() == 0L
        } } catch (_: Exception) { valid = false; false }
    }

    override fun close() {
        valid = false; ready = false
        runCatching { workerRecords?.close() }; workerRecords = null
        runCatching { mainChanges?.close() }; mainChanges = null
        try {
            for (file in listOf(recordsFile,changedFile)) {
                runCatching { SQLiteDatabase.deleteDatabase(file) }
            }
        } finally { synchronized(scratchLock) { active.remove(prefix) } }
    }

    companion object {
        private val scratchLock = Any()
        private val active = HashSet<File>()
        private val scanned = HashSet<File>() // The app has one private root and one process.
        private val scratchName = Regex("(download-bootstrap-[0-9a-f]{8}-[0-9a-f]{4}-4[0-9a-f]{3}-[89ab][0-9a-f]{3}-[0-9a-f]{12})-(records|changed)\\.db(?:-journal|-wal|-shm)?")
        private fun reserve(root:File):File = synchronized(scratchLock) {
            File(root,"download-bootstrap-${UUID.randomUUID()}").also { active.add(it) }
        }
        /** Removes process-kill leftovers: derived data only, never native journals, links or a prefix
         * any live snapshot reserved. A snapshot may register mid-scan, so each check and unlink share
         * one short lock. Bounds the entries inspected, not just deleted; a failed cleanup is ignored. */
        private fun cleanStale(root:File) {
            try {
                // The framework's private parent may be aliased inside the app's mount namespace.
                // Resolve that trusted parent on this worker, never a link at the cleanup leaf.
                val canonical = File(requireNotNull(root.parentFile).canonicalFile,root.name)
                if (!synchronized(scratchLock) { scanned.add(canonical) }) return
                fun located() = root.canonicalFile == canonical && canonical.absoluteFile == canonical.canonicalFile
                if (!canonical.isDirectory || !located() || Files.isSymbolicLink(root.toPath())) return
                Files.newDirectoryStream(canonical.toPath()).use { entries ->
                    var inspected = 0
                    for (path in entries) {
                        if (++inspected > 128) break
                        val match = scratchName.matchEntire(path.fileName.toString()) ?: continue
                        synchronized(scratchLock) {
                            // Prefix names are process-unique; conservatively protect an active name
                            // even when another Context supplied the same root with different spelling.
                            if (active.any { it.name == match.groupValues[1] }) return@synchronized
                            try {
                                if (!Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS) || !located()) return@synchronized
                                val links = Files.getAttribute(path,"unix:nlink",LinkOption.NOFOLLOW_LINKS) as? Number
                                if (links?.toLong() == 1L && located()) Files.deleteIfExists(path)
                            } catch (_: Exception) { /* Scratch cleanup cannot refuse a real index scan. */ }
                        }
                    }
                }
            } catch (_: Exception) { /* Missing/unsupported roots retain leftovers; no authority inferred. */ }
        }
    }

    private fun open(file: File): SQLiteDatabase {
        val parent = requireNotNull(file.parentFile)
        check(parent.isDirectory || parent.mkdirs()) { "No private bootstrap directory" }
        return SQLiteDatabase.openOrCreateDatabase(file,null).also { it.execSQL("PRAGMA cache_size=-256") }
    }
}
