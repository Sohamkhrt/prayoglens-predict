package com.prayoglens.audio

import com.prayoglens.contracts.Point2D
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

data class SonifierConfig(
    val sampleRate: Int = 44_100,
    val durationSec: Double = 4.0,
    val minHz: Double = 220.0,
    val maxHz: Double = 880.0,
    /** Per-voice level before mixing. */
    val voiceAmplitude: Double = 0.35,
    val clickAmplitude: Double = 0.45,
    val fadeSec: Double = 0.02,
    /** Hard ceiling for every output sample. */
    val ceiling: Double = 0.95,
)

/**
 * Accessible stereo replay of "Your Intuition vs. Nature" for students who cannot see the graph.
 *
 * - LEFT: warm triangle wave whose pitch follows the student's predicted curve.
 * - RIGHT: crisp harmonic tone (1 + ½·2f + ¼·3f partials) following the measured curve, with a
 *   sharp click at every measured impact.
 * - Pitch is logarithmic in height: f = minHz · (maxHz/minHz)^y, so 0 → 220 Hz and 1 → 880 Hz (two octaves).
 *   Pendulum curves (y in −1..1) are mapped through (y + 1)/2 so rest sits mid-range.
 * - When the two pitches separate, a tremolo fades in on both ears; it gets deeper and faster as
 *   the gap grows (up to 35% depth, 4–8 Hz), so divergence is audible even in mono.
 *
 * Pure Kotlin; [CurveSonifierPlayer] plays the result on Android. Output is interleaved stereo
 * float PCM (L, R, L, R, ...), deterministic for identical input, and never exceeds [SonifierConfig.ceiling].
 */
class CurveSonifier(val config: SonifierConfig = SonifierConfig()) {

    /**
     * @param predicted student's curve; empty means no prediction (left ear stays silent).
     * @param measured measured curve.
     * @param impactX x positions (0..1) for impact clicks; when null they are found as floor
     *        touches (local minima below 0.03) of a non-negative measured curve.
     */
    fun render(predicted: List<Point2D>, measured: List<Point2D>, impactX: List<Float>? = null): FloatArray {
        val frames = max(1, (config.durationSec * config.sampleRate).roundToInt())
        val out = FloatArray(frames * 2)
        if (measured.isEmpty() && predicted.isEmpty()) return out

        val signed = (predicted + measured).any { it.y < 0f }
        val pred = Curve.of(predicted)
        val meas = Curve.of(measured)
        val clicks = (impactX ?: if (signed) emptyList() else floorTouches(measured))
            .map { (it.coerceIn(0f, 1f) * (frames - 1)).roundToInt() }
            .sorted()

        val sr = config.sampleRate.toDouble()
        var phaseL = 0.0
        var phaseR = 0.0
        var phaseTrem = 0.0
        val fadeFrames = max(1, (config.fadeSec * sr).roundToInt())
        val clickLen = (0.006 * sr).roundToInt()
        var nextClick = 0

        for (i in 0 until frames) {
            val x = if (frames == 1) 0.0 else i.toDouble() / (frames - 1)
            val fPred = pred?.let { pitchFor(it.at(x), signed) }
            val fMeas = meas?.let { pitchFor(it.at(x), signed) }

            var left = 0.0
            if (fPred != null) {
                phaseL = (phaseL + fPred / sr) % 1.0
                left = triangle(phaseL) * config.voiceAmplitude
            }
            var right = 0.0
            if (fMeas != null) {
                phaseR = (phaseR + fMeas / sr) % 1.0
                val p = 2.0 * PI * phaseR
                right = (sin(p) + 0.5 * sin(2 * p) + 0.25 * sin(3 * p)) / 1.75 * config.voiceAmplitude
            }

            // Divergence tremolo.
            if (fPred != null && fMeas != null) {
                val depth = divergenceDepth(fPred, fMeas)
                if (depth > 0.0) {
                    val rate = 4.0 + 4.0 * (depth / MAX_TREMOLO_DEPTH)
                    phaseTrem = (phaseTrem + rate / sr) % 1.0
                    val gain = 1.0 - depth * (0.5 + 0.5 * sin(2.0 * PI * phaseTrem))
                    left *= gain
                    right *= gain
                }
            }

            // Impact clicks on the right (measured) ear.
            while (nextClick < clicks.size && clicks[nextClick] + clickLen < i) nextClick++
            for (c in nextClick until clicks.size) {
                val start = clicks[c]
                if (start > i) break
                val t = (i - start) / sr
                right += config.clickAmplitude * exp(-t / 0.0015) * sin(2.0 * PI * 3000.0 * t)
            }

            val fade = min(1.0, min(i, frames - 1 - i).toDouble() / fadeFrames)
            out[2 * i] = (left * fade).toFloat()
            out[2 * i + 1] = (right * fade).toFloat()
        }

        // Guarantee the ceiling without changing the relative mix.
        var peak = 0f
        for (v in out) peak = max(peak, abs(v))
        if (peak > config.ceiling) {
            val g = (config.ceiling / peak).toFloat()
            for (k in out.indices) out[k] *= g
        }
        return out
    }

