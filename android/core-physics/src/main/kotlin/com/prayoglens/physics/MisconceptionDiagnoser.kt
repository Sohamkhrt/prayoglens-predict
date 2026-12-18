package com.prayoglens.physics

import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.MassProbeAnswer
import com.prayoglens.contracts.MisconceptionCode
import com.prayoglens.contracts.PhysicsResult
import com.prayoglens.contracts.Point2D
import com.prayoglens.contracts.SketchPrediction
import com.prayoglens.contracts.SocraticPromptPayload
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.max

/**
 * Compares the student's [SketchPrediction] with the measured curve and names the gap.
 *
 * Peaks are compared as the heights (bounce) or swing amplitudes (pendulum) after release,
 * normalized so the release is 1. The decision order is:
 *
 * Bounce
 * 1. Abstained measurement → INSUFFICIENT_DATA.
 * 2. No sketch → MASS_FALL_FALLACY if the probe says heavier falls faster, else INSUFFICIENT_DATA.
 * 3. Predicted peaks barely shrink (mean ratio ≥ 0.95) → ENERGY_CONSERVATION_ASSUMED.
 * 4. Close match (curve RMSE < 0.10 or peak RMSE < 0.08) → ACCURATE_INTUITION, or MASS_FALL_FALLACY
 *    when the probe shows that belief.
 * 5. Peaks fall by equal steps (straight line fits better than a geometric decay) → LINEAR_BOUNCE_DECAY.
 * 6. Probe says heavier falls faster → MASS_FALL_FALLACY.
 * 7. Geometric shape, wrong rate: slower decay than measured → ENERGY_CONSERVATION_ASSUMED, otherwise
 *    ACCURATE_INTUITION (shape right; sketchRmse reports the size of the gap).
 *
 * Pendulum
 * 1. Abstained measurement → INSUFFICIENT_DATA.
 * 2. Release > 15° and the period is > 0.5% longer than 2π√(L/g) → LARGE_ANGLE_SHM_BREAKDOWN
 *    (the textbook formula itself breaks, whatever was sketched).
 * 3. No sketch → probe-based as for bounce.
 * 4. Close match (peak RMSE < 0.08) → ACCURATE_INTUITION (or MASS_FALL_FALLACY from the probe).
 * 5. Predicted swings keep ≥ 95% of their size while measured ones shrink → UNDAMPED_IDEAL_EXPECTATION.
 * 6. Probe → MASS_FALL_FALLACY; predicted decay slower than measured → UNDAMPED_IDEAL_EXPECTATION;
 *    otherwise ACCURATE_INTUITION.
 */
