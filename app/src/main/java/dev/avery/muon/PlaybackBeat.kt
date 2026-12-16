package dev.avery.muon

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.roundToInt

// The tap sits before DefaultAudioSink's AudioTrack, whose PCM buffer defaults to 500 ms and is kept
// nearly full while playing; the rest is typical speaker latency. Bluetooth adds more than this.
internal const val BEAT_OUTPUT_DELAY_NANOS = 540_000_000L

private const val BASS_CUTOFF_HZ = 120f
private const val BEAT_WINDOW_SEC = 0.02f
private const val BEAT_AVERAGE_SEC = 0.9f
private const val BEAT_ATTACK_SEC = 0.02f
internal const val BEAT_RELEASE_SEC = 0.28f
// Bass power (mean square, full scale 1) below which nothing counts as a hit, so near-silence never pulses.
private const val BEAT_NOISE_FLOOR = 1e-5f
// A window with this many times its running average power starts to pulse; ONSET_RATIO + ONSET_SPAN
// is a full hit. Power rather than RMS, so a kick still stands out over a held bass line.
private const val BEAT_ONSET_RATIO = 1.3f
private const val BEAT_ONSET_SPAN = 1.7f

/**
 * Kick and sub-bass pulses, 0..1, from interleaved little-endian PCM. Two one-pole low-passes keep
 * the bass; each 20 ms window's power is compared with its running average, so loud and quiet masters
 * pulse alike and a sustained bass line fades back to 0.
 *
 * [configure], [clear] and [process] run on one thread; [pulseAt] may be called from any other.
 */
internal class BassBeatTracker(private val slots: Int = 64) {
    private var rate = 0
    private var channels = 0
    private var encoding = C.ENCODING_INVALID
    private var bytesPerSample = 0
    private var lowPass = 0f
    private var windowFrames = 0
    private var averageStep = 0f
    private var attackStep = 0f
    private var releaseKeep = 0f
    private var stage1 = 0f
    private var stage2 = 0f
    private var windowSum = 0f
    private var windowCount = 0
    private var average = 0f
    private var warmedUp = false
    private var envelope = 0f
    private val stamps = LongArray(slots)
    private val pulses = FloatArray(slots)
    // Publishes the ring: entries below it are complete.
    @Volatile private var written = 0L

    /** Encodings other than 16/24/32-bit integer and float PCM are ignored until the next configure. */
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
            averageStep = 1f - exp(-window / BEAT_AVERAGE_SEC)
            attackStep = 1f - exp(-window / BEAT_ATTACK_SEC)
            releaseKeep = exp(-window / BEAT_RELEASE_SEC)
        }
        clear()
    }

    /** Forgets the filter, the loudness average and every pulse, so nothing carries across a seek. */
    fun clear() {
        stage1 = 0f
        stage2 = 0f
        windowSum = 0f
        windowCount = 0
        average = 0f
        warmedUp = false
        envelope = 0f
        written = 0L
    }

    /**
     * Reads [buffer] from its position to its limit without moving either. [nowNanos] is when the
     * buffer's last frame arrived; earlier frames are dated back from it at the sample rate.
     */
    fun process(buffer: ByteBuffer, nowNanos: Long) {
        val size = bytesPerSample
        if (size == 0) return
        val frameBytes = size * channels
        val start = buffer.position()
        val frames = (buffer.limit() - start) / frameBytes
        for (f in 0 until frames) {
            val base = start + f * frameBytes
            var sum = 0f
            for (c in 0 until channels) sum += sample(buffer, base + c * size)
            stage1 += (sum / channels - stage1) * lowPass
            stage2 += (stage1 - stage2) * lowPass
            windowSum += stage2 * stage2
            if (++windowCount == windowFrames)
                endWindow(nowNanos - (frames - 1 - f).toLong() * 1_000_000_000L / rate)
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

    private fun endWindow(stamp: Long) {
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
        average += (power - average) * averageStep
        envelope = if (target > envelope) envelope + (target - envelope) * attackStep
            else max(target, envelope * releaseKeep)
        val n = written
        val i = (n % slots).toInt()
        stamps[i] = stamp
        pulses[i] = envelope
        written = n + 1
    }

    /**
     * The pulse at [timeNanos] on the clock [process] was given, interpolated between windows. Before
     * the oldest kept window it is 0; past the newest it decays as a released hit would.
     */
    fun pulseAt(timeNanos: Long): Float {
        val n = written
        if (n == 0L) return 0f
        // One slot short of the ring, as the writer may be refilling the oldest.
        val oldest = max(0L, n - slots + 1)
        var k = n - 1
        while (k >= oldest && stamps[(k % slots).toInt()] > timeNanos) k--
        if (k < oldest) return 0f
        val i = (k % slots).toInt()
        if (k == n - 1) return pulses[i] * exp(-(timeNanos - stamps[i]) / 1e9f / BEAT_RELEASE_SEC)
        val j = ((k + 1) % slots).toInt()
        val span = stamps[j] - stamps[i]
        if (span <= 0L) return pulses[i]
        val t = (timeNanos - stamps[i]).toFloat() / span
        return pulses[i] + (pulses[j] - pulses[i]) * t
    }
}

/**
 * The bass pulse of what is playing, tapped from the player's own PCM in this process: no recording
 * permission and no Visualizer. While nothing observes, [audioSink] returns before reading a sample.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal object PlaybackBeat {
    private val observers = AtomicInteger()
    private val tracker = BassBeatTracker()
    // Set when observing starts, so a level learnt before a long gap is not compared against.
    @Volatile private var stale = false

    val audioSink: TeeAudioProcessor.AudioBufferSink = object : TeeAudioProcessor.AudioBufferSink {
        override fun flush(sampleRateHz: Int, channelCount: Int, encoding: Int) {
            tracker.configure(sampleRateHz, channelCount, encoding)
        }

        override fun handleBuffer(buffer: ByteBuffer) {
            if (observers.get() == 0) return
            if (stale) {
                stale = false
                tracker.clear()
            }
            tracker.process(buffer, System.nanoTime())
        }
    }

    /** Each call needs one [release]. */
    fun observe() {
        if (observers.getAndIncrement() == 0) stale = true
    }

    fun release() {
        observers.decrementAndGet()
    }

    /** 0..1, for the sound leaving the speaker now; 0 while nothing observes. */
    fun pulse(): Float = if (observers.get() == 0) 0f else tracker.pulseAt(System.nanoTime() - BEAT_OUTPUT_DELAY_NANOS)
}
