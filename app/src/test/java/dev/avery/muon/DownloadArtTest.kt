package dev.avery.muon

import java.io.File
import java.io.IOException
import java.nio.file.Files
import java.security.MessageDigest
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.Source
import okio.Timeout
import okio.buffer
import org.junit.Assert.*
import org.junit.Test

/** Covers a new save owns: named by its own request ID, never by a track number. */
class DownloadArtTest {
    private val url = "http://127.0.0.1:1/fixture-no-network"

    private fun entryFile(dir: File, id: String, salt: String = SAVED_ENTRY_SALT): File =
        File(dir, savedEntryName(salt, id))

    private fun client(code: Int = 200, onRequest: () -> Unit = {}, source: () -> BufferedSource) =
        OkHttpClient.Builder()
            .addInterceptor { chain ->
                onRequest()
                val bodySource = source()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(code)
                    .message(if (code == 200) "OK" else "Error")
                    .body(object : ResponseBody() {
                        override fun contentType(): MediaType? = null
                        override fun contentLength(): Long = -1L
                        override fun source(): BufferedSource = bodySource
                    })
                    .build()
            }
            .build()

    @Test fun anEntrysCoverIsFoundOnlyByItsOwnIdAndRemovedWithIt() {
        val dir = Files.createTempDirectory("art").toFile()
        try {
            val art = DownloadArt(dir)
            val entry = "saved/2f1c3a8e-0f4e-4b8e-9b0e-6c1d2e3f4a5b"
            val other = "saved/7d9e0a1b-2c3d-4e5f-8a6b-7c8d9e0f1a2b"
            assertFalse(art.hasEntry(entry))
            entryFile(dir, entry).writeBytes(byteArrayOf(1, 2, 3))
            assertTrue(art.hasEntry(entry))
            assertArrayEquals(byteArrayOf(1, 2, 3), art.forEntry(entry))
            assertNull("Another entry does not adopt it", art.forEntry(other))
            art.removeEntry(other)
            assertTrue("Removing another entry leaves it", art.hasEntry(entry))
            art.removeEntry(entry)
            assertFalse(art.hasEntry(entry))
        } finally { dir.deleteRecursively() }
    }

    @Test fun anOlderPerTrackCoverIsNeitherShownNorDeleted() {
        val dir = Files.createTempDirectory("art").toFile()
        try {
            val art = DownloadArt(dir)
            val live = "http://192.168.1.10:7814/42"
            val legacy = File(
                dir,
                MessageDigest.getInstance("SHA-256").digest(live.toByteArray())
                    .joinToString("") { "%02x".format(it) },
            ).apply { writeBytes(byteArrayOf(7, 7)) }
            assertFalse(art.hasEntry(live))
            assertNull(art.forEntry(live))
            art.removeEntry(live)
            assertArrayEquals(byteArrayOf(7, 7), legacy.readBytes())
        } finally { dir.deleteRecursively() }
    }

    @Test fun fetchEntryPublishesReadableCoverLeavesNoTemporaryAndSkipsSecondFetch() {
        val dir = Files.createTempDirectory("cover-fetch").toFile()
        var requests = 0
        val art = DownloadArt(dir, client(onRequest = { requests++ }) {
            Buffer().write(byteArrayOf(4, 3, 2))
        })
        try {
            art.fetchEntry("active", url)
            art.fetchEntry("active", url)
            assertEquals(1, requests)
            assertArrayEquals(byteArrayOf(4, 3, 2), art.forEntry("active"))
            assertEquals(listOf(entryFile(dir, "active").name), dir.listFiles()!!.map { it.name })
        } finally { dir.deleteRecursively() }
    }

    @Test fun fetchEntrySavesNothingForEmptyFailedOverLimitOrTruncatedResponses() {
        val dir = Files.createTempDirectory("cover-reject").toFile()
        try {
            DownloadArt(dir, client(code = 500) { Buffer().write(byteArrayOf(1, 2, 3)) }).fetchEntry("http500", url)
            DownloadArt(dir, client { Buffer() }).fetchEntry("empty", url)
            DownloadArt(dir, client { Buffer().write(ByteArray(SAVED_COVER_BYTES.toInt() + 1)) })
                .fetchEntry("over", url)
            val brokenStream = object : Source {
                private var sent = false
                override fun read(sink: Buffer, byteCount: Long): Long {
                    if (!sent) {
                        sent = true
                        sink.write(byteArrayOf(1, 2))
                        return 2L
                    }
                    throw IOException("Interrupted stream")
                }
                override fun timeout(): Timeout = Timeout.NONE
                override fun close() {}
            }
            DownloadArt(dir, client { brokenStream.buffer() }).fetchEntry("broken", url)

            val art = DownloadArt(dir)
            for (id in listOf("http500", "empty", "over", "broken")) {
                assertFalse(id, art.hasEntry(id))
                assertNull(id, art.forEntry(id))
            }
            assertTrue(dir.listFiles().orEmpty().isEmpty())
        } finally { dir.deleteRecursively() }
    }

