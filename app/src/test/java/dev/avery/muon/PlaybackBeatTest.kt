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

// Every hit is final this long after it was fed in, and the app reads the hills' hits about as late.
private const val SETTLED_MS = 135L

class PlaybackBeatTest {
    private val rate = 44_100
    private val chunk = 1024
    private val startUs = 5_000_000L

    private fun usAt(frame: Int, from: Long = startUs) = from + frame.toLong() * 1_000_000L / rate

    private fun feed(tracker: BassBeatTracker, signal: FloatArray, channels: Int = 2,
        encoding: Int = C.ENCODING_PCM_16BIT, from: Long = startUs, chunk: Int = this.chunk): FloatArray {
        val out = FloatArray((signal.size + chunk - 1) / chunk)
        var frame = 0
        var n = 0
        while (frame < signal.size) {
            val count = minOf(chunk, signal.size - frame)
            tracker.process(pcm(signal, frame, count, channels, encoding))
            frame += count
            out[n++] = tracker.pulseAtUs(usAt(frame, from))
        }
        return out
    }

    private fun pcm(signal: FloatArray, from: Int = 0, count: Int = signal.size, channels: Int = 1,
        encoding: Int = C.ENCODING_PCM_16BIT): ByteBuffer {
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

    private fun tracker(channels: Int = 2, encoding: Int = C.ENCODING_PCM_16BIT, from: Long = startUs) =
        BassBeatTracker().apply {
            configure(rate, channels, encoding)
            startAt(from)
        }

    private fun silence(seconds: Float) = FloatArray((seconds * rate).toInt())

    private fun tone(seconds: Float, hz: Float, amplitude: Float) =
        FloatArray((seconds * rate).toInt()) { amplitude * sin(2.0 * PI * hz * it / rate).toFloat() }

    // 120 ms decaying bursts, one every half second unless [periodSec] says otherwise.
    private fun kicks(hits: Int, hz: Float, amplitude: Float, periodSec: Float = 0.5f): FloatArray {
        val period = (periodSec * rate).toInt()
        val length = (0.12f * rate).toInt()
        return FloatArray(hits * period) { i ->
            val t = i % period
            if (t < length) amplitude * sin(2.0 * PI * hz * t / rate).toFloat() * (1f - t.toFloat() / length) else 0f
        }
    }

    // The pulse at each millisecond of [signal], read as it is fed while the ring still holds it.
    private fun trace(tracker: BassBeatTracker, signal: FloatArray): FloatArray {
        val ms = FloatArray((signal.size.toLong() * 1000 / rate).toInt())
        var next = 0
        var frame = 0
        while (frame < signal.size) {
            val count = minOf(chunk, signal.size - frame)
            tracker.process(pcm(signal, frame, count, channels = 2))
            frame += count
            val settled = frame.toLong() * 1000 / rate - SETTLED_MS
            while (next < ms.size && next <= settled) ms[next] = tracker.pulseAtUs(startUs + next++ * 1000L)
        }
        return ms
    }

    @Test fun silenceNeverPulses() {
        val pulses = feed(tracker(), silence(2f))
        assertTrue(pulses.all { it == 0f })
    }

    @Test fun aBassHitPulsesThenGlidesSmoothlyBackToRest() {
        val t = tracker()
        feed(t, silence(1f))
        val hit = feed(t, tone(0.12f, 100f, 0.5f), from = startUs + 1_000_000L)
        val peak = hit.max()
        assertTrue("peak $peak", peak > 0.5f)
        val after = feed(t, silence(1.5f), from = startUs + 1_120_000L)
        assertTrue("a moment later, still gliding: ${after[4]}", after[4] in 0.2f..peak)
        for (i in 1 until after.size) assertTrue(after[i] <= after[i - 1] + 1e-6f)
        assertTrue("a second and a half later: ${after.last()}", after.last() < 0.05f)
    }

    @Test fun theReleaseTakesUnderTwoHundredMilliseconds() {
        val t = tracker()
        feed(t, silence(0.5f))
        val hitAtUs = startUs + 500_000L
        feed(t, tone(0.12f, 100f, 0.5f), from = hitAtUs)
        feed(t, silence(1f), from = hitAtUs + 120_000L)
        val endUs = hitAtUs + 120_000L
        val atEnd = t.pulseAtUs(endUs)
        assertTrue("end of the hit $atEnd", atEnd > 0.5f)
        assertEquals(BEAT_RELEASE_SEC, 0.18f, 0.02f)
        assertEquals(atEnd * exp(-1f), t.pulseAtUs(endUs + (BEAT_RELEASE_SEC * 1e6f).toLong()), 0.05f)
    }

    @Test fun aKickOverAHeldBassLineStillHitsHard() {
        val seconds = 4f
        val bass = tone(seconds, 55f, 0.35f)
        val hits = kicks((seconds * 2).toInt(), 70f, 0.6f)
        val mix = FloatArray(bass.size) { bass[it] + hits[it] }
        val pulses = feed(tracker(), mix).takeLast(80)
        assertTrue("kicks ${pulses.max()}", pulses.max() > 0.6f)
        assertTrue("between kicks ${pulses.min()}", pulses.min() < 0.3f)
    }

    // Four on the floor at 128 BPM with a ringing 808 sub tail, after a bar of sub bass alone.
    @Test fun aSteadyKickAt128BpmNeverFlattensOut() {
        val lead = rate
        val beat = 60f / 128f
        val period = (beat * rate).toInt()
        val punchLen = (0.12f * rate).toInt()
        val mix = FloatArray(lead + 16 * period) { i ->
            if (i < lead) 0.35f * sin(2.0 * PI * 50.0 * i / rate).toFloat()
            else {
                val t = (i - lead) % period
                val sec = t.toFloat() / rate
                val sub = 0.45f * exp(-sec / 0.32f) * sin(2.0 * PI * 50.0 * sec).toFloat()
                val punch = if (t < punchLen) 0.55f * exp(-sec / 0.04f) * sin(2.0 * PI * 140.0 * sec).toFloat() else 0f
                sub + punch
            }
        }
        val pulse = trace(tracker(), mix)
        fun kickMs(k: Int) = ((lead + k * period).toLong() * 1000 / rate).toInt()
        fun peak(k: Int) = (0 until 150).maxOf { pulse[kickMs(k) + it] }
        val second = peak(1)
        val twelfth = peak(11)
        assertTrue("kick 2: $second", second >= 0.45f)
        assertTrue("kick 12: $twelfth", twelfth >= 0.45f)
        assertEquals("kick 12 stays consistent with kick 2", second, twelfth, 0.15f)
        for (k in 1 until 16) {
            val valley = pulse[kickMs(k) - 20]
            assertTrue("just before kick ${k + 1}: $valley", valley <= 0.25f)
        }
    }

    @Test fun aHitJumpsStraightToItsHeight() {
        val t = tracker()
        val pulse = trace(t, silence(1f) + tone(0.12f, 100f, 0.5f) + silence(0.5f))
        assertEquals("before the hit", 0f, pulse[985], 0f)
        assertTrue("15 ms in: ${pulse[1015]}", pulse[1015] > 0.9f)
    }

    @Test fun highPassedBuildupRollsWithoutSubBassStillRegister() {
        val period = (0.12f * rate).toInt()
        val len = (0.045f * rate).toInt()
        val roll = FloatArray(12 * period) { i ->
            val t = i % period
            if (t < len) {
                val sec = t.toFloat() / rate
                val env = exp(-sec / 0.02f)
                env * (0.4f * sin(2.0 * PI * 320.0 * sec).toFloat() + 0.35f * sin(2.0 * PI * 720.0 * sec).toFloat())
            } else 0f
        }
        val pulses = feed(tracker(), silence(0.5f) + roll)
        assertTrue("high-passed buildup peak: ${pulses.max()}", pulses.max() >= 0.7f)
    }

    @Test fun aTrebleBurstMovesFarLessThanABassHit() {
        val bass = tracker().let { t -> feed(t, silence(1f)); feed(t, kicks(4, 100f, 0.5f), from = startUs + 1_000_000L).max() }
        val treble = tracker().let { t -> feed(t, silence(1f)); feed(t, kicks(4, 3000f, 0.5f), from = startUs + 1_000_000L).max() }
        assertTrue("bass $bass, treble $treble", treble < bass * 0.35f)
    }

    // The snap level at each millisecond, as [trace] reads the pulse. Its newest windows are not known yet.
    private fun snapTrace(signal: FloatArray): FloatArray {
        val tracker = tracker()
        val ms = FloatArray((signal.size.toLong() * 1000 / rate).toInt())
        var next = 0
        var frame = 0
        while (frame < signal.size) {
            val count = minOf(chunk, signal.size - frame)
            tracker.process(pcm(signal, frame, count, channels = 2))
            frame += count
            val settled = frame.toLong() * 1000 / rate - SETTLED_MS
            while (next < ms.size && next <= settled) ms[next] = tracker.snapAtUs(startUs + next++ * 1000L)
        }
        return ms
    }

    private fun plus(a: FloatArray, b: FloatArray, delaySec: Float = 0f): FloatArray {
        val delay = (delaySec * rate).toInt()
        return FloatArray(a.size) { a[it] + if (it >= delay && it - delay < b.size) b[it - delay] else 0f }
    }

    @Test fun aQuietSnareOverALoudBassLineSnapsOnTime() {
        val snaps = snapTrace(plus(tone(5f, 60f, 0.5f), kicks(8, 3000f, 0.06f), delaySec = 0.75f))
        for (hit in 1..7) {
            val at = 750 + hit * 500
            val peak = (at - 60..at + 60).maxBy { snaps[it] }
            assertTrue("hit $hit reached only ${snaps[peak]}", snaps[peak] > 0.3f)
            assertEquals(at.toFloat(), peak.toFloat(), 20f)
            assertTrue(snaps[at + 350] < 0.05f)
        }
    }

    @Test fun aKicksOwnClickIsNotASnare() {
        val bed = tone(5f, 60f, 0.05f)
        val click = snapTrace(plus(plus(bed, kicks(8, 100f, 0.6f), delaySec = 0.75f), kicks(8, 3000f, 0.06f), delaySec = 0.75f))
        assertTrue("reached ${click.max()}", click.drop(1100).max() < 0.05f)
    }

    @Test fun steadySoundsAndSilenceNeverSnap() {
        assertTrue(snapTrace(plus(tone(4f, 60f, 0.4f), tone(4f, 3000f, 0.1f))).drop(500).max() < 0.05f)
        assertTrue(snapTrace(silence(2f)).max() == 0f)
    }

    @Test fun whisperIntrosStayCalmWhileLoudDropsLiftMacroAndPunch() {
        val t = tracker()
        // 2 s whisper intro (-31 dBFS) stays hushed.
        val whisper = feed(t, kicks(4, 80f, 0.03f), from = startUs)
        val whisperMacro = t.macroAtUs(usAt(2 * rate, startUs))
        assertTrue("whisper macro stays calm: $whisperMacro", whisperMacro < 0.05f)
        assertTrue("whisper punch stays gentle: ${whisper.max()}", whisper.max() < 0.25f)
        // Full loud drop (sustained bass bed + kicks) lifts both macro intensity and kick punch cleanly.
        val dropStart = startUs + 2_000_000L
        val bed = tone(3f, 60f, 0.45f)
        val hits = kicks(6, 80f, 0.50f)
        feed(t, FloatArray(bed.size) { (bed[it] + hits[it]).coerceIn(-1f, 1f) }, from = dropStart)
        val dropMacro = t.macroAtUs(usAt(3 * rate, dropStart))
        assertTrue("drop macro rises strongly: $dropMacro", dropMacro > 0.6f)
        val drop = (0 until 2_800).maxOf { t.pulseAtUs(dropStart + it * 1000L) }
        assertTrue("drop punch hits hard: $drop", drop > 0.7f)
    }

    @Test fun fasterTempoBuildsHigherActivityThanSlowSparseHits() {
        val slow = tracker()
        feed(slow, kicks(3, 80f, 0.7f, periodSec = 1.2f), from = startUs)
        val slowAct = slow.activityAtUs(usAt((3.5f * rate).toInt(), startUs))
        val fast = tracker()
        feed(fast, kicks(14, 80f, 0.7f, periodSec = 0.25f), from = startUs)
        val fastAct = fast.activityAtUs(usAt((3.4f * rate).toInt(), startUs))
        assertTrue("fast $fastAct > slow $slowAct", fastAct > slowAct + 0.3f)
    }

    @Test fun sameTrackSeekPreservesMacroCeilingWhileTrackChangeResetsIt() {
        val t = tracker()
        feed(t, tone(2f, 80f, 0.7f), from = startUs)
        val beforeFlush = t.macroAtUs(usAt(2 * rate, startUs))
        assertTrue("loud passage builds macro: $beforeFlush", beforeFlush > 0.7f)
        t.clear(resetMacro = false)
        // Seeking back to a quiet intro keeps the loud ceiling, so the quiet section stays calm.
        feed(t, tone(0.5f, 80f, 0.05f), from = startUs)
        assertTrue("same-track seek keeps quiet section low", t.macroAtUs(usAt((0.5f * rate).toInt(), startUs)) < beforeFlush)
        t.clear(resetMacro = true)
        assertEquals(0f, t.macroAtUs(Long.MAX_VALUE), 0f)
    }

    @Test fun aSustainedBassLineSettlesBackToRest() {
        val pulses = feed(tracker(), tone(4f, 60f, 0.6f))
        assertTrue("${pulses.last()}", pulses.last() < 0.1f)
    }

    // A decoder hands over a quarter second in one go, then nothing until the output drains.
    @Test fun burstyDeliveryKeepsEveryWindowOnTheStreamClock() {
        val signal = silence(0.5f) + kicks(4, 90f, 0.5f)
        val steady = tracker().also { feed(it, signal, chunk = 1024) }
        val bursty = tracker().also { feed(it, signal, chunk = rate / 4) }
        val ragged = tracker().also { t ->
            var frame = 0
            var size = 97
            while (frame < signal.size) {
                val count = minOf(size, signal.size - frame)
                t.process(pcm(signal, frame, count, channels = 2))
                frame += count
                size = (size * 7 + 1531) % 9000 + 1
            }
        }
        var us = startUs
        while (us < usAt(signal.size)) {
            val expected = steady.pulseAtUs(us)
            assertEquals("bursts at $us", expected, bursty.pulseAtUs(us), 1e-6f)
            assertEquals("ragged at $us", expected, ragged.pulseAtUs(us), 1e-6f)
            us += 7_000L
        }
    }

    @Test fun windowsAreDatedByTheirFramesNotByWhenTheyArrived() {
        val t = tracker()
        feed(t, silence(1f) + tone(0.12f, 100f, 0.5f) + silence(1f), chunk = rate / 4)
        val hitUs = startUs + 1_000_000L
        assertEquals("just before the hit", 0f, t.pulseAtUs(hitUs - 30_000L), 0f)
        assertTrue("on the hit: ${t.pulseAtUs(hitUs + 60_000L)}", t.pulseAtUs(hitUs + 60_000L) > 0.4f)
        assertTrue("before anything was kept", t.pulseAtUs(0L) == 0f)
    }

    @Test fun clearingForgetsEveryPulseButKeepsTheClock() {
        val t = tracker()
        feed(t, silence(0.5f))
        feed(t, tone(0.12f, 100f, 0.5f), from = startUs + 500_000L)
        t.clear()
        assertEquals(0f, t.pulseAtUs(Long.MAX_VALUE), 0f)
        assertEquals(0f, t.pulseAtUs(startUs + 560_000L), 0f)
        feed(t, silence(0.3f) + tone(0.12f, 100f, 0.5f), from = startUs + 620_000L)
        assertTrue(t.pulseAtUs(startUs + 980_000L) > 0.4f)
    }

    @Test fun aStreamThatRestartsEarlierStartsAFreshRing() {
        val t = tracker()
        feed(t, silence(0.5f) + tone(0.12f, 100f, 0.5f))
        t.configure(rate, 2, C.ENCODING_PCM_16BIT)
        t.startAt(1_000_000L)
        feed(t, silence(0.5f), from = 1_000_000L)
        assertEquals("the old song's hit is gone", 0f, t.pulseAtUs(startUs + 560_000L), 0f)
        assertEquals(0f, t.pulseAtUs(1_300_000L), 0f)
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

    // As DefaultAudioSink does it: the processor flush lands inside handleBuffer.
    private fun sinkStream(fromUs: Long) {
        PlaybackBeat.onSinkFlush()
        PlaybackBeat.onSinkInput(fromUs)
        PlaybackBeat.audioSink.flush(rate, 1, C.ENCODING_PCM_16BIT)
        PlaybackBeat.onSinkInputDone()
    }

    private fun sinkBuffer(presentationUs: Long, signal: FloatArray) {
        PlaybackBeat.onSinkInput(presentationUs)
        PlaybackBeat.audioSink.handleBuffer(pcm(signal))
        PlaybackBeat.onSinkInputDone()
    }

    @Test fun theTapReadsNothingUntilObserved() {
        sinkStream(0L)
        sinkBuffer(0L, kicks(2, 100f, 0.5f))
        PlaybackBeat.syncHeardPosition(60_000L, 1_000L)
        assertEquals(0f, PlaybackBeat.pulse(1_000L), 0f)
        PlaybackBeat.observe()
        try {
            assertEquals("nothing was read while unobserved", 0f, PlaybackBeat.pulse(1_000L), 0f)
        } finally {
            PlaybackBeat.release()
        }
    }

    @Test fun observingMidSongStaysOnTheStreamClock() {
        sinkStream(10_000_000L)
        // Unobserved: frames are only counted.
        sinkBuffer(10_000_000L, silence(1f))
        PlaybackBeat.observe()
        try {
            sinkBuffer(11_000_000L, silence(0.5f) + tone(0.12f, 100f, 0.5f) + silence(0.5f))
            val now = 50_000_000_000L
            PlaybackBeat.syncHeardPosition(11_560_000L, now)
            assertTrue("on the kick: ${PlaybackBeat.pulse(now)}", PlaybackBeat.pulse(now) > 0.4f)
            PlaybackBeat.syncHeardPosition(11_300_000L, now + 1_000L)
            assertEquals("before it", 0f, PlaybackBeat.pulse(now + 1_000L), 0f)
        } finally {
            PlaybackBeat.release()
        }
    }

    @Test fun theHeardClockRunsOnBetweenReportsThenReleasesWhenTheyStop() {
        sinkStream(0L)
        PlaybackBeat.observe()
        try {
            sinkBuffer(0L, silence(0.5f) + tone(0.12f, 100f, 0.5f) + silence(1f))
            val now = 70_000_000_000L
            PlaybackBeat.syncHeardPosition(450_000L, now)
            assertEquals("still before the kick", 0f, PlaybackBeat.pulse(now), 0f)
            val later = now + 80_000_000L
            assertTrue("80 ms on, the kick is heard: ${PlaybackBeat.pulse(later)}", PlaybackBeat.pulse(later) > 0.2f)
            PlaybackBeat.syncHeardPosition(560_000L, later)
            val held = PlaybackBeat.pulse(later)
            // A pause: the position stops moving, so the same report changes nothing.
            PlaybackBeat.syncHeardPosition(560_000L, later + 500_000_000L)
            val paused = PlaybackBeat.pulse(later + 2_000_000_000L)
            assertTrue("held $held, two seconds into a pause $paused", paused < held * 0.05f)
        } finally {
            PlaybackBeat.release()
        }
    }

    @Test fun thePulseIsReadAheadOfTheSpeakerByTheDisplayLead() {
        sinkStream(0L)
        PlaybackBeat.observe()
        try {
            sinkBuffer(0L, silence(0.5f) + tone(0.12f, 100f, 0.5f) + silence(0.5f))
            val now = 90_000_000_000L
            PlaybackBeat.syncHeardPosition(500_000L - BEAT_DISPLAY_LEAD_US + 15_000L, now)
            assertTrue("drawn as the kick reaches the screen: ${PlaybackBeat.pulse(now)}", PlaybackBeat.pulse(now) > 0.4f)
            PlaybackBeat.syncHeardPosition(500_000L - BEAT_DISPLAY_LEAD_US - 20_000L, now + 1_000L)
            assertEquals("not before", 0f, PlaybackBeat.pulse(now + 1_000L), 0f)
        } finally {
            PlaybackBeat.release()
        }
    }

    @Test fun aSinkFlushForgetsWhereItWas() {
        sinkStream(0L)
        PlaybackBeat.observe()
        try {
            sinkBuffer(0L, silence(0.5f) + tone(0.12f, 100f, 0.5f))
            PlaybackBeat.syncHeardPosition(560_000L, 1_000L)
            assertTrue(PlaybackBeat.pulse(1_000L) > 0.2f)
            PlaybackBeat.onSinkFlush()
            assertEquals(0f, PlaybackBeat.pulse(1_000L), 0f)
            // A seek: the next buffer handled dates the stream again.
            PlaybackBeat.audioSink.flush(rate, 1, C.ENCODING_PCM_16BIT)
            sinkBuffer(30_000_000L, silence(0.5f) + tone(0.12f, 100f, 0.5f))
            PlaybackBeat.syncHeardPosition(30_560_000L, 2_000L)
            assertTrue(PlaybackBeat.pulse(2_000L) > 0.2f)
        } finally {
            PlaybackBeat.release()
        }
    }
}
