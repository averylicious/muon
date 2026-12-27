@file:androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)

package dev.avery.muon

import androidx.media3.common.C
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import java.io.IOException

// The encoder's padding is a few milliseconds; Tauon's listed length is rounded to one.
private const val WHOLE_SONG_MARGIN_MS = 1_000L

private const val OGG_PAGE_MAX_BYTES = 65_307
private const val OPUS_SAMPLES_PER_MS = 48

/**
 * Tauon converts a song while sending it, so it can't say how long the answer is, and a cut one (Tauon
 * closing, or a file it can't convert) ends like a whole one. This fails when the last Ogg page's time is
 * short of [listedMs], or when there is no audio at all.
 *
 * A retry that brings nothing new is believed: then Tauon lists the wrong length, and failing would make
 * the song impossible to save.
 */
internal class WholeSongSource(private val upstream: DataSource, private val listedMs: Long) : DataSource by upstream {
    private val tail = ByteArray(2 * OGG_PAGE_MAX_BYTES)
    private var held = 0
    private var wholeSong = false
    private var nothingNew = false

    /** Starts over and skips to the position itself, as Tauon ignores ranges, so [tail] has whole pages. */
    override fun open(dataSpec: DataSpec): Long {
        held = 0
        nothingNew = dataSpec.position > 0
        wholeSong = dataSpec.length == C.LENGTH_UNSET.toLong()
        if (!wholeSong) return upstream.open(dataSpec)
        val length = upstream.open(dataSpec.buildUpon().setPosition(0).build())
        val skipped = ByteArray(8 * 1024)
        var left = dataSpec.position
        while (left > 0) {
            val read = upstream.read(skipped, 0, minOf(left, skipped.size.toLong()).toInt())
            if (read == C.RESULT_END_OF_INPUT) throw cutOff()
            keep(skipped, 0, read)
            left -= read
        }
        return if (length == C.LENGTH_UNSET.toLong()) length else length - dataSpec.position
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        val read = upstream.read(buffer, offset, length)
        if (!wholeSong) return read
        if (read > 0) {
            nothingNew = false
            keep(buffer, offset, read)
        } else if (read == C.RESULT_END_OF_INPUT && !nothingNew) {
            val endMs = lastPageMs() ?: throw cutOff()
            if (endMs < listedMs - WHOLE_SONG_MARGIN_MS) throw cutOff()
        }
        return read
    }

    private fun cutOff() = IOException("Tauon stopped before the end of the song")

    private fun keep(bytes: ByteArray, offset: Int, count: Int) {
        val added = minOf(count, OGG_PAGE_MAX_BYTES)
        if (held + added > tail.size) {
            System.arraycopy(tail, held - OGG_PAGE_MAX_BYTES, tail, 0, OGG_PAGE_MAX_BYTES)
            held = OGG_PAGE_MAX_BYTES
        }
        System.arraycopy(bytes, offset + count - added, tail, held, added)
        held += added
    }

    // A page's time is 8 bytes, lowest first, 6 bytes in; it is not positive on headers and unfinished packets.
    private fun lastPageMs(): Long? {
        for (at in held - 14 downTo 0) {
            if (tail[at] != 'O'.code.toByte() || tail[at + 1] != 'g'.code.toByte() || tail[at + 2] != 'g'.code.toByte() ||
                tail[at + 3] != 'S'.code.toByte() || tail[at + 4] != 0.toByte()) continue
            var samples = 0L
            for (byte in 13 downTo 6) samples = (samples shl 8) or (tail[at + byte].toLong() and 0xff)
            if (samples > 0) return samples / OPUS_SAMPLES_PER_MS
        }
        return null
    }
}
