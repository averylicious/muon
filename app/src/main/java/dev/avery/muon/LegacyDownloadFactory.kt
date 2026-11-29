@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
package dev.avery.muon

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.Util
import androidx.media3.datasource.DataSink
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.FileDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSink
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.exoplayer.offline.DownloadRequest
import androidx.media3.exoplayer.offline.Downloader
import androidx.media3.exoplayer.offline.DownloaderFactory
import androidx.media3.exoplayer.offline.ProgressiveDownloader
import java.io.IOException
import java.util.concurrent.CancellationException

/** Actual legacy DownloadManager task lifetime, not command submission or a completion callback.
 * Native CacheWriter quietly closes on some error paths; observe all three real participants and
 * retain the exact task/tracker/permit if any close or component construction is uncertain. This
 * exclusion prepares migration; it does not authorize destructive commands before manager admission.
 */
internal class LegacyDownloadFactory(private val cache:Cache,private val upstream:DataSource.Factory,
    private val barrier:SavedStorageBarrier,private val onUncertain:()->Unit={},private val files:DataSource.Factory=FileDataSource.Factory(),
    private val sinks:DataSink.Factory=CacheDataSink.Factory().setCache(cache)):DownloaderFactory {
    override fun createDownloader(request:DownloadRequest):Downloader {
        val key=request.customCacheKey ?: request.uri.toString()
        if(key.length.toLong()*2>MIGRATION_KEY_BYTES || request.uri.toString().length.toLong()*2>MIGRATION_KEY_BYTES ||
            (request.mimeType?.length ?: 0).toLong()*2>MIGRATION_KEY_BYTES)
            throw IOException("Saved download identity exceeds its budget")
        if(Util.inferContentTypeForUriAndMimeType(request.uri,request.mimeType)!=C.CONTENT_TYPE_OTHER)
            throw IOException("Saved downloads support progressive audio only")
        val range=request.byteRange
        // No request.data/stream-key list retention. Normal app requests are progressive full audio;
        // native byte-range requests retain their existing offset/length behavior.
        return Task(request.uri,key,range?.offset ?: 0,range?.length ?: C.LENGTH_UNSET.toLong())
    }
    private class Broken(val task:Any,val native:Downloader?,val tracker:ClosureTracker,val failure:Throwable?)
    private inner class Task(private val uri:android.net.Uri,private val key:String,
        private val position:Long,private val length:Long):Downloader {
        private val lock=Any()
        private var running=false
        private var uncertain=false
        private var cancelled=false
        private var started=false
        private var native:Downloader?=null
        override fun cancel() {
            val task=synchronized(lock) { cancelled=true; if(started) native else null }
            task?.cancel()
        }
        override fun download(progress:Downloader.ProgressListener?)=operate { tracker ->
            synchronized(lock) { if(cancelled) throw CancellationException("Saved download cancelled") }
            val factory=CacheDataSource.Factory().setCache(cache)
                .setUpstreamDataSourceFactory { tracker.source(upstream) }
                .setCacheReadDataSourceFactory { tracker.source(files) }
                .setCacheWriteDataSinkFactory { tracker.sink(sinks) }
            // Direct executor: Media3's existing manager task thread owns all actual I/O. No separate
            // submitted runnable can outlive this wrapper or require ambiguous executor admission.
            val downloader=ProgressiveDownloader(MediaItem.Builder().setUri(uri).setCustomCacheKey(key).build(),factory,position,length)
            synchronized(lock) { native=downloader; if(cancelled) throw CancellationException("Saved download cancelled") }
            downloader.download { content,bytes,percent ->
                val stop=synchronized(lock) { started=true; cancelled }
                // Pinned native finally assumes a worker exists; cancel only after first progress.
                if(stop) downloader.cancel() else progress?.onProgress(content,bytes,percent)
            }
            synchronized(lock) { if(cancelled) throw CancellationException("Saved download cancelled") }
        }
        override fun remove()=operate(opaqueMutation=true) { cache.removeResource(key) }
        private fun operate(opaqueMutation:Boolean=false,work:(ClosureTracker)->Unit) {
            synchronized(lock) {
                if(running || uncertain) throw IOException("Saved download is busy or uncertain")
                running=true; started=false
            }
            var lease:SavedStorageBarrier.Lease?=null
            val tracker=ClosureTracker { lease?.check() }
            var failure:Throwable?=null
            var entered=false
            var returned=false
            try {
                lease=barrier.shared(); lease.check()
                entered=true
                work(tracker); returned=true; lease.check()
            } catch(caught:Throwable) { failure=caught }
            finally {
                try {
                    if(!tracker.clean() || (opaqueMutation && entered && !returned)) {
                        // A removal has no source/sink tracker to expose its native partial result.
                        // A throwing opaque mutation must not masquerade as known quiescence.
                        val broken=Broken(this,native,tracker,failure)
                        synchronized(lock) { uncertain=true }
                        lease?.quarantine(broken)
                        try { onUncertain() } catch(callback:Throwable) {
                            if(failure==null) failure=callback else failure!!.addSuppressed(callback)
                        }
                        val unknown=IOException("Saved download component construction, close or mutation is uncertain")
                        if(failure==null) failure=unknown else failure!!.addSuppressed(unknown)
                    } else lease?.close()
                } finally { synchronized(lock) { running=false; started=false; native=null } }
            }
            failure?.let { throw it }
        }
    }
}

