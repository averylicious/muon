package dev.avery.muon

import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.audio.TeeAudioProcessor
import java.nio.ByteBuffer
import java.util.concurrent.atomic.AtomicInteger
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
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
// Short enough that each kick visibly breathes back to rest before the next one at 140-160 BPM.
internal const val BEAT_RELEASE_SEC = 0.18f
// RMS floor (full scale 1) below which nothing counts as a hit, so near-silence never pulses.
private const val BEAT_RMS_FLOOR = 0.008f
// Wide proportional flux span so ghost notes land around 0.3-0.5 and big kicks reach 1.0.
private const val BEAT_FLUX_DEADZONE = 0.26f
private const val BEAT_FLUX_SPAN = 1.05f
private const val BEAT_MIN_TARGET = 0.14f
private const val BEAT_REFRACTORY_US = 95_000L
// Macro intensity: 400 ms RMS compared in dB against a slowly adapting track peak ceiling.
private const val MACRO_RMS_SEC = 0.40f
private const val MACRO_ATTACK_SEC = 0.65f
private const val MACRO_RELEASE_SEC = 2.40f
private const val MACRO_REF_START_FULL_DB = -9.0f
private const val MACRO_REF_START_LOW_DB = -12.0f
private const val MACRO_REF_FLOOR_FULL_DB = -18.0f
private const val MACRO_REF_FLOOR_LOW_DB = -22.0f
private const val MACRO_REF_INIT_HOLD_SEC = 10f
private const val MACRO_REF_PEAK_HOLD_SEC = 25f
private const val MACRO_REF_FALL_DB_PER_SEC = 0.35f
// Smoothed onset-rate window (~2.4 s) so slow ballads stay calm while fast ramps and EDM drops accelerate.
private const val ACTIVITY_DECAY_SEC = 2.40f
// The sink reports where playback is every 10-15 ms while playing; a position that stops moving (a pause,
// a stall) is extrapolated this far and then the pulse releases from there.
internal const val BEAT_HEARD_COAST_US = 100_000L
// What is drawn now reaches the screen a frame or two later, so the pulse is read that far ahead.
internal const val BEAT_DISPLAY_LEAD_US = 35_000L

private fun toDb(rms: Float): Float = 20f * log10(max(rms, 1e-6f))

