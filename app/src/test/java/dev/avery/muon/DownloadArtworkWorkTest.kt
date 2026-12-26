package dev.avery.muon

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.util.ArrayDeque
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executor
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class DownloadArtworkWorkTest {
    private class Worker : Executor {
        val tasks = ArrayDeque<Runnable>()
        override fun execute(command: Runnable) { tasks.add(command) }
        fun drain() { tasks.removeFirst().run() }
    }

    @Test fun queuesThousandsOfCoversWithoutRefusingAnyAndSubmitsOneDrain() {
        val worker = Worker()
        val seen = ArrayList<String>(5_000)
        val work = DownloadArtworkWork(worker, { id, _ -> seen += id }, {})
        repeat(5_000) { assertTrue(work.fetch("id$it", "http://example.invalid/pic/$it")) }
        assertEquals(1, worker.tasks.size)
        worker.drain()
        assertEquals(5_000, seen.size)
        assertEquals("id0", seen.first())
        assertEquals("id4999", seen.last())
        assertTrue(worker.tasks.isEmpty())
    }

    @Test fun duplicateFetchDoesNotQueueTwiceOrChangeUrl() {
        val worker = Worker()
        val seen = ArrayList<String>()
        lateinit var work: DownloadArtworkWork
        work = DownloadArtworkWork(worker, { id, url ->
            seen += "$id:$url"
            assertTrue(work.fetch(id, url))
            assertFalse(work.fetch(id, "different"))
        }, {})
        assertTrue(work.fetch("active", "url"))
        assertTrue(work.fetch("active", "url"))
        assertFalse(work.fetch("active", "different"))
        worker.drain()
        assertEquals(listOf("active:url"), seen)
    }

    @Test fun removingWaitingFetchSkipsFetchAndRunsOneCleanup() {
        val worker = Worker()
        val events = ArrayList<String>()
        val work = DownloadArtworkWork(
            worker,
            { _, _ -> fail("Removed fetch must not run") },
            { events += "remove:$it" },
        )
        assertTrue(work.fetch("id", "url"))
        work.remove("id")
        work.remove("id")
        assertFalse(work.fetch("id", "url"))
        assertEquals(1, worker.tasks.size)
        worker.drain()
        assertEquals(listOf("remove:id"), events)
    }

    @Test fun removingActiveFetchDeletesWhatItPublished() {
        val worker = Worker()
        val files = HashSet<String>()
        val events = ArrayList<String>()
        lateinit var work: DownloadArtworkWork
        work = DownloadArtworkWork(worker, { id, _ ->
            work.remove(id)
            assertFalse(work.fetch(id, "url"))
            files += id
            events += "published"
        }, {
            files -= it
            events += "removed"
        })
        assertTrue(work.fetch("id", "url"))
        worker.drain()
        assertTrue(files.isEmpty())
        assertEquals(listOf("published", "removed"), events)
        assertTrue(worker.tasks.isEmpty())
    }

    @Test fun deletionDuringHeldPublicationRemovesTheRealEntryAndPreservesOtherCovers() {
        val dir = Files.createTempDirectory("held-saved-cover").toFile()
        val worker = Executors.newSingleThreadExecutor()
        val entered = CountDownLatch(1)
        val publish = CountDownLatch(1)
        val art = DownloadArt(dir)
        fun file(id: String) = File(dir, savedEntryName(SAVED_ENTRY_SALT, id))
        file("other").writeBytes(byteArrayOf(7, 8))
        val legacy = File(dir, "older-per-track-cover").apply { writeBytes(byteArrayOf(9)) }
        val work = DownloadArtworkWork(worker, { id, _ ->
            entered.countDown()
            check(publish.await(5, TimeUnit.SECONDS))
            file(id).writeBytes(byteArrayOf(1, 2, 3))
        }, art::removeEntry)
        try {
            assertTrue(work.fetch("active", "url"))
            assertTrue(entered.await(5, TimeUnit.SECONDS))
            work.remove("active")
            assertFalse(work.fetch("active", "url"))
            publish.countDown()
            worker.submit {}.get(5, TimeUnit.SECONDS)
            assertFalse(art.hasEntry("active"))
            assertArrayEquals(byteArrayOf(7, 8), art.forEntry("other"))
            assertArrayEquals(byteArrayOf(9), legacy.readBytes())
        } finally {
            publish.countDown()
            worker.shutdownNow()
            assertTrue(worker.awaitTermination(5, TimeUnit.SECONDS))
            dir.deleteRecursively()
        }
    }

    @Test fun executorRejectionDoesNotPoisonFutureFetchesOrRemovals() {
        val worker = Worker()
        var rejecting = true
        val fetched = ArrayList<String>()
        val removed = ArrayList<String>()
        val executor = Executor { if (rejecting) throw RejectedExecutionException() else worker.execute(it) }
        val work = DownloadArtworkWork(executor, { id, _ -> fetched += id }, { removed += it })
        assertFalse(work.fetch("first", "url"))
        work.remove("gone")
        rejecting = false
        assertTrue(work.fetch("retry", "url"))
        work.remove("later")
        worker.drain()
        assertEquals(listOf("retry"), fetched)
        assertEquals(listOf("later"), removed)
    }

    @Test fun fetchFailureDoesNotStrandQueuedCleanupOrFutureJobs() {
        val worker = Worker()
        val removed = ArrayList<String>()
        val work = DownloadArtworkWork(
            worker,
            { _, _ -> throw IOException("cover failed") },
            { removed += it },
        )
        assertTrue(work.fetch("bad", "url"))
        work.remove("other")
        worker.drain()
        assertEquals(listOf("other"), removed)
        assertTrue(work.fetch("retry", "url"))
        worker.drain()
        assertTrue(worker.tasks.isEmpty())
    }
}
