@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import android.content.Intent
import androidx.media3.exoplayer.offline.DownloadService

/**
 * Skips Media3's helper lifecycle when Android restarts a sticky service before storage has opened.
 * Retained unfinished operations stay stopped ([RetainedDownloadIndex]), so an early restart has
 * nothing to resume; [OfflineStore.resume] and new commands start the service once storage is ready.
 */
abstract class InitializedDownloadService(notificationId: Int) : DownloadService(
    notificationId,
    DEFAULT_FOREGROUND_NOTIFICATION_UPDATE_INTERVAL,
    "downloads",
    R.string.downloads_channel,
    0,
) {
    private var attached = false

    final override fun onCreate() {
        if (OfflineStore.current() != null) {
            super.onCreate()
            attached = true
        }
    }

    final override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (!attached) {
            if (OfflineStore.current() == null) {
                stopSelf(startId)
                return START_NOT_STICKY
            }
            super.onCreate()
            attached = true
        }
        return super.onStartCommand(intent, flags, startId)
    }

    final override fun onTaskRemoved(rootIntent: Intent) {
        if (attached) super.onTaskRemoved(rootIntent)
    }

    final override fun onDestroy() {
        if (attached) super.onDestroy()
    }
}
