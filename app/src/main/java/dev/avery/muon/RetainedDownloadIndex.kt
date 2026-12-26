package dev.avery.muon

import android.database.sqlite.SQLiteException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadCursor
import androidx.media3.exoplayer.offline.DownloadProgress
import androidx.media3.exoplayer.offline.WritableDownloadIndex
import java.io.IOException

/** An unfinished operation kept after restart; its bytes are not verified against the live server. */
internal const val RETAINED_STOP_REASON = 213

/**
 * Stops retained unfinished operations once per process, before anything reads the index or
 * DownloadManager loads its initial task snapshot. Tauon reuses track numbers, so an unfinished
 * save must not keep fetching under an old address, and an unfinished removal must not run on its
 * own. Keeps every request, progress record and cached byte intact.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal class RetainedDownloadIndex(private val actual: WritableDownloadIndex) : WritableDownloadIndex by actual {
    private var inspectionFailure: IOException? = null
    private var inspected = false

    override fun setDownloadingStatesToQueued() {
        inspect()
        actual.setDownloadingStatesToQueued()
    }

    override fun getDownloads(vararg states: Int): DownloadCursor {
        inspect()
        // DefaultDownloadIndex's lazy cursor does not wrap SQLiteException, and Media3 init only catches IOException.
        val cursor = readIndex { actual.getDownloads(*states) }
        return object : DownloadCursor by cursor {
            override fun getDownload(): Download = readIndex { cursor.download }
            override fun getCount(): Int = readIndex { cursor.count }
            override fun getPosition(): Int = readIndex { cursor.position }
            override fun moveToPosition(position: Int): Boolean = readIndex { cursor.moveToPosition(position) }
            override fun close() = readIndex { cursor.close() }
        }
    }

    private inline fun <T> readIndex(read: () -> T): T = try {
        read()
    } catch (failure: SQLiteException) {
        throw IOException("Saved-copy database read failed", failure)
    }

    @Synchronized private fun inspect() {
        inspectionFailure?.let { throw it }
        if (inspected) return
        try {
            val unfinished = ArrayList<Download>()
            actual.getDownloads(*UNFINISHED).use { cursor ->
                while (cursor.moveToNext()) unfinished += cursor.download
            }
            for (row in unfinished) {
                val progress = DownloadProgress().apply {
                    bytesDownloaded = row.bytesDownloaded
                    percentDownloaded = row.percentDownloaded
                }
                actual.putDownload(
                    Download(
                        row.request,
                        Download.STATE_STOPPED,
                        row.startTimeMs,
                        row.updateTimeMs,
                        row.contentLength,
                        RETAINED_STOP_REASON,
                        Download.FAILURE_REASON_NONE,
                        progress,
                    ),
                )
            }
            inspected = true
        } catch (failure: SQLiteException) {
            val refused = IOException("Saved-copy database read failed", failure)
            inspectionFailure = refused
            throw refused
        } catch (failure: IOException) {
            // Do not rescan after a failed startup; a later scan could stop downloads started in this process.
            inspectionFailure = failure
            throw failure
        }
    }

    private companion object {
        val UNFINISHED = intArrayOf(
            Download.STATE_QUEUED,
            Download.STATE_DOWNLOADING,
            Download.STATE_REMOVING,
            Download.STATE_RESTARTING,
        )
    }
}