    /** Log pitch mapping; [signed] curves use (y + 1)/2. */
    fun pitchFor(y: Double, signed: Boolean): Double {
        val u = (if (signed) (y + 1.0) / 2.0 else y).coerceIn(0.0, 1.0)
        return config.minHz * (config.maxHz / config.minHz).pow(u)
    }

    /** Tremolo depth 0..[MAX_TREMOLO_DEPTH]: none within a semitone, full at a two-octave gap. */
    fun divergenceDepth(fA: Double, fB: Double): Double {
        val semitones = abs(12.0 * ln(fA / fB) / ln(2.0))
        if (semitones <= 1.0) return 0.0
        return MAX_TREMOLO_DEPTH * min(1.0, (semitones - 1.0) / 23.0)
    }

    private fun triangle(phase: Double): Double = 1.0 - 4.0 * abs(phase - 0.5)

    private fun floorTouches(points: List<Point2D>): List<Float> {
        val s = points.sortedBy { it.x }
        val out = mutableListOf<Float>()
        for (i in 1 until s.size - 1) {
            if (s[i].y < 0.03f && s[i].y <= s[i - 1].y && s[i].y < s[i + 1].y) out += s[i].x
        }
        return out
    }

    /** Piecewise-linear lookup over a curve sorted by x. */
    private class Curve(private val xs: DoubleArray, private val ys: DoubleArray) {
        fun at(x: Double): Double {
            if (x <= xs.first()) return ys.first()
            if (x >= xs.last()) return ys.last()
            var lo = 0
            var hi = xs.size - 1
            while (hi - lo > 1) {
                val mid = (lo + hi) ushr 1
                if (xs[mid] <= x) lo = mid else hi = mid
            }
            val span = xs[hi] - xs[lo]
            return if (span <= 0.0) ys[lo] else ys[lo] + (ys[hi] - ys[lo]) * (x - xs[lo]) / span
        }

        companion object {
            fun of(points: List<Point2D>): Curve? {
                val valid = points.filter { it.x.isFinite() && it.y.isFinite() }.sortedBy { it.x }
                if (valid.isEmpty()) return null
                return Curve(
                    DoubleArray(valid.size) { valid[it].x.toDouble() },
                    DoubleArray(valid.size) { valid[it].y.toDouble() },
                )
            }
        }
    }

    companion object {
        const val MAX_TREMOLO_DEPTH: Double = 0.35

        /** Interleaved float PCM → interleaved 16-bit PCM. */
        fun toPcm16(samples: FloatArray): ShortArray =
            ShortArray(samples.size) { (samples[it].coerceIn(-1f, 1f) * 32767f).roundToInt().toShort() }
    }
}
