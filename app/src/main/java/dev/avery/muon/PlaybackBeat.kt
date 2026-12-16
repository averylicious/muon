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
import kotlin.math.sqrt

private const val BASS_CUTOFF_HZ = 160f
private const val PUNCH_CUTOFF_HZ = 520f
private const val SNARE_CUTOFF_HZ = 1050f
private const val BEAT_WINDOW_SEC = 0.01f
// The running average sinks quickly into the gaps between kicks and climbs slowly on them, so a steady
// four-on-the-floor never raises it enough to dull the next kick.
private const val BEAT_AVERAGE_FALL_SEC = 0.35f
private const val BEAT_AVERAGE_RISE_SEC = 1.6f
private const val BEAT_FULL_AVERAGE_SEC = 0.5f
private const val BEAT_PREV_SEC = 0.018f
// Short enough that a hit has visibly fallen before the next one at 160 BPM.
internal const val BEAT_RELEASE_SEC = 0.175f
// RMS floor (full scale 1) below which nothing counts as a hit, so near-silence never pulses.
private const val BEAT_RMS_FLOOR = 0.006f
// Minimum positive band-RMS flux (normalized to running level) to register a hit, plus the ramp to 1.
private const val BEAT_FLUX_DEADZONE = 0.24f
private const val BEAT_FLUX_SPAN = 0.40f
private const val BEAT_MIN_TARGET = 0.15f
private const val BEAT_REFRACTORY_US = 85_000L
// The sink reports where playback is every 10-15 ms while playing; a position that stops moving (a pause,
// a stall) is extrapolated this far and then the pulse releases from there.
internal const val BEAT_HEARD_COAST_US = 100_000L
// What is drawn now reaches the screen a frame or two later, so the pulse is read that far ahead.
internal const val BEAT_DISPLAY_LEAD_US = 35_000L

/**
 * Kick, punch and snare onset pulses, 0..1, from interleaved little-endian PCM. Three low-pass chains
 * isolate sub-bass (<160 Hz), punch (160-520 Hz) and snare body (520-1050 Hz) and take the strongest
 * positive 10 ms RMS jump against each band's running level, so ringing 808 tails settle between hits
 * and high-passed buildups still register while >3 kHz treble stays quiet.
 *
 * [pulseAtUs] may be called from any thread; everything else runs on one.
 */
