package dev.avery.muon

import android.app.Notification
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.offline.Download
import androidx.media3.exoplayer.offline.DownloadManager
import androidx.media3.exoplayer.offline.DownloadNotificationHelper
import androidx.media3.exoplayer.scheduler.Scheduler

private const val DOWNLOAD_CHANNEL = "downloads"
private const val DOWNLOAD_NOTIFICATION = 2

/**
 * Foreground while any download is in progress, so leaving the app does not stop them.
 * After process restart, unfinished saves and pending removals are kept stopped ([RetainedDownloadIndex]);
 * new saves use fresh entries instead of resuming unverified retained bytes.
 */
@androidx.annotation.OptIn(UnstableApi::class)
class MuonDownloadService : InitializedDownloadService(DOWNLOAD_NOTIFICATION) {
    private val notifications by lazy { DownloadNotificationHelper(this, DOWNLOAD_CHANNEL) }

    override fun getDownloadManager(): DownloadManager = OfflineStore.get(this).phone.manager

    override fun getScheduler(): Scheduler? = null

    override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification =
        notifications.buildProgressNotification(this, R.drawable.ic_notification, null, null, downloads, notMetRequirements)
}

private const val CARD_NOTIFICATION = 3

/** [MuonDownloadService] for the card's own manager; falls back to the phone's when started with no card. */
@androidx.annotation.OptIn(UnstableApi::class)
class MuonCardDownloadService : InitializedDownloadService(CARD_NOTIFICATION) {
    private val notifications by lazy { DownloadNotificationHelper(this, DOWNLOAD_CHANNEL) }

    override fun getDownloadManager(): DownloadManager =
        OfflineStore.get(this).let { (it.card ?: it.phone).manager }

    override fun getScheduler(): Scheduler? = null

    override fun getForegroundNotification(downloads: MutableList<Download>, notMetRequirements: Int): Notification =
        notifications.buildProgressNotification(this, R.drawable.ic_notification, null, null, downloads, notMetRequirements)
}
