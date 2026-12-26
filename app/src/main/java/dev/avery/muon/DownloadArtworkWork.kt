package dev.avery.muon

import java.util.concurrent.Executor

/**
 * Queues optional cover or lyrics fetches and removals onto one worker in order. A removal cancels
 * a waiting or running fetch for the same ID so its file cannot be left behind.
 */
internal class DownloadArtworkWork(
    private val worker: Executor,
    private val fetchCover: (String, String) -> Unit,
    private val removeCover: (String) -> Unit,
) {
    private class Active(val id: String, val url: String?, var cancelled: Boolean = false)

    private val lock = Any()
    private val pending = LinkedHashMap<String, String?>()
    private var active: Active? = null
    private var scheduled = false

    fun fetch(id: String, url: String): Boolean = synchronized(lock) {
        active?.takeIf { it.id == id }?.let { return@synchronized !it.cancelled && it.url == url }
        if (id in pending) return@synchronized pending[id] == url
        pending[id] = url
        schedule()
        true
    }

    fun remove(id: String) = synchronized(lock) {
        active?.takeIf { it.id == id }?.let {
            it.cancelled = true
            return@synchronized
        }
        pending[id] = null
        schedule()
    }

    // Under lock: submits at most one drain task regardless of queue size.
    private fun schedule() {
        if (scheduled) return
        scheduled = true
        worker.execute(::drain)
    }

    private fun drain() {
        while (true) {
            val job = synchronized(lock) {
                val iterator = pending.entries.iterator()
                if (!iterator.hasNext()) {
                    scheduled = false
                    return
                }
                val next = iterator.next()
                iterator.remove()
                Active(next.key, next.value).also { active = it }
            }
            try { if (job.url == null) removeCover(job.id) else fetchCover(job.id, job.url) } catch (_: Exception) {}
            val cleanUp = synchronized(lock) {
                active = null
                job.url != null && job.cancelled
            }
            if (cleanUp) try { removeCover(job.id) } catch (_: Exception) {}
        }
    }
}