class MisconceptionDiagnoser(
    private val accurateCurveRmse: Double = 0.10,
    private val accuratePeakRmse: Double = 0.08,
) {

    /** Returns [result] with `sketchRmse` and `misconceptionCode` filled in. */
    fun diagnose(
        result: PhysicsResult,
        sketch: SketchPrediction?,
        massProbe: MassProbeAnswer? = null,
    ): PhysicsResult {
        if (result.confidenceScore < 0.5 || result.measuredCurvePoints.isEmpty()) {
            return result.copy(sketchRmse = null, misconceptionCode = MisconceptionCode.INSUFFICIENT_DATA)
        }
        val usableSketch = sketch?.takeIf {
            it.experimentType == result.experimentType &&
                (it.predictedPeaks.isNotEmpty() || it.normalizedPoints.size >= 2)
        }
        val warnings = if (sketch != null && sketch.experimentType != result.experimentType) {
            result.measurementWarnings + "Prediction was drawn for a different experiment and was ignored."
        } else {
            result.measurementWarnings
        }
        val believesMassMatters = massProbe == MassProbeAnswer.HEAVIER_FASTER
        val (code, rmse) = when (result.experimentType) {
            ExperimentType.BALL_BOUNCE -> diagnoseBounce(result, usableSketch, believesMassMatters)
            ExperimentType.DAMPED_PENDULUM -> diagnosePendulum(result, usableSketch, believesMassMatters)
        }
        return result.copy(sketchRmse = rmse, misconceptionCode = code, measurementWarnings = warnings)
    }

    /** Builds the grounded coach payload for an already diagnosed [result]. */
    fun buildSocraticPayload(result: PhysicsResult): SocraticPromptPayload = SocraticPayloadBuilder.build(result)

    // ---- Bounce ---------------------------------------------------------------------------------

    private fun diagnoseBounce(
        result: PhysicsResult,
        sketch: SketchPrediction?,
        believesMassMatters: Boolean,
    ): Pair<MisconceptionCode, Double?> {
        if (sketch == null) return probeOnly(believesMassMatters) to null

        val measuredPeaks = extractPeaks(result.measuredCurvePoints, absolute = false)
        val predictedPeaks = predictedPeaksOf(sketch, absolute = false)
        val curveRmse = curveRmse(sketch.normalizedPoints, result.measuredCurvePoints)
        val peakRmse = peakRmse(predictedPeaks, measuredPeaks)
        val rmse = curveRmse ?: peakRmse

        if (predictedPeaks.isNotEmpty() && meanRatio(predictedPeaks) >= 0.95) {
            return MisconceptionCode.ENERGY_CONSERVATION_ASSUMED to rmse
        }
        val accurate = (curveRmse != null && curveRmse < accurateCurveRmse) ||
            (curveRmse == null && peakRmse != null && peakRmse < accuratePeakRmse)
        if (accurate) {
            return (if (believesMassMatters) MisconceptionCode.MASS_FALL_FALLACY else MisconceptionCode.ACCURATE_INTUITION) to rmse
        }
        if (predictedPeaks.size >= 2 && looksLinear(listOf(1.0) + predictedPeaks)) {
            return MisconceptionCode.LINEAR_BOUNCE_DECAY to rmse
        }
        if (believesMassMatters) return MisconceptionCode.MASS_FALL_FALLACY to rmse
        val predictedRatio = if (predictedPeaks.isNotEmpty()) meanRatio(predictedPeaks) else null
        val measuredRatio = if (measuredPeaks.isNotEmpty()) meanRatio(measuredPeaks) else null
        val code = if (predictedRatio != null && measuredRatio != null && predictedRatio > measuredRatio + 0.05) {
            MisconceptionCode.ENERGY_CONSERVATION_ASSUMED
        } else {
            MisconceptionCode.ACCURATE_INTUITION
        }
        return code to rmse
    }

    // ---- Pendulum -------------------------------------------------------------------------------

    private fun diagnosePendulum(
        result: PhysicsResult,
        sketch: SketchPrediction?,
        believesMassMatters: Boolean,
    ): Pair<MisconceptionCode, Double?> {
        val measuredPeaks = extractPeaks(result.measuredCurvePoints, absolute = true)
        val predictedPeaks = sketch?.let { predictedPeaksOf(it, absolute = true) }.orEmpty()
        val rmse = if (sketch == null) null else peakRmse(predictedPeaks, measuredPeaks)

        val angle = result.releaseAngleDeg
        val measuredT = result.periodMeasuredSec
        val idealT = result.periodIdealSec
        if (angle != null && measuredT != null && idealT != null &&
            angle > PendulumPhysicsSolver.LARGE_ANGLE_DEG && measuredT / idealT > 1.005
        ) {
            return MisconceptionCode.LARGE_ANGLE_SHM_BREAKDOWN to rmse
        }
        if (sketch == null) return probeOnly(believesMassMatters) to null

        if (rmse != null && rmse < accuratePeakRmse) {
            return (if (believesMassMatters) MisconceptionCode.MASS_FALL_FALLACY else MisconceptionCode.ACCURATE_INTUITION) to rmse
        }
        val predictedKeep = keepFraction(predictedPeaks)
        val measuredKeep = keepFraction(measuredPeaks)
        if (predictedKeep != null && measuredKeep != null && predictedKeep >= 0.95 && measuredKeep < 0.95) {
            return MisconceptionCode.UNDAMPED_IDEAL_EXPECTATION to rmse
        }
        if (believesMassMatters) return MisconceptionCode.MASS_FALL_FALLACY to rmse
        val code = if (predictedKeep != null && measuredKeep != null && predictedKeep > measuredKeep + 0.05) {
            MisconceptionCode.UNDAMPED_IDEAL_EXPECTATION
        } else {
            MisconceptionCode.ACCURATE_INTUITION
        }
        return code to rmse
    }

    // ---- Shared helpers -------------------------------------------------------------------------

    private fun probeOnly(believesMassMatters: Boolean) =
        if (believesMassMatters) MisconceptionCode.MASS_FALL_FALLACY else MisconceptionCode.INSUFFICIENT_DATA

    private fun predictedPeaksOf(sketch: SketchPrediction, absolute: Boolean): List<Double> =
        if (sketch.predictedPeaks.isNotEmpty()) {
            sketch.predictedPeaks.map { abs(it.toDouble()) }
        } else {
            extractPeaks(sketch.normalizedPoints, absolute)
        }

    /** Fraction of the first predicted/measured peak that is left by the last one. */
    private fun keepFraction(peaks: List<Double>): Double? {
        if (peaks.size < 2 || peaks.first() <= 0.0) return null
        return peaks.last() / peaks.first()
    }

    private fun meanRatio(peaks: List<Double>): Double {
        val seq = listOf(1.0) + peaks
        val ratios = seq.zipWithNext { a, b -> if (a > 1e-6) b / a else 0.0 }
        return ratios.average()
    }

    /** True when equal steps (y = a + b n) explain the sequence better than y = A rⁿ. */
    private fun looksLinear(seq: List<Double>): Boolean {
        if (seq.size < 3 || seq.any { it <= 0.0 }) return seq.size >= 3 && seq.last() <= 0.05
        val x = DoubleArray(seq.size) { it.toDouble() }
        val y = seq.toDoubleArray()
        val lin = Numerics.linearFit(x, y) ?: return false
        val logFit = Numerics.linearFit(x, DoubleArray(y.size) { ln(y[it]) }) ?: return false
        var sseLin = 0.0
        var sseGeo = 0.0
        for (i in y.indices) {
            val l = lin.slope * x[i] + lin.intercept
            val g = exp(logFit.slope * x[i] + logFit.intercept)
            sseLin += (y[i] - l) * (y[i] - l)
            sseGeo += (y[i] - g) * (y[i] - g)
        }
        return lin.slope < 0.0 && sseLin < sseGeo
    }

    /** Local maxima after the release point, at least 0.03 apart in x and above 0.02. */
    internal fun extractPeaks(points: List<Point2D>, absolute: Boolean): List<Double> {
        if (points.size < 3) return emptyList()
        val sorted = points.sortedBy { it.x }
        val y = DoubleArray(sorted.size) { if (absolute) abs(sorted[it].y.toDouble()) else sorted[it].y.toDouble() }
        val peaks = mutableListOf<Pair<Float, Double>>()
        for (i in 1 until y.size - 1) {
            if (y[i] > y[i - 1] && y[i] >= y[i + 1] && y[i] > 0.02) {
                val x = sorted[i].x
                val last = peaks.lastOrNull()
                if (last != null && x - last.first < 0.03f) {
                    if (y[i] > last.second) peaks[peaks.size - 1] = x to y[i]
                } else {
                    peaks += x to y[i]
                }
            }
        }
        return peaks.map { it.second }
    }

    private fun peakRmse(predicted: List<Double>, measured: List<Double>): Double? {
        val n = minOf(predicted.size, measured.size)
        if (n == 0) return null
        return Numerics.rmse(predicted.take(n).toDoubleArray(), measured.take(n).toDoubleArray())
    }

    /** Normalized RMSE of the sketch against the measured curve, over the x range the sketch covers. */
    private fun curveRmse(sketch: List<Point2D>, measured: List<Point2D>): Double? {
        if (sketch.size < 2) return null
        val s = sketch.sortedBy { it.x }
        val xs = DoubleArray(s.size) { s[it].x.toDouble() }
        val ys = DoubleArray(s.size) { s[it].y.toDouble() }
        val covered = measured.filter { it.x >= xs.first() && it.x <= xs.last() }
        if (covered.size < max(5, measured.size / 4)) return null
        val predicted = DoubleArray(covered.size) { Numerics.interpolate(xs, ys, covered[it].x.toDouble()) }
        val actual = DoubleArray(covered.size) { covered[it].y.toDouble() }
        return Numerics.rmse(predicted, actual)
    }
}