internal class BassBeatTracker(private val slots: Int = 256) {
    private var rate = 0
    private var channels = 0
    private var encoding = C.ENCODING_INVALID
    private var bytesPerSample = 0
    private var lowPass = 0f
    private var punchPass = 0f
    private var snarePass = 0f
    private var windowFrames = 0
    private var averageFall = 0f
    private var averageRise = 0f
    private var fullAverageStep = 0f
    private var prevStep = 0f
    private var releaseKeep = 0f
    private var low1 = 0f
    private var low2 = 0f
    private var punch1 = 0f
    private var punch2 = 0f
    private var snare1 = 0f
    private var snare2 = 0f
    private var lowSum = 0f
    private var punchSum = 0f
    private var snareSum = 0f
    private var fullSum = 0f
    private var windowCount = 0
    private var prevLow = 0f
    private var prevPunch = 0f
    private var prevSnare = 0f
    private var averageLow = 0f
    private var averagePunch = 0f
    private var averageSnare = 0f
    private var averageFull = 0f
    private var warmedUp = false
    private var envelope = 0f
    private var lastHitUs = Long.MIN_VALUE / 2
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
            punchPass = 1f - exp(-2f * PI.toFloat() * PUNCH_CUTOFF_HZ / sampleRateHz)
            snarePass = 1f - exp(-2f * PI.toFloat() * SNARE_CUTOFF_HZ / sampleRateHz)
            windowFrames = max(1, (sampleRateHz * BEAT_WINDOW_SEC).roundToInt())
            val window = windowFrames.toFloat() / sampleRateHz
            averageFall = 1f - exp(-window / BEAT_AVERAGE_FALL_SEC)
            averageRise = 1f - exp(-window / BEAT_AVERAGE_RISE_SEC)
            fullAverageStep = 1f - exp(-window / BEAT_FULL_AVERAGE_SEC)
            prevStep = 1f - exp(-window / BEAT_PREV_SEC)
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
        low1 = 0f
        low2 = 0f
        punch1 = 0f
        punch2 = 0f
        snare1 = 0f
        snare2 = 0f
        lowSum = 0f
        punchSum = 0f
        snareSum = 0f
        fullSum = 0f
        windowCount = 0
        prevLow = 0f
        prevPunch = 0f
        prevSnare = 0f
        averageLow = 0f
        averagePunch = 0f
        averageSnare = 0f
        averageFull = 0f
        warmedUp = false
        envelope = 0f
        lastHitUs = Long.MIN_VALUE / 2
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
            val mono = sum / channels
            low1 += (mono - low1) * lowPass
            low2 += (low1 - low2) * lowPass
            punch1 += (mono - punch1) * punchPass
            punch2 += (punch1 - punch2) * punchPass
            snare1 += (mono - snare1) * snarePass
            snare2 += (snare1 - snare2) * snarePass
            val punch = punch2 - low2
            val snare = snare2 - punch2
            lowSum += low2 * low2
            punchSum += punch * punch
            snareSum += snare * snare
            fullSum += mono * mono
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
        val lowRms = sqrt(lowSum / windowCount)
        val punchRms = sqrt(punchSum / windowCount)
        val snareRms = sqrt(snareSum / windowCount)
        val fullRms = sqrt(fullSum / windowCount)
        lowSum = 0f
        punchSum = 0f
        snareSum = 0f
        fullSum = 0f
        windowCount = 0
        // A seek lands mid-song: its first window sets the level rather than reading as a hit.
        if (!warmedUp) {
            prevLow = lowRms
            prevPunch = punchRms
            prevSnare = snareRms
            averageLow = lowRms
            averagePunch = punchRms
            averageSnare = snareRms
            averageFull = fullRms
            warmedUp = true
        }
        // Broadband floor keeps attenuated treble leakage from amplifying over silence.
        val broadband = max(averageFull, fullRms) * 0.25f
        val lowFlux = max(0f, lowRms - prevLow) / max(max(averageLow, broadband), BEAT_RMS_FLOOR)
        val punchFlux = max(0f, punchRms - prevPunch) / max(max(averagePunch, broadband), BEAT_RMS_FLOOR)
        val snareFlux = max(0f, snareRms - prevSnare) / max(max(averageSnare, broadband * 1.4f), BEAT_RMS_FLOOR)
        val flux = max(lowFlux, max(punchFlux * 0.9f, snareFlux * 0.6f))
        prevLow += (lowRms - prevLow) * prevStep
        prevPunch += (punchRms - prevPunch) * prevStep
        prevSnare += (snareRms - prevSnare) * prevStep
        averageLow += (lowRms - averageLow) * if (lowRms < averageLow) averageFall else averageRise
        averagePunch += (punchRms - averagePunch) * if (punchRms < averagePunch) averageFall else averageRise
        averageSnare += (snareRms - averageSnare) * if (snareRms < averageSnare) averageFall else averageRise
        averageFull += (fullRms - averageFull) * fullAverageStep
        val x = ((flux - BEAT_FLUX_DEADZONE) / BEAT_FLUX_SPAN).coerceIn(0f, 1f)
        val target = x * x * (3f - 2f * x)
        if (target > BEAT_MIN_TARGET && stampUs - lastHitUs >= BEAT_REFRACTORY_US && target > envelope) {
            envelope = target
            lastHitUs = stampUs
        } else {
            envelope *= releaseKeep
        }
        var n = written
        // The search needs rising stamps; a stream that restarts earlier without a flush starts a new ring.
        if (n > 0L && stampUs <= stamps[((n - 1) % slots).toInt()]) {
            n = 0L
            lastHitUs = Long.MIN_VALUE / 2
        }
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
