package dev.avery.muon

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

private const val BASS_CUTOFF_HZ = 120f
private const val BEAT_WINDOW_SEC = 0.01f
// The running average sinks quickly into the gaps between kicks and climbs slowly on them, so a steady
// four-on-the-floor never raises it enough to dull the next kick.
private const val BEAT_AVERAGE_FALL_SEC = 0.35f
private const val BEAT_AVERAGE_RISE_SEC = 1.6f
// Short enough that a hit has visibly fallen before the next one at 160 BPM.
internal const val BEAT_RELEASE_SEC = 0.18f
// Bass power (mean square, full scale 1) below which nothing counts as a hit, so near-silence never pulses.
private const val BEAT_NOISE_FLOOR = 1e-5f
// A window with this many times its running average power starts to pulse; ONSET_RATIO + ONSET_SPAN
// is a full hit. Power rather than RMS, so a kick still stands out over a held bass line.
private const val BEAT_ONSET_RATIO = 1.18f
private const val BEAT_ONSET_SPAN = 1.35f
// The sink reports where playback is every 10-15 ms while playing; a position that stops moving (a pause,
// a stall) is extrapolated this far and then the pulse releases from there.
internal const val BEAT_HEARD_COAST_US = 100_000L
// What is drawn now reaches the screen a frame or two later, so the pulse is read that far ahead.
internal const val BEAT_DISPLAY_LEAD_US = 35_000L

/**
 * Kick and sub-bass pulses, 0..1, from interleaved little-endian PCM. Two one-pole low-passes keep
 * the bass; each 10 ms window's power is compared with its running average, so loud and quiet masters
 * pulse alike and a sustained bass line fades back to 0.
 *
 * [pulseAtUs] may be called from any thread; everything else runs on one.
 */
internal class BassBeatTracker(private val slots: Int = 256) {
    private var rate = 0
    private var channels = 0
    private var encoding = C.ENCODING_INVALID
    private var bytesPerSample = 0
    private var lowPass = 0f
    private var windowFrames = 0
    private var averageFall = 0f
    private var averageRise = 0f
    private var releaseKeep = 0f
    private var stage1 = 0f
    private var stage2 = 0f
    private var windowSum = 0f
    private var windowCount = 0
    private var average = 0f
    private var warmedUp = false
    private var envelope = 0f
    private var startUs = C.TIME_UNSET
    private var frames = 0L
    private val stamps = LongArray(slots)
    private val pulses = FloatArray(slots)
    // Publishes the ring: entries below it are complete.
    @Volatile private var written = 0L

    val started get() = startUs != C.TIME_UNSET

    /**
     * A new format: forgets the filter and loudness but keeps the ring, which may still be playing out.
     * Encodings other than 16/24/32-bit integer and float PCM are ignored until the next configure.
     */
    fun configure(sampleRateHz: Int, channelCount: Int, encoding: Int) {
        rate = sampleRateHz
        channels = channelCount
        this.encoding = encoding
        bytesPerSample = if (sampleRateHz <= 0 || channelCount <= 0) 0 else when (encoding) {
            C.ENCODING_PCM_16BIT -> 2
            C.ENCODING_PCM_24BIT -> 3
            C.ENCODING_PCM_32BIT, C.ENCODING_PCM_FLOAT -> 4
            else -> 0
        }
        if (bytesPerSample != 0) {
            lowPass = 1f - exp(-2f * PI.toFloat() * BASS_CUTOFF_HZ / sampleRateHz)
            windowFrames = max(1, (sampleRateHz * BEAT_WINDOW_SEC).roundToInt())
            val window = windowFrames.toFloat() / sampleRateHz
            averageFall = 1f - exp(-window / BEAT_AVERAGE_FALL_SEC)
            averageRise = 1f - exp(-window / BEAT_AVERAGE_RISE_SEC)
            releaseKeep = exp(-window / BEAT_RELEASE_SEC)
        }
        forgetLevels()
    }

    /**
     * Dates windows on the stream's own clock: the next frame is presented at [streamUs] and each after it
     * 1/rate later, however fast the decoder delivers them. [C.TIME_UNSET] until known: frames are then
     * counted but not dated.
     */
    fun startAt(streamUs: Long) {
        startUs = streamUs
        frames = 0L
    }

