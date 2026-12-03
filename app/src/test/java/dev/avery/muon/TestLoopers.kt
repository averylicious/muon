package dev.avery.muon

import android.os.Looper
import androidx.media3.exoplayer.offline.DownloadManager
import org.robolectric.Shadows.shadowOf
import java.util.concurrent.TimeUnit

/** Pumps the main looper until [manager] has loaded its index and processed every command; fails after 10 s. */
internal fun awaitSettled(manager: DownloadManager) {
    val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(10)
    while (true) {
        shadowOf(Looper.getMainLooper()).idle()
        if (manager.isInitialized && manager.isIdle) return
        check(System.nanoTime() < deadline) { "The manager did not settle" }
        Thread.sleep(5) // Yields to Media3's real internal handler thread; not a timing assertion.
    }
}
