package dev.avery.muon

import java.io.DataInputStream
import java.io.InputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin

private const val EAR_HOP_SEC = 0.01f
private const val EAR_WINDOW_SEC = 2048f / 44_100f
private const val EAR_LEVEL_SEC = 3f
private const val EAR_LOWEST_HZ = 30f
private const val EAR_HIGHEST_HZ = 15_000f

/** What [DrumEar] was taught, read from `drum_ear.bin`; `tools/drum_ear/` writes it. */
internal class DrumEarWeights(input: InputStream) {
    /** One layer's depthwise [kernel] taps, [dilation] frames apart, of which the last sits [ahead] frames in the future. */
    class Layer(val kernel: Int, val dilation: Int, val ahead: Int, val taps: FloatArray, val mix: FloatArray, val bias: FloatArray)

    val bands: Int
    val width: Int
    val first: FloatArray
    val firstBias: FloatArray
    val layers: List<Layer>
    val last: FloatArray
    val lastBias: FloatArray

    init {
        DataInputStream(input.buffered()).use { data ->
            fun floats(count: Int): FloatArray {
                val scale = data.readFloat()
                return FloatArray(count) { data.readShort() * scale }
            }
            bands = data.readInt()
            width = data.readInt()
            val shapes = List(data.readInt()) { Triple(data.readInt(), data.readInt(), data.readInt()) }
            first = floats(width * bands * FIRST_KERNEL)
            firstBias = floats(width)
            layers = shapes.map { (kernel, dilation, ahead) ->
                Layer(kernel, dilation, ahead, floats(width * kernel), floats(width * width), floats(width))
            }
            last = floats(DrumEar.KINDS * width)
            lastBias = floats(DrumEar.KINDS)
        }
    }

    companion object {
        const val FIRST_KERNEL = 3

        val bundled: DrumEarWeights by lazy {
            DrumEarWeights(checkNotNull(DrumEarWeights::class.java.getResourceAsStream("/drum_ear.bin")))
        }
    }
}

/**
 * Tells kicks, snares and hats from everything else in a full mix: a small convolutional network over the last
 * second or so of a 10 ms spectrum. Allocates nothing once [configure]d. One thread only.
 */
internal class DrumEar(private val weights: DrumEarWeights = DrumEarWeights.bundled) {
    /** How sure it is of each kind, 0..1, for the frame [behind] frames before the newest. */
    val heard = FloatArray(KINDS)
    /** Frames between the newest and the one [heard] describes. */
    val behind = 1 + weights.layers.sumOf { it.ahead }

    private var hop = 0
    private var window = FloatArray(0)
    private var recent = FloatArray(0)
    private var recentAt = 0
    private var sinceFrame = 0
    private var real = FloatArray(0)
    private var imaginary = FloatArray(0)
    private var turnCos = FloatArray(0)
    private var turnSin = FloatArray(0)
    private var bandFrom = IntArray(0)
    private var bandShares = emptyArray<FloatArray>()
    private val spectrum = FloatArray(weights.bands)
    private var levelStep = 0f
    private var level = 0f
    private var frames = 0
    private val width = weights.width
    private val inputs = FloatArray(DrumEarWeights.FIRST_KERNEL * weights.bands)
    private val histories = weights.layers.map { FloatArray(((it.kernel - 1) * it.dilation + 1) * width) }
    private val at = IntArray(weights.layers.size)
    private var current = FloatArray(width)
    private var next = FloatArray(width)
    private val tapped = FloatArray(width)

    /** The window's middle lies this many samples before the newest one when a frame ends. */
    val halfWindow get() = window.size / 2

    fun configure(rate: Int) {
        hop = max(1, (rate * EAR_HOP_SEC).roundToInt())
        // The power of two nearest the length it was taught with.
        val wanted = rate * EAR_WINDOW_SEC
        var size = 64
        while (size * 1.5f < wanted) size *= 2
        if (window.size != size) {
            window = FloatArray(size) { (0.5 - 0.5 * cos(2.0 * PI * it / size)).toFloat() }
            recent = FloatArray(size)
            real = FloatArray(size)
            imaginary = FloatArray(size)
            turnCos = FloatArray(size / 2) { cos(2.0 * PI * it / size).toFloat() }
            turnSin = FloatArray(size / 2) { -sin(2.0 * PI * it / size).toFloat() }
        }
        layBands(rate, size)
        levelStep = 1f - exp(-hop.toFloat() / rate / EAR_LEVEL_SEC)
        clear()
    }

    fun clear() {
        recent.fill(0f)
        recentAt = 0
        // The first frame is due once its window is centred half a hop into the sound.
        sinceFrame = hop - hop / 2 - halfWindow
        level = 0f
        frames = 0
        inputs.fill(0f)
        histories.forEach { it.fill(0f) }
        at.fill(0)
        heard.fill(0f)
    }

