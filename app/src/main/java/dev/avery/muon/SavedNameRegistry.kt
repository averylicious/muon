package dev.avery.muon

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteStatement
import android.os.Looper
import java.io.Closeable
import java.io.File

/**
 * Name reservations for a new save, on private disk instead of a Java HashSet. Every ID and key from
 * all states and shelves must be added before any request is sent. Names are stored as exact UTF-16
 * BLOBs ([savedCatalogSortKey]), never clipped or normalized. Close rolls everything back, so a stale
 * census cannot be reused. Media3's getKeys snapshot still exists in memory; see [SavedCatalog] for
 * the page-cache bound.
 */
internal class SavedNameRegistry private constructor(private val database: SQLiteDatabase,
    private val insert: SQLiteStatement, private val exists: SQLiteStatement,
    private val permit:SavedStorageBarrier.Lease?) : Closeable {
    private var closed = false
    private var uncertainty:Throwable?=null

    fun add(name: String) {
        requireWorker(); check(!closed); permit?.check()
        insert.clearBindings()
        insert.bindBlob(1, savedCatalogSortKey(name))
        insert.executeInsert()
        insert.clearBindings() // Do not retain the last oversized original name between probes.
    }

    operator fun contains(name: String): Boolean {
        requireWorker(); check(!closed); permit?.check()
        exists.clearBindings()
        exists.bindBlob(1, savedCatalogSortKey(name))
        return try { exists.simpleQueryForLong() != 0L } finally { exists.clearBindings() }
    }

    override fun close() {
        requireWorker()
        if (closed) return
        uncertainty?.let { throw java.io.IOException("Saved naming close uncertain; ownership retained",it) }
        try {
            try { insert.close() } finally {
                try { exists.close() } finally {
                    try { database.endTransaction() } finally { database.close() }
                }
            }
        } catch(failure:Throwable) {
            uncertainty=failure; permit?.quarantine(this); throw failure
        }
        closed=true; permit?.close()
    }

    companion object {
        fun open(context: Context,barrier:SavedStorageBarrier?=null): SavedNameRegistry {
            requireWorker()
            val directory = context.noBackupFilesDir
            check(directory.isDirectory || directory.mkdirs()) { "No private saved naming directory" }
            val permit=barrier?.shared()
            var database:SQLiteDatabase?=null
            var insert: SQLiteStatement? = null
            var exists: SQLiteStatement? = null
            try {
                permit?.check()
                database=SQLiteDatabase.openOrCreateDatabase(File(directory, "saved-save-names-v1.db"), null)
                database.execSQL("PRAGMA cache_size=-256")
                database.execSQL("CREATE TABLE IF NOT EXISTS names (name BLOB PRIMARY KEY NOT NULL)")
                database.beginTransaction()
                database.delete("names", null, null)
                insert = database.compileStatement("INSERT OR IGNORE INTO names(name) VALUES (?)")
                exists = database.compileStatement("SELECT EXISTS(SELECT 1 FROM names WHERE name=?)")
                return SavedNameRegistry(database, insert, exists,permit)
            } catch (failure: Throwable) {
                // An opaque allocation may throw after obtaining an unreturned native participant.
                // Retain all returned participants and the exact attempted context/failure as well.
                val retained=arrayOf(context,database,insert,exists,failure)
                try {
                    try { insert?.close() } finally {
                        try { exists?.close() } finally {
                            try { if (database?.inTransaction()==true) database.endTransaction() } finally { database?.close() }
                        }
                    }
                } catch(cleanup:Throwable) { if(cleanup!==failure) failure.addSuppressed(cleanup) }
                permit?.quarantine(retained)
                throw failure
            }
        }

        private fun requireWorker() = check(Looper.myLooper() != Looper.getMainLooper()) {
            "Saved naming IO requires a worker"
        }
    }
}
