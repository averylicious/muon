package dev.avery.muon

import java.io.File
import java.io.FileOutputStream
import java.io.FilterOutputStream
import java.io.IOException
import java.nio.file.Files
import java.util.ArrayDeque
import java.util.concurrent.Executor
import java.util.concurrent.atomic.AtomicInteger
import okhttp3.MediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.*
import org.junit.Test

/** Real OkHttp response/source and actual disposable output files; not a phone/network test. */
class SavedCoverLifetimeTest {
    private class Worker:Executor {
        val tasks=ArrayDeque<Runnable>()
        override fun execute(command:Runnable) { tasks.add(command) }
        fun drain()=tasks.removeFirst().run()
    }
    private fun client(source:BufferedSource)=OkHttpClient.Builder().addInterceptor { chain ->
        Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
            .body(object:ResponseBody() {
                override fun contentType():MediaType?=null
                override fun contentLength()=-1L
                override fun source()=source
            }).build()
    }.build()
    private fun source(bytes:ByteArray,closes:AtomicInteger,fail:Boolean=false)=
        object:ForwardingSource(Buffer().write(bytes)) {
            override fun close() { closes.incrementAndGet(); if(fail) throw IOException("Controlled unknown source close"); super.close() }
        }.buffer()
    private val url="http://127.0.0.1:1/fixture-no-network"
    private fun entry(dir:File,id:String)=File(dir,"entry-"+java.security.MessageDigest.getInstance("SHA-256")
        .digest("muon-saved-entry\u0000$id".toByteArray()).joinToString("") { "%02x".format(it) })

    @Test fun cancellationDuringPublicationCleansUpAfterBothCloses() {
        val dir=Files.createTempDirectory("cover-known").toFile()
        val worker=Worker(); val closes=AtomicInteger(); var outputs=0
        lateinit var work:DownloadArtworkWork
        val art=DownloadArt(dir,client(source(byteArrayOf(1,2,3),closes)),{ file ->
            object:FilterOutputStream(FileOutputStream(file)) {
                override fun close() {
                    outputs++
                    work.remove("active")
                    super.close()
                }
            }
        })
        work=DownloadArtworkWork(worker,art::fetchEntry,art::removeEntry,maxJobs=1)
        try {
            assertTrue(work.fetch("active",url)); worker.drain()
            assertEquals(1,closes.get()); assertEquals(1,outputs)
            assertFalse(art.hasEntry("active")); assertFalse(work.isUncertain)
        } finally { dir.deleteRecursively() }
    }
    @Test fun aCoverDirectoryLinkedDuringTheResponseIsRefusedBeforeCreatingOutput() {
        val root=Files.createTempDirectory("cover-path-change").toFile()
        val dir=File(root,"art").apply {mkdirs()};val parked=File(root,"parked")
        val outside=File(root,"outside").apply {mkdirs()}
        val closes=AtomicInteger();var outputs=0;var requests=0
        val responseSource=source(byteArrayOf(1,2,3),closes)
        val calls=OkHttpClient.Builder().addInterceptor { chain ->
            requests++
            Files.move(dir.toPath(),parked.toPath())
            Files.createSymbolicLink(dir.toPath(),outside.toPath())
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                .body(object:ResponseBody() {
                    override fun contentType():MediaType?=null
                    override fun contentLength()=-1L
                    override fun source()=responseSource
                }).build()
        }.build()
        val art=DownloadArt(dir,calls,outputs={outputs++;FileOutputStream(it)})
        try {
            art.fetchEntry("active",url)
            assertEquals(1,requests);assertEquals(1,closes.get());assertEquals(0,outputs)
            assertTrue(outside.listFiles()!!.isEmpty());assertTrue(parked.listFiles()!!.isEmpty())
            assertTrue(Files.isSymbolicLink(dir.toPath()));assertFalse(art.hasEntry("active"))
            assertNull(art.forEntry("active"))
        } finally {
            Files.walk(root.toPath()).use { paths -> paths.sorted(java.util.Comparator.reverseOrder()).forEach(Files::delete) }
        }
    }