    // Triangles evenly spaced on a scale that is linear under 300 Hz and logarithmic above.
    private fun layBands(rate: Int, size: Int) {
        fun place(hz: Float) = if (hz < 300f) hz / 300f else 1f + ln(hz / 300f) * 1.25f
        fun hz(place: Float) = if (place < 1f) place * 300f else 300f * exp((place - 1f) / 1.25f)
        val from = place(EAR_LOWEST_HZ)
        val step = (place(EAR_HIGHEST_HZ) - from) / (weights.bands + 1)
        val perBin = rate.toFloat() / size
        bandFrom = IntArray(weights.bands)
        bandShares = Array(weights.bands) { band ->
            val low = hz(from + band * step)
            val middle = hz(from + (band + 1) * step)
            val high = hz(from + (band + 2) * step)
            val first = min(size / 2, (low / perBin).toInt())
            val last = min(size / 2, (high / perBin).toInt() + 1)
            bandFrom[band] = first
            val shares = FloatArray(last - first + 1) {
                val at = (first + it) * perBin
                max(0f, min((at - low) / (middle - low), (high - at) / (high - middle)))
            }
            val sum = shares.sum()
            if (sum > 0f) for (i in shares.indices) shares[i] /= sum
            shares
        }
    }

    /** Takes one mono sample; true when it completed a frame and [heard] is new. */
    fun hear(sample: Float): Boolean {
        recent[recentAt] = sample
        if (++recentAt == recent.size) recentAt = 0
        if (++sinceFrame < hop) return false
        sinceFrame = 0
        listen()
        return true
    }

    private fun listen() {
        measure()
        levelOut()
        inputs.copyInto(inputs, 0, weights.bands)
        spectrum.copyInto(inputs, inputs.size - weights.bands)
        for (c in 0 until width) {
            var sum = weights.firstBias[c]
            var w = c * inputs.size
            for (value in inputs) sum += weights.first[w++] * value
            current[c] = max(0f, sum)
        }
        for ((i, layer) in weights.layers.withIndex()) through(layer, histories[i], i)
        for (kind in 0 until KINDS) {
            var sum = weights.lastBias[kind]
            for (c in 0 until width) sum += weights.last[kind * width + c] * current[c]
            heard[kind] = 1f / (1f + exp(-sum))
        }
    }

    // Loudness and gain drop out: each frame is taken against a slow average of the frames before it.
    private fun levelOut() {
        val mean = spectrum.average().toFloat()
        frames++
        if (frames == 1) level = mean
        level += (mean - level) * max(levelStep, 1f / frames)
        for (band in spectrum.indices) spectrum[band] = (spectrum[band] - level) / 3f
    }

    // Adds what the layer hears around the frame [Layer.ahead] frames back to that frame, which is passed on.
    private fun through(layer: DrumEarWeights.Layer, history: FloatArray, index: Int) {
        val frames = history.size / width
        val newest = at[index]
        current.copyInto(history, newest * width)
        at[index] = (newest + 1) % frames
        tapped.fill(0f)
        for (tap in 0 until layer.kernel) {
            var from = newest - (layer.kernel - 1 - tap) * layer.dilation
            if (from < 0) from += frames
            for (c in 0 until width) tapped[c] += layer.taps[c * layer.kernel + tap] * history[from * width + c]
        }
        var middle = newest - layer.ahead
        if (middle < 0) middle += frames
        for (c in 0 until width) {
            var sum = layer.bias[c]
            val row = c * width
            for (k in 0 until width) sum += layer.mix[row + k] * tapped[k]
            next[c] = history[middle * width + c] + max(0f, sum)
        }
        val swap = current
        current = next
        next = swap
    }

    // The log power of [recent] in each band, into [spectrum].
    private fun measure() {
        val size = window.size
        for (i in 0 until size) {
            real[i] = recent[(recentAt + i) % size] * window[i]
            imaginary[i] = 0f
        }
        transform()
        val scale = 16f / (size.toFloat() * size)
        for (band in spectrum.indices) {
            val shares = bandShares[band]
            var power = 0f
            for (i in shares.indices) {
                val bin = bandFrom[band] + i
                power += shares[i] * (real[bin] * real[bin] + imaginary[bin] * imaginary[bin])
            }
            spectrum[band] = ln(power * scale + 1e-7f)
        }
    }

    // An in-place radix-2 FFT of [real] and [imaginary].
    private fun transform() {
        val size = real.size
        var j = 0
        for (i in 1 until size) {
            var bit = size shr 1
            while (j and bit != 0) {
                j = j xor bit
                bit = bit shr 1
            }
            j = j or bit
            if (i < j) {
                val swap = real[i]
                real[i] = real[j]
                real[j] = swap
            }
        }
        var half = 1
        while (half < size) {
            val stride = size / (2 * half)
            for (start in 0 until size step 2 * half) for (k in 0 until half) {
                val cos = turnCos[k * stride]
                val sin = turnSin[k * stride]
                val a = start + k
                val b = a + half
                val re = real[b] * cos - imaginary[b] * sin
                val im = real[b] * sin + imaginary[b] * cos
                real[b] = real[a] - re
                imaginary[b] = imaginary[a] - im
                real[a] += re
                imaginary[a] += im
            }
            half *= 2
        }
    }

    companion object {
        const val KICK = 0
        const val SNARE = 1
        const val HAT = 2
        const val KINDS = 3
    }
}
