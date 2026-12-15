package dev.avery.muon

import android.database.sqlite.SQLiteDatabase
import java.io.File
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.SQLiteMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[34],manifest=Config.NONE)
@SQLiteMode(SQLiteMode.Mode.NATIVE)
class RetiredStorageFilesTest {
    private val app get()=RuntimeEnvironment.getApplication()
    private fun database(file:File) {
        file.parentFile?.mkdirs()
        SQLiteDatabase.openOrCreateDatabase(file,null).use { it.execSQL("CREATE TABLE IF NOT EXISTS t(x INTEGER)") }
    }
    private fun siblings(file:File)=listOf("-journal","-wal","-shm").map { File(file.path+it).apply { writeText("x") } }

    @Test fun deletesOnlyRetiredDerivedStores() {
        val root=app.noBackupFilesDir
        val retired=listOf("download-byte-totals-v1.db","download-marks-v1.db","played-claims-v1.db",
            "played-span-order-v1.db","saved-save-names-v1.db","saved-projection-owners-v1.db").map { File(root,it) }
        retired.forEach(::database)
        val retiredSiblings=retired.flatMap(::siblings)
        val scratch=File(root,"ownership-scratch/census-1.db").also(::database)
        val bootstrap=listOf("download-bootstrap-0f1e2d3c-1111-4222-8333-444455556666-records.db",
            "download-bootstrap-0f1e2d3c-1111-4222-8333-444455556666-changed.db-wal").map { File(root,it).apply { writeText("x") } }
        val catalog=File(root,"saved-catalog-v1.db").also(::database)
        val projection=File(root,"saved-playback-projection-v1.db").also(::database)
        val unrelated=File(root,"download-bootstrap-notes.txt").apply { writeText("x") }
        val media3=app.getDatabasePath("exoplayer_internal.db").also(::database)
        val retained=File(app.cacheDir,"muon-retained-startup-phone.ids").apply { parentFile?.mkdirs(); writeText("x") }

        deleteRetiredStorageFiles(root)

        (retired+retiredSiblings+bootstrap).forEach { assertFalse(it.name,it.exists()) }
        assertFalse(scratch.parentFile!!.exists())
        listOf(catalog,projection,unrelated,media3,retained).forEach { assertTrue(it.name,it.exists()) }
        SQLiteDatabase.openDatabase(media3.path,null,SQLiteDatabase.OPEN_READONLY).use {
            assertEquals(0L,it.compileStatement("SELECT COUNT(*) FROM t").simpleQueryForLong())
        }
    }

    @Test fun anEmptyOrMissingRootIsANoOp() {
        deleteRetiredStorageFiles(File(app.noBackupFilesDir,"absent"))
        deleteRetiredStorageFiles(app.noBackupFilesDir)
    }
}
