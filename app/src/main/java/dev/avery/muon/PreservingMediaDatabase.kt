@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package dev.avery.muon

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteException
import androidx.media3.database.StandaloneDatabaseProvider

/** Media3's default onDowngrade drops every feature table before our per-feature guards
 * run. This refuses that destructive hook and keeps the supported helper's normal creation and
 * opening behavior. Register this actual helper in [StorageStartup] before any
 * getReadable/WritableDatabase call.
 */
internal class PreservingMediaDatabase(context:Context):StandaloneDatabaseProvider(context) {
    override fun onDowngrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int) {
        throw SQLiteException("Saved media database version is newer than this build; no downgrade or table reset was performed")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int) {
        throw SQLiteException("Saved media database upgrade is unsupported by this build; existing records were kept")
    }
}