    /** Forgets the filter, the loudness and every pulse, keeping the stream position. */
    fun clear() {
        forgetLevels()
        written = 0L
    }

    private fun forgetLevels() {
        stage1 = 0f
        stage2 = 0f
        windowSum = 0f
        windowCount = 0
        average = 0f
        warmedUp = false
        envelope = 0f
    }

    /** Counts [buffer]'s frames without reading a sample, so the stream clock stays exact. */
    fun skip(buffer: ByteBuffer) {
        val frameBytes = bytesPerSample * channels
        if (frameBytes != 0) frames += (buffer.remaining() / frameBytes).toLong()
    }

    /** Reads [buffer] from its position to its limit without moving either. */
    fun process(buffer: ByteBuffer) {
        val size = bytesPerSample
        if (size == 0) return
        if (startUs == C.TIME_UNSET) return skip(buffer)
        val frameBytes = size * channels
        val start = buffer.position()
        val count = (buffer.limit() - start) / frameBytes
        for (f in 0 until count) {
            val base = start + f * frameBytes
            var sum = 0f
            for (c in 0 until channels) sum += sample(buffer, base + c * size)
            stage1 += (sum / channels - stage1) * lowPass
            stage2 += (stage1 - stage2) * lowPass
            windowSum += stage2 * stage2
            frames++
            if (++windowCount == windowFrames) endWindow(startUs + (frames - windowFrames / 2) * 1_000_000L / rate)
        }
    }

    private fun sample(buffer: ByteBuffer, at: Int): Float = when (encoding) {
        C.ENCODING_PCM_16BIT -> ((buffer.get(at).toInt() and 0xFF) or (buffer.get(at + 1).toInt() shl 8)) / 32768f
        C.ENCODING_PCM_24BIT -> ((buffer.get(at).toInt() and 0xFF) or ((buffer.get(at + 1).toInt() and 0xFF) shl 8) or
            (buffer.get(at + 2).toInt() shl 16)) / 8388608f
        C.ENCODING_PCM_32BIT -> int32(buffer, at) / 2147483648f
        else -> Float.fromBits(int32(buffer, at))
    }

    private fun int32(buffer: ByteBuffer, at: Int): Int = (buffer.get(at).toInt() and 0xFF) or
        ((buffer.get(at + 1).toInt() and 0xFF) shl 8) or ((buffer.get(at + 2).toInt() and 0xFF) shl 16) or
        (buffer.get(at + 3).toInt() shl 24)

    private fun endWindow(stampUs: Long) {
        val power = windowSum / windowCount
        windowSum = 0f
        windowCount = 0
        // A seek lands mid-song: its first window sets the level rather than reading as a hit.
        if (!warmedUp) {
            average = power
            warmedUp = true
        }
        val ratio = power / max(average, BEAT_NOISE_FLOOR)
        val x = ((ratio - BEAT_ONSET_RATIO) / BEAT_ONSET_SPAN).coerceIn(0f, 1f)
        val target = x * x * (3f - 2f * x)
        average += (power - average) * if (power < average) averageFall else averageRise
        envelope = max(target, envelope * releaseKeep)
        var n = written
        // The search needs rising stamps; a stream that restarts earlier without a flush starts a new ring.
        if (n > 0L && stampUs <= stamps[((n - 1) % slots).toInt()]) n = 0L
        val i = (n % slots).toInt()
        stamps[i] = stampUs
        pulses[i] = envelope
        written = n + 1
    }

