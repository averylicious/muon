package dev.avery.muon

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.random.Random

class DrumEarTest {
    private val rate = 44_100

    private fun silence(seconds: Float, rate: Int = this.rate) = FloatArray((seconds * rate).toInt())

    private fun FloatArray.strike(atSec: Float, rate: Int = 44_100, seconds: Float = 0.25f, wave: (Float) -> Float) {
        val from = (atSec * rate).toInt()
        for (i in 0 until (seconds * rate).toInt()) if (from + i < size) this[from + i] += wave(i.toFloat() / rate)
    }

    private fun FloatArray.kick(atSec: Float, rate: Int = 44_100) = strike(atSec, rate) { t ->
        // A pitch falling from 180 Hz to 50 Hz, with a click.
        val phase = 2.0 * PI * (50.0 * t + 130.0 * 0.03 * (1.0 - exp(-t / 0.03)))
        0.8f * exp(-t / 0.09f) * sin(phase).toFloat() + 0.2f * exp(-t / 0.003f) * sin(2.0 * PI * 3000.0 * t).toFloat()
    }

    private fun FloatArray.snare(atSec: Float, rate: Int = 44_100) {
        val noise = Random(7)
        strike(atSec, rate) { t ->
            0.35f * exp(-t / 0.07f) * (noise.nextFloat() * 2f - 1f) + 0.35f * exp(-t / 0.05f) * sin(2.0 * PI * 200.0 * t).toFloat()
        }
    }

    // Notes of a bass line, a new pitch every quarter second.
    private fun FloatArray.bassLine(rate: Int = 44_100, from: Float = 0f) {
        var at = from
        var note = 0
        while (at < size.toFloat() / rate) {
            val hz = 55.0 * 2.0.pow(intArrayOf(0, 3, 5, 7)[note++ % 4] / 12.0)
            strike(at, rate, 0.24f) { t ->
                val swell = minOf(1f, t / 0.01f) * minOf(1f, (0.24f - t) / 0.02f)
                0.3f * swell * (sin(2.0 * PI * hz * t) + 0.4 * sin(4.0 * PI * hz * t)).toFloat()
            }
            at += 0.25f
        }
    }

    // When it was surer than half of [kind], in seconds.
    private fun heard(signal: FloatArray, kind: Int, rate: Int = this.rate, ear: DrumEar = DrumEar()): List<Float> {
        ear.configure(rate)
        val hop = rate / 100
        val frames = ArrayList<Pair<Float, Float>>()
        signal.forEachIndexed { i, v ->
            if (ear.hear(v)) frames += (i + 1 - ear.halfWindow - ear.behind * hop).toFloat() / rate to ear.heard[kind]
        }
        return (2 until frames.size - 2).filter { i ->
            frames[i].second > 0.5f && (i - 2..i + 2).all { frames[it].second <= frames[i].second }
        }.map { frames[it].first }
    }

    private fun assertAt(expected: List<Float>, heard: List<Float>, what: String) {
        for (at in expected) assertTrue("$what at $at s, heard at $heard", heard.any { abs(it - at) < 0.035f })
        // Its first notes come with nothing before them to compare with.
        assertTrue("$what heard at $heard", heard.count { it > 0.5f } <= expected.size + 1)
    }

    @Test fun kicksAndSnaresOverABassLineAreToldApart() {
        val kicks = List(8) { 1f + it }
        val snares = List(8) { 1.5f + it }
        val song = silence(9.5f).apply {
            bassLine()
            kicks.forEach { kick(it) }
            snares.forEach { snare(it) }
        }
        assertAt(kicks, heard(song, DrumEar.KICK), "kick")
        // A kick has a snare's click, which the listener leaves to the kick.
        assertAt(snares, heard(song, DrumEar.SNARE).filter { at -> kicks.none { abs(it - at) < 0.035f } }, "snare")
    }

    @Test fun aBassLineAloneHasNoKicks() {
        val heard = heard(silence(8f).apply { bassLine() }, DrumEar.KICK)
        assertTrue("$heard", heard.count { it > 1f } <= 1)
    }

    @Test fun loudnessAndSampleRateMakeNoDifference() {
        fun song(rate: Int, gain: Float) = silence(5.5f, rate).apply {
            bassLine(rate)
            for (beat in 1..4) kick(beat.toFloat(), rate)
            for (i in indices) this[i] *= gain
        }
        for ((rate, gain) in listOf(44_100 to 0.05f, 48_000 to 1f, 96_000 to 0.5f)) {
            assertAt(listOf(1f, 2f, 3f, 4f), heard(song(rate, gain), DrumEar.KICK, rate), "$rate Hz at $gain, kick")
        }
    }

    @Test fun silenceHasNoDrums() {
        for (kind in 0 until DrumEar.KINDS) assertEquals(emptyList<Float>(), heard(silence(3f), kind))
    }

    @Test fun clearingForgetsWhatCameBefore() {
        val song = silence(3f).apply { bassLine(); kick(1f); kick(2f) }
        val ear = DrumEar()
        val fresh = heard(song, DrumEar.KICK, ear = ear)
        repeat(12_345) { ear.hear(0.5f) }
        assertEquals(fresh, heard(song, DrumEar.KICK, ear = ear))
    }
}