/**
 * Proportional kick onsets ([pulseAtUs]) and slow dB intensity ([macroAtUs]), 0..1, from little-endian PCM.
 * [pulseAtUs] and [macroAtUs] may be called from any thread; everything else runs on one.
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
    private var windowSec = BEAT_WINDOW_SEC
    private var averageFall = 0f
    private var averageRise = 0f
    private var fullAverageStep = 0f
    private var prevStep = 0f
    private var releaseKeep = 0f
    private var macroRmsStep = 0f
    private var macroAttackStep = 0f
    private var macroReleaseStep = 0f
    private var activityKeep = 0f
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
    private var fullSqAvg = 0f
    private var lowSqAvg = 0f
    private var refFullDb = MACRO_REF_START_FULL_DB
    private var refLowDb = MACRO_REF_START_LOW_DB
    private var holdFullSec = MACRO_REF_INIT_HOLD_SEC
    private var holdLowSec = MACRO_REF_INIT_HOLD_SEC
    private var macroLevel = 0f
    private var activitySum = 0f
    private var warmedUp = false
    private var envelope = 0f
    private var lastHitUs = Long.MIN_VALUE / 2
    private var startUs = C.TIME_UNSET
    private var frames = 0L
    @Volatile private var gainOffsetDb = 0f
    private val stamps = LongArray(slots)
    private val pulses = FloatArray(slots)
    private val macros = FloatArray(slots)
    private val activities = FloatArray(slots)
    // Publishes the ring: entries below it are complete.
    @Volatile private var written = 0L

    val started get() = startUs != C.TIME_UNSET

    fun setGainOffsetDb(db: Float) {
        gainOffsetDb = if (db.isFinite()) db.coerceIn(-24f, 24f) else 0f
    }

    /**
     * A new format: forgets fast levels but keeps the ring.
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
            windowSec = window
            averageFall = 1f - exp(-window / BEAT_AVERAGE_FALL_SEC)
            averageRise = 1f - exp(-window / BEAT_AVERAGE_RISE_SEC)
            fullAverageStep = 1f - exp(-window / BEAT_FULL_AVERAGE_SEC)
            prevStep = 1f - exp(-window / BEAT_PREV_SEC)
            releaseKeep = exp(-window / BEAT_RELEASE_SEC)
            macroRmsStep = 1f - exp(-window / MACRO_RMS_SEC)
            macroAttackStep = 1f - exp(-window / MACRO_ATTACK_SEC)
            macroReleaseStep = 1f - exp(-window / MACRO_RELEASE_SEC)
            activityKeep = exp(-window / ACTIVITY_DECAY_SEC)
        }
        forgetFastLevels()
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

    /**
     * Forgets the filter, fast levels and ring, keeping the stream position. Keeps the track's macro dB
     * ceiling unless [resetMacro] is true (a new track), so seeking back to a quiet verse stays calm.
     */
    fun clear(resetMacro: Boolean = false) {
        forgetFastLevels()
        if (resetMacro) resetMacroState()
        written = 0L
    }

    /** Resets the adaptive dB reference and macro intensity for a new track (including gapless transitions). */
    fun resetMacroState() {
        refFullDb = MACRO_REF_START_FULL_DB
        refLowDb = MACRO_REF_START_LOW_DB
        holdFullSec = MACRO_REF_INIT_HOLD_SEC
        holdLowSec = MACRO_REF_INIT_HOLD_SEC
        macroLevel = 0f
        activitySum = 0f
    }

    private fun forgetFastLevels() {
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
        fullSqAvg = 0f
        lowSqAvg = 0f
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
        val fullMs = fullSum / windowCount
        val lowMs = lowSum / windowCount
        val lowRms = sqrt(lowMs)
        val punchRms = sqrt(punchSum / windowCount)
        val snareRms = sqrt(snareSum / windowCount)
        val fullRms = sqrt(fullMs)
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
            fullSqAvg = fullMs
            lowSqAvg = lowMs
            warmedUp = true
        }
        val gainDb = gainOffsetDb
        fullSqAvg += (fullMs - fullSqAvg) * macroRmsStep
        lowSqAvg += (lowMs - lowSqAvg) * macroRmsStep
        val fullDb = toDb(sqrt(fullSqAvg)) + gainDb
        val lowDb = toDb(sqrt(lowSqAvg)) + gainDb
        if (fullDb >= refFullDb) {
            refFullDb = fullDb
            holdFullSec = MACRO_REF_PEAK_HOLD_SEC
        } else if (holdFullSec > 0f) {
            holdFullSec -= windowSec
        } else {
            refFullDb = max(MACRO_REF_FLOOR_FULL_DB, refFullDb - MACRO_REF_FALL_DB_PER_SEC * windowSec)
        }
        if (lowDb >= refLowDb) {
            refLowDb = lowDb
            holdLowSec = MACRO_REF_PEAK_HOLD_SEC
        } else if (holdLowSec > 0f) {
            holdLowSec -= windowSec
        } else {
            refLowDb = max(MACRO_REF_FLOOR_LOW_DB, refLowDb - MACRO_REF_FALL_DB_PER_SEC * windowSec)
        }
        val mFull = ((fullDb - (refFullDb - 10.5f)) / 10.0f).coerceIn(0f, 1f)
        val mLow = ((lowDb - (refLowDb - 11.5f)) / 10.5f).coerceIn(0f, 1f)
        val macroRaw = (0.50f * mFull + 0.50f * mLow).pow(1.35f)
        macroLevel += (macroRaw - macroLevel) * if (macroRaw > macroLevel) macroAttackStep else macroReleaseStep

        // Broadband floor keeps attenuated treble leakage from amplifying over silence.
        val broadband = max(averageFull, fullRms) * 0.25f
        val lowFlux = max(0f, lowRms - prevLow) / max(max(averageLow, broadband), BEAT_RMS_FLOOR)
        val punchFlux = max(0f, punchRms - prevPunch) / max(max(averagePunch, broadband), BEAT_RMS_FLOOR)
        val snareFlux = max(0f, snareRms - prevSnare) / max(max(averageSnare, broadband * 1.4f), BEAT_RMS_FLOOR)
        val flux = max(lowFlux, max(punchFlux * 0.88f, snareFlux * 0.55f))
        prevLow += (lowRms - prevLow) * prevStep
        prevPunch += (punchRms - prevPunch) * prevStep
        prevSnare += (snareRms - prevSnare) * prevStep
        averageLow += (lowRms - averageLow) * if (lowRms < averageLow) averageFall else averageRise
        averagePunch += (punchRms - averagePunch) * if (punchRms < averagePunch) averageFall else averageRise
        averageSnare += (snareRms - averageSnare) * if (snareRms < averageSnare) averageFall else averageRise
        averageFull += (fullRms - averageFull) * fullAverageStep

        // Instant loudness lets a loud kick right out of silence hit cleanly while whisper passages stay hushed.
        val instDb = toDb(max(fullRms, lowRms)) + gainDb
        val instPresence = ((instDb - (refFullDb - 17.0f)) / 9.0f).coerceIn(0f, 1f)
        val gate = 0.15f + 0.85f * max(macroLevel, instPresence)
        val x = ((flux - BEAT_FLUX_DEADZONE) / BEAT_FLUX_SPAN).coerceIn(0f, 1f)
        val target = x * x * (3f - 2f * x) * gate
        activitySum *= activityKeep
        if (target > BEAT_MIN_TARGET && stampUs - lastHitUs >= BEAT_REFRACTORY_US && target > envelope) {
            envelope = target
            lastHitUs = stampUs
            activitySum += 0.45f + 0.55f * target
        } else {
            envelope *= releaseKeep
        }
        val activity = ((activitySum - 0.8f) / 6.5f).coerceIn(0f, 1f)
        var n = written
        // The search needs rising stamps; a stream that restarts earlier without a flush starts a new ring.
        if (n > 0L && stampUs <= stamps[((n - 1) % slots).toInt()]) {
            n = 0L
            lastHitUs = Long.MIN_VALUE / 2
        }
        val i = (n % slots).toInt()
        stamps[i] = stampUs
        pulses[i] = envelope
        macros[i] = macroLevel
        activities[i] = activity
        written = n + 1
    }

    /**
     * The pulse at [streamUs], interpolated between windows. Before the oldest kept window it is 0; past
     * the newest it decays as a released hit would.
     */
    fun pulseAtUs(streamUs: Long): Float = sampleRing(streamUs, pulses, decayPastEnd = true)

    /**
     * Slow song intensity (0..1) at [streamUs], synced to the same heard clock as [pulseAtUs]. Holds its
     * latest value past the newest window rather than decaying between audio bursts.
     */
    fun macroAtUs(streamUs: Long): Float = sampleRing(streamUs, macros, decayPastEnd = false)

    /** Rhythmic onset density (0..1) at [streamUs], distinguishing slow ballads from fast ramps and drops. */
    fun activityAtUs(streamUs: Long): Float = sampleRing(streamUs, activities, decayPastEnd = false)

    private fun sampleRing(streamUs: Long, values: FloatArray, decayPastEnd: Boolean): Float {
        val n = written
        if (n == 0L) return 0f
        // One slot short of the ring, as the writer may be refilling the oldest.
        val oldest = max(0L, n - slots + 1)
        var k = n - 1
        while (k >= oldest && stamps[(k % slots).toInt()] > streamUs) k--
        if (k < oldest) return 0f
        val i = (k % slots).toInt()
        val value = if (k == n - 1) {
            if (decayPastEnd) values[i] * exp(-(streamUs - stamps[i]) / 1e6f / BEAT_RELEASE_SEC) else values[i]
        } else {
            val j = ((k + 1) % slots).toInt()
            val span = stamps[j] - stamps[i]
            if (span <= 0L) values[i] else values[i] + (values[j] - values[i]) * ((streamUs - stamps[i]).toFloat() / span)
        }
        // Cleared or lapped while reading: what was read may be torn.
        val now = written
        return if (now < n || now - k >= slots) 0f else value
    }
}