    /**
     * The pulse at [streamUs], interpolated between windows. Before the oldest kept window it is 0; past
     * the newest it decays as a released hit would.
     */
    fun pulseAtUs(streamUs: Long): Float {
        val n = written
        if (n == 0L) return 0f
        // One slot short of the ring, as the writer may be refilling the oldest.
        val oldest = max(0L, n - slots + 1)
        var k = n - 1
        while (k >= oldest && stamps[(k % slots).toInt()] > streamUs) k--
        if (k < oldest) return 0f
        val i = (k % slots).toInt()
        val pulse = if (k == n - 1) pulses[i] * exp(-(streamUs - stamps[i]) / 1e6f / BEAT_RELEASE_SEC) else {
            val j = ((k + 1) % slots).toInt()
            val span = stamps[j] - stamps[i]
            if (span <= 0L) pulses[i] else pulses[i] + (pulses[j] - pulses[i]) * ((streamUs - stamps[i]).toFloat() / span)
        }
        // Cleared or lapped while reading: what was read may be torn.
        val now = written
        return if (now < n || now - k >= slots) 0f else pulse
    }
}

/**
 * The bass pulse of what is playing, tapped from the player's own PCM in this process: no recording
 * permission and no Visualizer. While nothing observes, [audioSink] only counts frames.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal object PlaybackBeat {
    private val observers = AtomicInteger()
    private val tracker = BassBeatTracker()
    // Set when observing starts, so a level learnt before a long gap is not compared against.
    @Volatile private var stale = false
    // Playback thread only: the presentation time of the buffer the sink is handling, or unset between calls.
    private var inputUs = C.TIME_UNSET
    private val heardLock = Any()
    private var heardUs = C.TIME_UNSET
    private var heardAtNanos = 0L

    val audioSink: TeeAudioProcessor.AudioBufferSink = object : TeeAudioProcessor.AudioBufferSink {
        // DefaultAudioSink flushes its processors inside handleBuffer when a stream starts, resyncs or
        // changes format, and the buffer being handled is the next the tap sees. Outside handleBuffer
        // (a seek, the end of the stream) the next handleBuffer dates it instead.
        override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
            tracker.configure(sampleRateHz, channelCount, encoding)
            tracker.startAt(inputUs)
        }

        override fun handleBuffer(buffer: ByteBuffer) {
            if (observers.get() == 0) return tracker.skip(buffer)
            if (stale) {
                stale = false
                tracker.clear()
            }
            tracker.process(buffer)
        }
    }

    /** Before the sink handles a buffer presented at [presentationTimeUs]; pair with [onSinkInputDone]. */
    fun onSinkInput(presentationTimeUs: Long) {
        inputUs = presentationTimeUs
        if (!tracker.started) tracker.startAt(presentationTimeUs)
    }

    fun onSinkInputDone() {
        inputUs = C.TIME_UNSET
    }

    /** The sink dropped everything queued, so neither the pulses nor the position still apply. */
    fun onSinkFlush() {
        tracker.clear()
        tracker.startAt(C.TIME_UNSET)
        synchronized(heardLock) { heardUs = C.TIME_UNSET }
    }

    /**
     * [positionUs] is the sink's current position, on the same clock as [onSinkInput], so [pulse] follows
     * the sound leaving the speaker whatever the output's buffer and latency, Bluetooth included.
     */
    fun syncHeardPosition(positionUs: Long, nowNanos: Long) {
        synchronized(heardLock) {
            if (positionUs == heardUs) return
            heardUs = positionUs
            heardAtNanos = nowNanos
        }
    }

    /** Each call needs one [release]. */
    fun observe() {
        if (observers.getAndIncrement() == 0) stale = true
    }

    fun release() {
        observers.decrementAndGet()
    }

    /** 0..1, for the sound leaving the speaker at [nowNanos]; 0 while nothing observes. */
    fun pulse(nowNanos: Long = System.nanoTime()): Float {
        if (observers.get() == 0) return 0f
        var us = C.TIME_UNSET
        var at = 0L
        synchronized(heardLock) {
            us = heardUs
            at = heardAtNanos
        }
        if (us == C.TIME_UNSET) return 0f
        val sinceUs = max(0L, (nowNanos - at) / 1000L)
        val pulse = tracker.pulseAtUs(us + min(sinceUs, BEAT_HEARD_COAST_US) + BEAT_DISPLAY_LEAD_US)
        return if (sinceUs <= BEAT_HEARD_COAST_US) pulse
            else pulse * exp(-(sinceUs - BEAT_HEARD_COAST_US) / 1e6f / BEAT_RELEASE_SEC)
    }
}
