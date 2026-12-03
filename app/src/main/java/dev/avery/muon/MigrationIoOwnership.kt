package dev.avery.muon

import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.nio.file.DirectoryStream
import java.nio.file.Files
import java.nio.file.Path

/** One synchronous move-copy attempt's file handles.
 * A factory must clean up its own failed creation. An unknown close keeps the actual handle and stops
 * further opens ([PartitionOwnershipUncertain]); the owner must keep this tracker and its native cache.
 */
internal class MigrationIoOwnership(private val outputs:MoveFileOutputs=MoveFileOutputs.Real,
    private val inputs:(File)->RandomAccessFile={RandomAccessFile(it,"r")},
    private val directories:(Path)->DirectoryStream<Path> = {Files.newDirectoryStream(it)},
    private val closeHandle:(Closeable)->Unit={it.close()}) {
    private val handles=arrayOfNulls<Closeable>(3)
    private val uncertain=BooleanArray(3)
    private val closing=BooleanArray(3)
    private var opening=false
    val quiescent:Boolean get()=!opening && handles.all { it==null } && !uncertain.any { it } && !closing.any { it }
    private fun <T:Closeable> open(create:()->T):T {
        if(opening || closing.any { it } || uncertain.any { it }) throw IOException("Migration file ownership is busy or uncertain")
        val slot=handles.indexOfFirst { it==null }
        if(slot<0) throw IOException("Migration file ownership budget is full")
        opening=true
        try { return create().also { handles[slot]=it } } finally { opening=false }
    }
    fun directory(path:Path):DirectoryStream<Path> {
        val raw=open { directories(path) }
        return object:DirectoryStream<Path> {
            override fun iterator()=raw.iterator()
            override fun close()=this@MigrationIoOwnership.close(raw)
        }
    }
    fun input(file:File):RandomAccessFile=open { inputs(file) }
    fun output(file:File):MoveFileOutput {
        val raw=open { outputs.open(file) }
        return object:MoveFileOutput {
            override fun write(buffer:ByteArray,offset:Int,length:Int)=raw.write(buffer,offset,length)
            override fun flush()=raw.flush()
            override fun sync()=raw.sync()
            override fun close()=this@MigrationIoOwnership.close(raw)
        }
    }
    fun close(handle:Closeable) {
        val slot=handles.indexOfFirst { it===handle }
        if(slot<0) return // Already proved closed.
        if(uncertain[slot] || closing[slot]) {
            uncertain[slot]=true
            throw MigrationIoUncertain(this,null)
        }
        closing[slot]=true
        try {
            closeHandle(handle)
            // A callback may suppress a refused reentrant close. That cannot erase uncertainty.
            if(uncertain[slot]) throw MigrationIoUncertain(this,null)
            handles[slot]=null
        } catch(failure:Throwable) {
            uncertain[slot]=true
            throw MigrationIoUncertain(this,failure)
        } finally { closing[slot]=false }
    }
}

/** Keeps the exact unknown handles reachable; not cleanup proof. The borrowed source owner must also
 * keep its native lifetime and barrier. */
internal class MigrationIoUncertain(val ownership:MigrationIoOwnership,cause:Throwable?):
    IOException("Migration file close remains uncertain; ownership retained",cause)
