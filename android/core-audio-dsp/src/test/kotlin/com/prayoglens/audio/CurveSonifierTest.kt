package com.prayoglens.audio

import com.prayoglens.contracts.Point2D
import org.junit.jupiter.api.Assertions.assertArrayEquals
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.sqrt

class CurveSonifierTest {

    private val cfg = SonifierConfig(durationSec = 2.0)
    private val son = CurveSonifier(cfg)
    private val sr = cfg.sampleRate

    private fun flat(y: Float) = listOf(Point2D(0f, y), Point2D(1f, y))

    private fun channel(stereo: FloatArray, ch: Int) = FloatArray(stereo.size / 2) { stereo[2 * it + ch] }

    /** Fundamental estimate from upward zero crossings in [from, to) seconds. */
    private fun frequency(x: FloatArray, from: Double, to: Double): Double {
        val a = (from * sr).toInt()
        val b = (to * sr).toInt()
        val ups = (a + 1 until b).filter { x[it - 1] < 0f && x[it] >= 0f }
        return (ups.size - 1) / ((ups.last() - ups.first()).toDouble() / sr)
    }

    private fun rms(x: FloatArray, from: Double, to: Double): Double {
        val a = (from * sr).toInt()
        val b = (to * sr).toInt()
        return sqrt((a until b).sumOf { x[it].toDouble() * x[it] } / (b - a))
    }

    @Test
    fun outputIsInterleavedStereoOfTheRequestedLength() {
        val out = son.render(flat(0.5f), flat(0.5f))
        assertEquals((2.0 * sr).toInt() * 2, out.size)
    }

    @Test
    fun pitchMapsHeightLogarithmicallyAcrossTwoOctaves() {
        assertEquals(220.0, son.pitchFor(0.0, signed = false), 1e-9)
        assertEquals(440.0, son.pitchFor(0.5, signed = false), 1e-9)
        assertEquals(880.0, son.pitchFor(1.0, signed = false), 1e-9)
        assertEquals(440.0, son.pitchFor(0.0, signed = true), 1e-9) // pendulum rest sits mid-range
    }

    @Test
    fun leftEarFollowsPredictionRightEarFollowsMeasurement() {
        val out = son.render(predicted = flat(0f), measured = flat(1f))
        assertEquals(220.0, frequency(channel(out, 0), 0.2, 1.8), 220.0 * 0.02)
        assertEquals(880.0, frequency(channel(out, 1), 0.2, 1.8), 880.0 * 0.02)
    }

    @Test
    fun pitchGlidesWithTheCurve() {
        val ramp = listOf(Point2D(0f, 0f), Point2D(1f, 1f))
        val left = channel(son.render(ramp, ramp), 0)
        val early = frequency(left, 0.05, 0.25)
        val late = frequency(left, 1.75, 1.95)
        assertTrue(late > early * 3.0, "early $early late $late")
    }

    @Test
    fun noPredictionLeavesLeftEarSilent() {
        val out = son.render(predicted = emptyList(), measured = flat(0.5f))
        assertTrue(channel(out, 0).all { it == 0f })
        assertTrue(rms(channel(out, 1), 0.2, 1.8) > 0.05)
    }

    @Test
    fun neverExceedsTheCeilingEvenWhenOverdriven() {
        val loud = CurveSonifier(cfg.copy(voiceAmplitude = 3.0, clickAmplitude = 5.0))
        val clicks = (0 until 40).map { it / 40f }
        val out = loud.render(flat(1f), flat(1f), impactX = clicks)
        assertTrue(out.all { abs(it) <= 0.95f }, "peak ${out.maxOf { abs(it) }}")
        val normal = son.render(flat(1f), flat(0f), impactX = clicks)
        assertTrue(normal.all { abs(it) <= 0.95f })
    }

    @Test
    fun impactClicksLandOnTheRightEarAtTheImpacts() {
        val measured = (0..400).map { i ->
            val x = i / 400f
            Point2D(x, abs(kotlin.math.sin(x * 3 * Math.PI)).toFloat().pow(1f)) // floor touches at x = 1/3, 2/3
        }
        val out = son.render(predicted = emptyList(), measured = measured)
        val noClicks = son.render(predicted = emptyList(), measured = measured, impactX = emptyList())
        // The click layer alone = auto-detected render minus the click-free render.
        val clickLayer = FloatArray(out.size / 2) { out[2 * it + 1] - noClicks[2 * it + 1] }
        for (x in listOf(1.0 / 3, 2.0 / 3)) {
            val t = 2.0 * x // 2-second clip
            // Floor touch is the nearest curve sample (grid step 1/400 → ±2.5 ms in time).
            assertTrue(rms(clickLayer, t - 0.004, t + 0.004) > 0.05, "no click at x=$x")
        }
        assertEquals(0.0, rms(clickLayer, 0.9, 1.1), 1e-9) // mid-arc: nothing
        assertTrue(channel(out, 0).all { it == 0f })
    }

    @Test
    fun divergenceTremoloOnlyWhenIntuitionAndNatureSeparate() {
        assertEquals(0.0, son.divergenceDepth(440.0, 440.0))
        assertEquals(0.0, son.divergenceDepth(440.0, 440.0 * 2.0.pow(0.5 / 12)))
        assertEquals(CurveSonifier.MAX_TREMOLO_DEPTH, son.divergenceDepth(220.0, 880.0), 1e-9)
        val same = channel(son.render(flat(0.5f), flat(0.5f)), 1)
        val apart = channel(son.render(flat(0f), flat(1f)), 1)
        fun envelopeSpread(x: FloatArray): Double {
            val blocks = (4 until 36).map { rms(x, it * 0.05, it * 0.05 + 0.02) }
            return blocks.max() / blocks.min()
        }
        assertTrue(envelopeSpread(same) < 1.1, "steady when matched: ${envelopeSpread(same)}")
        assertTrue(envelopeSpread(apart) > 1.3, "wobbles when apart: ${envelopeSpread(apart)}")
    }

    @Test
    fun pendulumCurvesStayInRange() {
        val swing = (0..200).map { Point2D(it / 200f, kotlin.math.cos(it / 200.0 * 10 * Math.PI).toFloat()) }
        val out = son.render(swing, swing)
        assertTrue(out.all { it.isFinite() && abs(it) <= 0.95f })
        assertTrue(rms(channel(out, 0), 0.2, 1.8) > 0.05)
    }

    @Test
    fun deterministicAndConvertsToPcm16Safely() {
        val a = son.render(flat(0.3f), flat(0.7f))
        val b = son.render(flat(0.3f), flat(0.7f))
        assertArrayEquals(a, b)
        val pcm = CurveSonifier.toPcm16(floatArrayOf(-2f, -1f, 0f, 0.95f, 1f, 2f))
        assertArrayEquals(shortArrayOf(-32767, -32767, 0, 31129, 32767, 32767), pcm)
    }

    @Test
    fun emptyCurvesRenderSilence() {
        assertTrue(son.render(emptyList(), emptyList()).all { it == 0f })
    }
}