    @Test fun healthyActualCoverPublishesOnlyAfterKnownClosesAndRemainsReadable() {
        val dir=Files.createTempDirectory("cover-published").toFile()
        val worker=Worker(); val closes=AtomicInteger()
        val art=DownloadArt(dir,client(source(byteArrayOf(4,3,2),closes)))
        val work=DownloadArtworkWork(worker,art::fetchEntry,art::removeEntry)
        try {
            assertTrue(work.fetch("active",url)); worker.drain()
            assertEquals(1,closes.get()); assertArrayEquals(byteArrayOf(4,3,2),art.forEntry("active"))
            assertEquals(listOf(entry(dir,"active").name),dir.listFiles()!!.map {it.name})
            assertFalse(work.isUncertain)
        } finally { dir.deleteRecursively() }
    }
    @Test fun knownClosedPartialWriteIsCleanedWithoutTouchingOldFilesAndCanRetry() {
        val dir=Files.createTempDirectory("cover-partial-known").toFile()
        val worker=Worker(); val closes=AtomicInteger(); var outputCloses=0; var partial:File?=null
        val other=entry(dir,"other").apply {writeBytes(byteArrayOf(9))}
        val older=File(dir,entry(dir,"active").name+".part").apply {writeBytes(byteArrayOf(7))}
        val art=DownloadArt(dir,client(source(byteArrayOf(1,2,3),closes)),outputs={ file ->
            partial=file
            object:FilterOutputStream(FileOutputStream(file)) {
                override fun write(bytes:ByteArray,offset:Int,length:Int) {
                    out.write(bytes,offset,1); throw IOException("Controlled partial write")
                }
                override fun close() {outputCloses++; super.close()}
            }
        })
        val work=DownloadArtworkWork(worker,art::fetchEntry,art::removeEntry)
        try {
            assertTrue(work.fetch("active",url)); worker.drain()
            assertEquals(1,closes.get()); assertEquals(1,outputCloses)
            assertFalse(requireNotNull(partial).exists()); assertFalse(art.hasEntry("active"))
            assertArrayEquals(byteArrayOf(9),other.readBytes()); assertArrayEquals(byteArrayOf(7),older.readBytes())
            assertFalse(work.isUncertain)
            val retry=DownloadArt(dir,client(source(byteArrayOf(4,5,6),closes)))
            val retryWork=DownloadArtworkWork(worker,retry::fetchEntry,retry::removeEntry)
            assertTrue(retryWork.fetch("active",url)); worker.drain()
            assertArrayEquals(byteArrayOf(4,5,6),retry.forEntry("active")); assertEquals(2,closes.get())
            assertEquals(setOf(other.name,older.name,entry(dir,"active").name),dir.listFiles()!!.map {it.name}.toSet())
            assertFalse(retryWork.isUncertain)
        } finally {dir.deleteRecursively()}
    }
    @Test fun failedPublicationCleansOnlyItsClosedTemporaryAndPreservesUnexpectedTarget() {
        val dir=Files.createTempDirectory("cover-rename-known").toFile(); val closes=AtomicInteger()
        val target=entry(dir,"active").apply {assertTrue(mkdir())}
        val child=File(target,"keep").apply {writeBytes(byteArrayOf(8))}
        val art=DownloadArt(dir,client(source(byteArrayOf(1,2,3),closes)))
        try {
            art.fetchEntry("active",url)
            assertEquals(1,closes.get()); assertFalse(art.hasEntry("active"))
            assertArrayEquals(byteArrayOf(8),child.readBytes())
            assertEquals(listOf(target.name),dir.listFiles()!!.map {it.name})
        } finally {dir.deleteRecursively()}
    }
    @Test fun overCapActualResponseClosesWithoutCreatingOutput() {
        val dir=Files.createTempDirectory("cover-over-cap").toFile()
        val worker=Worker(); val closes=AtomicInteger(); var outputs=0
        val art=DownloadArt(dir,client(source(ByteArray(4*1024*1024+1),closes)),{ outputs++; FileOutputStream(it) })
        val work=DownloadArtworkWork(worker,art::fetchEntry,art::removeEntry)
        try {
            assertTrue(work.fetch("active",url)); worker.drain()
            assertEquals(1,closes.get()); assertEquals(0,outputs); assertFalse(art.hasEntry("active"))
            assertFalse(work.isUncertain)
        } finally { dir.deleteRecursively() }
    }
    @Test fun quietResponseCloseIsNotEvidenceAndActualUnknownSourceStopsCleanupAndRetry() {
        val dir=Files.createTempDirectory("cover-source-unknown").toFile()
        val oldCloses=AtomicInteger()
        client(source(byteArrayOf(1),oldCloses,true)).newCall(okhttp3.Request.Builder().url(url).build()).execute().close()
        assertEquals(1,oldCloses.get()) // Pinned ResponseBody hides this checked close exception.
        val closes=AtomicInteger(); val worker=Worker(); var partial:File?=null
        val art=DownloadArt(dir,client(source(byteArrayOf(1,2,3),closes,true)),outputs={ file ->
            partial=file; FileOutputStream(file)
        })
        val work=DownloadArtworkWork(worker,art::fetchEntry,art::removeEntry)
        val other=entry(dir,"other").apply { writeBytes(byteArrayOf(9)) }
        try {
            assertTrue(work.fetch("active",url)); work.remove("other"); worker.drain()
            assertTrue(work.isUncertain)
            assertEquals(1,closes.get()); assertFalse(art.hasEntry("active"))
            assertArrayEquals(byteArrayOf(1,2,3),requireNotNull(partial).readBytes())
            assertArrayEquals(byteArrayOf(9),other.readBytes())
            work.remove("other"); assertFalse(work.fetch("retry",url)); assertTrue(worker.tasks.isEmpty())
            assertEquals(1,closes.get())
        } finally { dir.deleteRecursively() }
    }
    @Test fun unknownActualOutputKeepsExactHandleAndDoesNotRetryCloseOrPublish() {
        val dir=Files.createTempDirectory("cover-file-unknown").toFile(); val closes=AtomicInteger()
        var raw:FileOutputStream?=null; var wrapper:FilterOutputStream?=null; var attempts=0; var partial:File?=null
        val art=DownloadArt(dir,client(source(byteArrayOf(3,4,5),closes)),{ file ->
            partial=file; raw=FileOutputStream(file)
            object:FilterOutputStream(raw!!) {
                override fun close() { attempts++; throw IOException("Controlled unknown real output close") }
            }.also { wrapper=it }
        })
        try {
            val failure=assertThrows(SavedCoverCloseUncertain::class.java) { art.fetchEntry("active",url) }
            assertSame(wrapper,failure.owner.output); assertSame(partial,failure.owner.disposition)
            assertEquals(1,attempts); assertEquals(1,closes.get())
            assertThrows(SavedCoverCloseUncertain::class.java) { failure.owner.finish() }
            assertEquals(1,attempts); assertEquals(1,closes.get()); assertFalse(art.hasEntry("active"))
            assertArrayEquals(byteArrayOf(3,4,5),requireNotNull(partial).readBytes())
        } finally { raw?.close(); dir.deleteRecursively() } // Fixture-only actual descriptor cleanup.
    }
    @Test fun unconfirmedExecutorAcceptanceCannotRunLaterOrRetryDeletion() {
        val tasks=ArrayDeque<Runnable>(); var mutations=0
        val executor=Executor { command -> tasks.add(command); throw IllegalStateException("Accepted, result unknown") }
        val work=DownloadArtworkWork(executor,{_,_->mutations++},{mutations++})
        assertFalse(work.fetch("active",url)); assertTrue(work.isUncertain)
        work.remove("active"); assertFalse(work.fetch("retry",url))
        tasks.removeFirst().run(); assertEquals(0,mutations)
    }
    @Test fun actualDisplayReaderClosesItsRealFileDescriptor() {
        val dir=Files.createTempDirectory("cover-display-known").toFile()
        var closes=0
        val art=DownloadArt(dir,inputs={ file ->
            object:java.io.FilterInputStream(java.io.FileInputStream(file)) {
                override fun close() { closes++; super.close() }
            }
        })
        try {
            entry(dir,"active").writeBytes(byteArrayOf(6,7,8))
            assertArrayEquals(byteArrayOf(6,7,8),art.forEntry("active"))
            assertEquals(1,closes)
        } finally { dir.deleteRecursively() }
    }
    @Test fun unknownActualDisplayCloseRetainsDescriptorAndRefusesRemovalWithoutRetry() {
        val dir=Files.createTempDirectory("cover-display-unknown").toFile()
        var raw:java.io.FileInputStream?=null; var attempts=0
        val art=DownloadArt(dir,inputs={ file ->
            raw=java.io.FileInputStream(file)
            object:java.io.FilterInputStream(raw!!) {
                override fun close() { attempts++; throw IOException("Controlled actual display close unknown") }
            }
        })
        val file=entry(dir,"active").apply { writeBytes(byteArrayOf(2,3,4)) }
        try {
            assertNull(art.forEntry("active")); assertEquals(1,attempts)
            assertNull(art.forEntry("active")); assertEquals(1,attempts)
            assertThrows(IOException::class.java) { art.removeEntry("active") }
            assertArrayEquals(byteArrayOf(2,3,4),file.readBytes())
        } finally { raw?.close(); dir.deleteRecursively() } // Only the disposable fixture closes raw FD.
    }
    @Test fun fileSizeCheckCannotAdmitAnUnboundedGrowingDisplaySource() {
        val dir=Files.createTempDirectory("cover-display-cap").toFile()
        var read=0L; var closes=0
        val art=DownloadArt(dir,inputs={
            object:java.io.InputStream() {
                override fun read()=1
                override fun read(bytes:ByteArray,offset:Int,length:Int):Int { read+=length; bytes.fill(1,offset,offset+length); return length }
                override fun close() { closes++ }
            }
        })
        try {
            entry(dir,"active").writeBytes(byteArrayOf(1))
            assertNull(art.forEntry("active")); assertTrue(read<=4L*1024*1024+8192)
            assertEquals(1,closes)
        } finally { dir.deleteRecursively() }
    }
    @Test fun closeReentryCannotEraseTheExactOutputEvenIfCallbackSuppressesFailure() {
        val owner=SavedCoverIo(); var attempts=0
        val output=object:java.io.OutputStream() {
            override fun write(value:Int) { }
            override fun close() { attempts++; runCatching { owner.finish() } }
        }
        owner.output=output
        val failure=assertThrows(SavedCoverCloseUncertain::class.java) { owner.finish() }
        assertSame(owner,failure.owner); assertSame(output,owner.output)
        assertThrows(SavedCoverCloseUncertain::class.java) { owner.finish() }; assertEquals(1,attempts)
    }
}