/**
 * Beat punch and intensity tapped from the player's PCM: no recording permission and no Visualizer.
 * While nothing observes, [audioSink] only counts frames.
 */
@androidx.annotation.OptIn(UnstableApi::class)
internal object PlaybackBeat {
    private val observers = AtomicInteger()
    private val tracker = BassBeatTracker()
    // Set when observing starts, so a level learnt before a long gap is not compared against.
    @Volatile private var stale = false
    @Volatile private var resetMacroPending = false
    @Volatile private var currentTrackId: String? = null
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
            if (resetMacroPending) {
                resetMacroPending = false
                tracker.resetMacroState()
            }
            tracker.startAt(inputUs)
        }

        override fun handleBuffer(buffer: ByteBuffer) {
            if (observers.get() == 0) return tracker.skip(buffer)
            if (resetMacroPending) {
                resetMacroPending = false
                tracker.resetMacroState()
            }
            if (stale) {
                stale = false
                tracker.clear(resetMacro = false)
            }
            tracker.process(buffer)
        }
    }

    /** Resets the adaptive loudness ceiling on track changes (including gapless), never on same-track seeks. */
    fun onTrackChanged(mediaId: String?) {
        if (mediaId == currentTrackId) return
        currentTrackId = mediaId
        resetMacroPending = true
    }

    /** ReplayGain is applied downstream via player.volume, so pass the track gain in dB when known. */
    fun setReplayGainDb(gainDb: Float) {
        tracker.setGainOffsetDb(gainDb)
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
        val resetMacro = resetMacroPending
        if (resetMacro) resetMacroPending = false
        tracker.clear(resetMacro = resetMacro)
        tracker.startAt(C.TIME_UNSET)
        synchronized(heardLock) { heardUs = C.TIME_UNSET }
    }

    /**
     * [positionUs] is on the same clock as [onSinkInput], so [pulse] and [macro] track the sound leaving
     * the speaker whatever the output's latency, Bluetooth included.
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

    /**
     * 0..1, proportional kick/punch onset for the sound leaving the speaker at [nowNanos]; 0 while unobserved.
     * [aheadUs] looks further into sound already decoded but not heard yet, of which the output holds about 0.25 s.
     */
    fun pulse(nowNanos: Long = System.nanoTime(), aheadUs: Long = 0L): Float = readHeard(nowNanos, channel = 0, aheadUs)

    /** 0..1, slow musical intensity for the sound leaving the speaker at [nowNanos]; 0 while unobserved. */
    fun macro(nowNanos: Long = System.nanoTime()): Float = readHeard(nowNanos, channel = 1)

    /** 0..1, smoothed rhythmic tempo/onset density at [nowNanos]; 0 while unobserved. */
    fun activity(nowNanos: Long = System.nanoTime()): Float = readHeard(nowNanos, channel = 2)

    private fun readHeard(nowNanos: Long, channel: Int, aheadUs: Long = 0L): Float {
        if (observers.get() == 0) return 0f
        var us = C.TIME_UNSET
        var at = 0L
        synchronized(heardLock) {
            us = heardUs
            at = heardAtNanos
        }
        if (us == C.TIME_UNSET) return 0f
        val sinceUs = max(0L, (nowNanos - at) / 1000L)
        val readAt = us + min(sinceUs, BEAT_HEARD_COAST_US) + BEAT_DISPLAY_LEAD_US + aheadUs
        val value = when (channel) {
            0 -> tracker.pulseAtUs(readAt)
            1 -> tracker.macroAtUs(readAt)
            else -> tracker.activityAtUs(readAt)
        }
        val release = if (channel == 0) BEAT_RELEASE_SEC else MACRO_RELEASE_SEC
        return if (sinceUs <= BEAT_HEARD_COAST_US) value
            else value * exp(-(sinceUs - BEAT_HEARD_COAST_US) / 1e6f / release)
    }
}
