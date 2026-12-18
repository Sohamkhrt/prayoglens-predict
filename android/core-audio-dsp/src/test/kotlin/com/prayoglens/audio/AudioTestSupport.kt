package com.prayoglens.audio

import com.prayoglens.contracts.ContractJson
import com.prayoglens.contracts.TrajectoryFixture
import java.io.File
import java.util.Random
import kotlin.math.PI
import kotlin.math.exp
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

object AudioTestSupport {

    private val fixtures = File(requireNotNull(System.getProperty("prayog.fixtures")))

    val wav: PcmAudio by lazy { WavReader.read(File(fixtures, "bounce_pingpong_tile.wav")) }

    val truthImpacts: List<Double> by lazy {
        ContractJson.decodeFromString(
            TrajectoryFixture.serializer(),
            File(fixtures, "bounce_pingpong_trajectory.json").readText(),
        ).groundTruth.impactTimesSec
    }

    /** Signal builder for synthetic scenes at 48 kHz. */
    class Scene(durationSec: Double, val sampleRate: Int = 48_000) {
        val samples = FloatArray((durationSec * sampleRate).toInt())

        fun noise(rmsDbfs: Double, seed: Long): Scene {
            val rng = Random(seed)
            val g = 10.0.pow(rmsDbfs / 20.0)
            for (i in samples.indices) samples[i] += (rng.nextGaussian() * g).toFloat()
            return this
        }

        fun tone(hz: Double, peak: Double, from: Double = 0.0, to: Double = samples.size.toDouble() / sampleRate): Scene {
            val a = (from * sampleRate).toInt()
            val b = minOf(samples.size, (to * sampleRate).toInt())
            for (i in a until b) samples[i] += (peak * sin(2 * PI * hz * i / sampleRate)).toFloat()
            return this
        }

        /** Speech-like burst: harmonics of [f0] up to ~500 Hz, smooth 30 ms attack. */
        fun voiceBurst(f0: Double, peak: Double, from: Double, to: Double): Scene {
            val a = (from * sampleRate).toInt()
            val b = minOf(samples.size, (to * sampleRate).toInt())
            val attack = (0.03 * sampleRate).toInt()
            for (i in a until b) {
                val env = minOf(1.0, (i - a).toDouble() / attack, (b - i).toDouble() / attack)
                var v = 0.0
                var h = 1
                while (f0 * h <= 500.0) { v += sin(2 * PI * f0 * h * i / sampleRate) / h; h++ }
                samples[i] += (peak * env * v / 1.6).toFloat()
            }
            return this
        }

        /** Ping-pong style click (decaying 2.4/4.1/6.3 kHz partials) at [t] with peak [amp]. */
        fun click(t: Double, amp: Double): Scene {
            val start = (t * sampleRate).toInt()
            val n = (0.012 * sampleRate).toInt()
            val raw = DoubleArray(n) { k ->
                val tt = k.toDouble() / sampleRate
                exp(-tt / 0.004) * sin(2 * PI * 2400 * tt) +
                    0.6 * exp(-tt / 0.003) * sin(2 * PI * 4100 * tt) +
                    0.35 * exp(-tt / 0.002) * sin(2 * PI * 6300 * tt)
            }
            val peak = raw.maxOf { kotlin.math.abs(it) }
            for (k in 0 until n) if (start + k < samples.size) samples[start + k] += (amp * raw[k] / peak).toFloat()
            return this
        }
    }

    /** Ideal bounce impact times (release at [releaseT]). */
    fun bounceTrain(e: Double, dropM: Double, n: Int, releaseT: Double = 0.3, g: Double = 9.81): List<Double> {
        val fall = sqrt(2 * dropM / g)
        val out = mutableListOf(releaseT + fall)
        for (k in 1 until n) out += out.last() + 2 * e.pow(k) * fall
        return out
    }
}
