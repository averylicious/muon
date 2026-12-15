package dev.avery.muon

import android.database.sqlite.SQLiteDatabase
import java.io.File
import java.nio.file.Files

private val RETIRED_DATABASES = listOf("download-byte-totals-v1.db", "download-marks-v1.db", "played-claims-v1.db",
    "played-span-order-v1.db", "saved-save-names-v1.db", "saved-projection-owners-v1.db", "saved-catalog-v1.db",
    "saved-playback-projection-v1.db")
private const val RETIRED_SCRATCH = "ownership-scratch"
private val RETIRED_BOOTSTRAP = Regex("download-bootstrap-[0-9a-f-]+-(records|changed)\\.db(-journal|-wal|-shm)?")

/**
 * Deletes derived stores earlier versions kept in [noBackup] (`noBackupFilesDir`), by exact name only.
 * Media3's download index lives in `databases/` and is never touched here; neither are the stores
 * still in use. Best effort: a leftover file is harmless.
 */
internal fun deleteRetiredStorageFiles(noBackup: File) {
    // deleteDatabase also removes the -journal, -wal and -shm siblings.
    for (name in RETIRED_DATABASES) runCatching { SQLiteDatabase.deleteDatabase(File(noBackup, name)) }
    runCatching {
        val scratch = File(noBackup, RETIRED_SCRATCH)
        if (!Files.isSymbolicLink(scratch.toPath())) scratch.deleteRecursively()
    }
    runCatching {
        noBackup.listFiles()?.forEach { file ->
            if (RETIRED_BOOTSTRAP.matches(file.name) && Files.isRegularFile(file.toPath(),
                    java.nio.file.LinkOption.NOFOLLOW_LINKS)) file.delete()
        }
    }
}