/** Exactly three components per native progressive downloader: upstream, file reader and cache sink.
 * Clean close after failed open is required too. A close failure is latched; a later retry cannot
 * turn it into evidence of closure. Controls never accumulate per hole/read/retry. */
internal class ClosureTracker(private val checkpoint:()->Unit={}) {
    private class Control { var active=false; var uncertain=false; var closing=false; var owner:Any?=null }
    private val controls=arrayOfNulls<Control>(3)
    @Synchronized private fun register():Control {
        val slot=controls.indexOfFirst { it==null }
        if(slot<0) throw IOException("Saved download source/sink component budget is full")
        return Control().also { controls[slot]=it }
    }
    @Synchronized fun clean()=controls.all { it==null || (!it.active && !it.uncertain && !it.closing) }
    @Synchronized private fun opening(c:Control) {
        if(c.active || c.uncertain || c.closing) throw IOException("Saved download component is already open or uncertain")
        c.active=true
    }
    @Synchronized private fun live(c:Control) {
        if(!c.active || c.uncertain || c.closing) throw IOException("Saved download component is not open")
    }
    private fun close(c:Control,action:()->Unit) {
        synchronized(this) {
            if(c.uncertain || c.closing) { c.uncertain=true; throw IOException("Native component close remains uncertain") }
            if(!c.active) return
            c.closing=true
        }
        try {
            action()
            synchronized(this) {
                c.closing=false
                if(c.uncertain) throw IOException("Native component close was reentered")
                c.active=false
            }
        }
        catch(failure:Throwable) { synchronized(this) { c.uncertain=true; c.closing=false }; throw failure }
    }
    private fun <T:Any> create(c:Control,factory:Any,make:()->T):T {
        synchronized(this) { c.owner=factory; c.active=true }
        return try { make().also { made -> synchronized(this) { c.owner=made; c.active=false } } }
        catch(failure:Throwable) { synchronized(this) { c.uncertain=true }; throw failure }
    }
    fun source(factory:DataSource.Factory):DataSource {
        val c=register(); val source=create(c,factory) { factory.createDataSource() }
        return object:DataSource {
            override fun addTransferListener(listener:TransferListener)=source.addTransferListener(listener)
            override fun open(spec:DataSpec):Long { checkpoint(); opening(c); return source.open(spec).also { checkpoint() } }
            override fun read(buffer:ByteArray,offset:Int,length:Int):Int { checkpoint(); live(c); return source.read(buffer,offset,length).also { checkpoint() } }
            override fun getUri()=source.uri
            override fun getResponseHeaders()=source.responseHeaders
            override fun close()=close(c) { source.close() }
        }
    }
    fun sink(factory:DataSink.Factory):DataSink {
        val c=register(); val sink=create(c,factory) { factory.createDataSink() }
        return object:DataSink {
            override fun open(spec:DataSpec) { checkpoint(); opening(c); sink.open(spec); checkpoint() }
            override fun write(buffer:ByteArray,offset:Int,length:Int) { checkpoint(); live(c); sink.write(buffer,offset,length); checkpoint() }
            override fun close()=close(c) { sink.close() }
        }
    }
}
