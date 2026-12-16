package dev.avery.muon

import androidx.media3.common.C
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.sin

class PlaybackBeatTest {
    private val rate = 44_100
    private val chunk = 1024
    private val start = 5_000_000_000L

    /** Feeds [signal] in player-sized chunks, timed as if it arrived in real time; returns the pulse after every chunk. */
    private fun feed(tracker: BassBeatTracker, signal: FloatArray, channels: Int = 2,
        encoding: Int = C.ENCODING_PCM_16BIT, from: Long = start): FloatArray {
        val out = FloatArray((signal.size + chunk - 1) / chunk)
        var frame = 0
        var n = 0
        while (frame < signal.size) {
            val count = minOf(chunk, signal.size - frame)
            val buffer = pcm(signal, frame, count, channels, encoding)
            val now = from + (frame + count).toLong() * 1_000_000_000L / rate
            tracker.process(buffer, now)
            out[n++] = tracker.pulseAt(now)
            frame += count
        }
        return out
    }

    private fun pcm(signal: FloatArray, from: Int, count: Int, channels: Int, encoding: Int): ByteBuffer {
        val size = when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            else -> 4
        }
        val buffer = ByteBuffer.allocate(count * channels * size).order(ByteOrder.LITTLE_ENDIAN)
        for (i in from until from + count) repeat(channels) {
            val v = signal[i]
            when (encoding) {
                C.ENCODING_PCM_16BIT -> buffer.putShort((v * 32767f).toInt().toShort())
                C.ENCODING_PCM_24BIT -> {
                    val s = (v * 8388607f).toInt()
                    buffer.put(s.toByte()).put((s shr 8).toByte()).put((s shr 16).toByte())
                }
                C.ENCODING_PCM_32BIT -> buffer.putInt((v * 2147483520f).toInt())
                else -> buffer.putFloat(v)
            }
        }
        buffer.flip()
        return buffer.asReadOnlyBuffer().order(ByteOrder.LITTLE_ENDIAN)
    }

    private fun tracker(channels: Int = 2, encoding: Int = C.ENCODING_PCM_16BIT) =
        BassBeatTracker().apply { configure(rate, channels, encoding) }

    private fun silence(seconds: Float) = FloatArray((seconds * rate).toInt())

    private fun tone(seconds: Float, hz: Float, amplitude: Float) =
        FloatArray((seconds * rate).toInt()) { amplitude * sin(2.0 * PI * hz * it / rate).toFloat() }

    /** Kick-like bursts: [hits] of [hz] lasting 120 ms, one every half second. */
    private fun kicks(hits: Int, hz: Float, amplitude: Float): FloatArray {
        val period = rate / 2
        val length = (0.12f * rate).toInt()
        return FloatArray(hits * period) { i ->
            val t = i % period
            if (t < length) amplitude * sin(2.0 * PI * hz * t / rate).toFloat() * (1f - t.toFloat() / length) else 0f
        }
    }

    @Test fun silenceNeverPulses() {
        val pulses = feed(tracker(), silence(2f))
        assertTrue(pulses.all { it == 0f })
    }

    @Test fun aBassHitPulsesThenFadesSmoothly() {
        val t = tracker()
        feed(t, silence(1f))
        val hit = feed(t, tone(0.12f, 100f, 0.5f), from = start + 1_000_000_000L)
        val peak = hit.max()
        assertTrue("peak $peak", peak > 0.5f)
        val after = feed(t, silence(1f), from = start + 1_120_000_000L)
        assertTrue("a moment later, still fading: ${after[2]}", after[2] in 0.05f..peak)
        for (i in 1 until after.size) assertTrue(after[i] <= after[i - 1] + 1e-6f)
        assertTrue("a second later: ${after.last()}", after.last() < 0.05f)
    }

    @Test fun trebleBarelyRegisters() {
        val bass = tracker().let { t -> feed(t, silence(1f)); feed(t, kicks(4, 100f, 0.5f)).max() }
        val treble = tracker().let { t -> feed(t, silence(1f)); feed(t, kicks(4, 3000f, 0.5f)).max() }
        assertTrue("bass $bass, treble $treble", treble < bass * 0.1f)
    }

    @Test fun loudAndQuietMastersPulseAlike() {
        val loud = feed(tracker(), kicks(8, 80f, 0.8f)).takeLast(40).max()
        val quiet = feed(tracker(), kicks(8, 80f, 0.08f)).takeLast(40).max()
        assertTrue("loud $loud", loud > 0.5f)
        assertTrue("quiet $quiet", quiet > 0.5f)
        assertTrue("loud $loud, quiet $quiet", abs(loud - quiet) < 0.25f)
    }

    @Test fun aSustainedBassLineSettlesBackToRest() {
        val pulses = feed(tracker(), tone(4f, 60f, 0.6f))
        assertTrue("${pulses.last()}", pulses.last() < 0.1f)
    }

    @Test fun clearingForgetsEveryPulse() {
        val t = tracker()
        feed(t, silence(0.5f))
        feed(t, tone(0.12f, 100f, 0.5f))
        t.clear()
        assertEquals(0f, t.pulseAt(Long.MAX_VALUE), 0f)
        assertEquals(0f, t.pulseAt(start), 0f)
    }

    @Test fun theRingAnswersForEarlierMomentsAndDecaysPastTheNewest() {
        val t = tracker()
        feed(t, silence(0.5f))
        val hitAt = start + 500_000_000L
        feed(t, tone(0.12f, 100f, 0.5f), from = hitAt)
        val end = hitAt + 120_000_000L
        assertEquals("before the hit", 0f, t.pulseAt(hitAt - 100_000_000L), 0f)
        val atEnd = t.pulseAt(end)
        assertTrue("end of the hit $atEnd", atEnd > 0.5f)
        val later = t.pulseAt(end + (BEAT_RELEASE_SEC * 1e9f).toLong())
        assertEquals(atEnd * exp(-1f), later, 0.02f)
        assertEquals("before anything was kept", 0f, t.pulseAt(0L), 0f)
    }

    @Test fun everyIntegerAndFloatEncodingReadsTheSame() {
        val signal = silence(0.5f) + kicks(2, 100f, 0.5f)
        val reference = feed(tracker(), signal)
        for (encoding in intArrayOf(C.ENCODING_PCM_24BIT, C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT)) {
            val pulses = feed(tracker(encoding = encoding), signal, encoding = encoding)
            for (i in reference.indices) assertEquals("encoding $encoding at $i", reference[i], pulses[i], 0.01f)
        }
        val mono = feed(tracker(channels = 1), signal, channels = 1)
        for (i in reference.indices) assertEquals(reference[i], mono[i], 0.01f)
    }

    @Test fun otherEncodingsAreIgnored() {
        val t = tracker(encoding = C.ENCODING_PCM_8BIT)
        val pulses = feed(t, kicks(2, 100f, 0.5f), encoding = C.ENCODING_PCM_16BIT)
        assertTrue(pulses.all { it == 0f })
    }

    @Test fun theTapReadsNothingUntilObserved() {
        PlaybackBeat.audioSink.flush(rate, 1, C.ENCODING_PCM_16BIT)
        PlaybackBeat.audioSink.handleBuffer(pcm(kicks(2, 100f, 0.5f), 0, rate, 1, C.ENCODING_PCM_16BIT))
        assertEquals(0f, PlaybackBeat.pulse(), 0f)
        PlaybackBeat.observe()
        try {
            assertEquals("nothing was read while unobserved", 0f, PlaybackBeat.pulse(), 0f)
        } finally {
            PlaybackBeat.release()
        }
    }
}