    @Test fun failedRenameCleansTemporaryFileAndShowsNothing() {
        val dir = Files.createTempDirectory("cover-rename-fail").toFile()
        val target = entryFile(dir, "active").apply { assertTrue(mkdir()) }
        val child = File(target, "keep").apply { writeBytes(byteArrayOf(8)) }
        val art = DownloadArt(dir, client { Buffer().write(byteArrayOf(1, 2, 3)) })
        try {
            art.fetchEntry("active", url)
            assertFalse(art.hasEntry("active"))
            assertNull(art.forEntry("active"))
            assertArrayEquals(byteArrayOf(8), child.readBytes())
            assertEquals(listOf(target.name), dir.listFiles()!!.map { it.name })
        } finally { dir.deleteRecursively() }
    }

    @Test fun keepEntrySavesOnceAndIgnoresEmptyOrOverLimitBytes() {
        val dir = Files.createTempDirectory("cover-keep").toFile()
        val art = DownloadArt(dir)
        try {
            art.keepEntry("empty", ByteArray(0))
            art.keepEntry("over", ByteArray(SAVED_COVER_BYTES.toInt() + 1))
            assertFalse(art.hasEntry("empty"))
            assertFalse(art.hasEntry("over"))
            art.keepEntry("kept", byteArrayOf(5, 6))
            art.keepEntry("kept", byteArrayOf(9, 9, 9))
            assertArrayEquals(byteArrayOf(5, 6), art.forEntry("kept"))
            assertEquals(listOf(entryFile(dir, "kept").name), dir.listFiles()!!.map { it.name })
        } finally { dir.deleteRecursively() }
    }

    @Test fun forEntryReturnsNullForEmptyOrOverLimitFile() {
        val dir = Files.createTempDirectory("cover-read-bounds").toFile()
        val art = DownloadArt(dir)
        try {
            entryFile(dir, "empty").writeBytes(ByteArray(0))
            entryFile(dir, "over").writeBytes(ByteArray(SAVED_COVER_BYTES.toInt() + 1))
            assertNull(art.forEntry("empty"))
            assertNull(art.forEntry("over"))
        } finally { dir.deleteRecursively() }
    }

    @Test fun sweepDeletesLeftoverEntryAndPartFilesAndKeepsOlderPerTrackCovers() {
        val dir = Files.createTempDirectory("cover-sweep").toFile()
        val art = DownloadArt(dir)
        try {
            art.keepEntry("kept", byteArrayOf(1, 2, 3))
            art.keepEntry("orphan", byteArrayOf(4, 5))
            val leftoverPart = File(dir, entryFile(dir, "kept").name + ".fetch-123.part")
                .apply { writeBytes(byteArrayOf(9)) }
            val legacy = File(dir, "0123456789abcdef0123456789abcdef0123456789abcdef0123456789abcdef")
                .apply { writeBytes(byteArrayOf(7, 7)) }

            val sizes = art.sweep(listOf("kept"))
            assertEquals(mapOf("kept" to 3L), sizes)
            assertTrue(art.hasEntry("kept"))
            assertFalse(art.hasEntry("orphan"))
            assertFalse(leftoverPart.exists())
            assertArrayEquals(byteArrayOf(7, 7), legacy.readBytes())
        } finally { dir.deleteRecursively() }
    }

    @Test fun savedEntryNameMatchesPinnedHexFormat() {
        assertEquals(
            "entry-ee9f20cbce36f482ec39913196a798e055884efb5145feca09130d2a75d45383",
            savedEntryName(SAVED_ENTRY_SALT, "saved/2f1c3a8e-0f4e-4b8e-9b0e-6c1d2e3f4a5b"),
        )
        assertEquals(
            "entry-5f2e67271baa120cf420cf7dfd8d348c2377c7f03eec8f0aaba4203dffb8faf7",
            savedEntryName(PLAYED_ENTRY_SALT, "played:saved/2f1c3a8e-0f4e-4b8e-9b0e-6c1d2e3f4a5b"),
        )
    }

    @Test fun aSavedCoverAddressNamesOnlyItsEntry() {
        val entry = "saved/2f1c3a8e-0f4e-4b8e-9b0e-6c1d2e3f4a5b"
        assertEquals(entry, savedArtRequest(savedArtUrl(entry)))
        assertNull(savedArtRequest("http://192.168.1.10:7814/api1/pic/medium/42"))
        assertNull(savedArtRequest("$SAVED_ART_SCHEME:not base64!"))
        assertNull(savedArtRequest(savedArtUrl(entry) + "="))
    }
}
