package com.prayoglens.physics

import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.MisconceptionCode
import com.prayoglens.contracts.PhysicsResult
import com.prayoglens.contracts.Point2D
import com.prayoglens.contracts.TrajectorySample
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln
import kotlin.math.sqrt

/**
 * Measurement input for one bounce run. Either source may be empty; the solver uses whatever is
 * there and says in `measurementWarnings` what it could not measure.
 *
 * @property impactTimesSec acoustic impact timestamps (any order; NaN, duplicates and echoes are cleaned).
 * @property trajectory ball-center track in image pixels (+y down); null coordinates = dropped frames.
 * @property pxPerMeter in-plane scale from calibration; required to use [trajectory].
 * @property floorYPx image y where the ball's bottom touches the floor; when null the lowest observed
 *           ball center is taken as the contact level.
 */
data class BounceInput(
    val impactTimesSec: List<Double> = emptyList(),
    val trajectory: List<TrajectorySample> = emptyList(),
    val pxPerMeter: Double? = null,
    val floorYPx: Double? = null,
    val ballDiameterM: Double = PING_PONG_DIAMETER_M,
    val fps: Double = 60.0,
)

/**
 * Deterministic bounce solver.
 *
 * - Restitution e: between impacts the flight time is Δt_n = 2 v_n / g and v_{n+1} = e v_n, so
 *   Δt_{n+1}/Δt_n = e exactly, independent of g and of any constant audio latency. e is the
 *   exponential of the slope of ln Δt_n against n (least squares over all intervals).
 * - Apex heights: h_n = g Δt_n² / 8.
 * - g: one joint least-squares fit h(t) = a τ² + b_k τ + c_k over every complete flight arc of the
 *   calibrated vision track (shared curvature a, per-arc b_k, c_k), g = -2a.
 * - energyLossPct = (1 - e²) · 100.
 *
 * The measured curve is reconstructed from the measured impact times, e and g (parabolic arcs);
 * the ideal ghost curve is a perfectly elastic ball (e = 1) under standard gravity timing.
 */
class BouncePhysicsSolver(
    private val curveResolution: Int = 240,
) {

    fun solve(input: BounceInput): PhysicsResult {
        val warnings = mutableListOf<String>()
        val audioImpacts = sanitizeImpacts(input.impactTimesSec)
        val track = VisionTrack.from(input, warnings)

        val segmentTimes = when {
            audioImpacts.size >= 2 -> audioImpacts
            track != null -> track.detectImpacts()
            else -> emptyList()
        }
        val arcFit = track?.let { fitArcs(it, segmentTimes, input.fps) }

        val audioE = if (audioImpacts.size >= 3) {
            restitutionFromDurations(intervals(audioImpacts).mapIndexed { i, d -> i to d })
        } else {
            null
        }
        val visionE = arcFit?.let { restitutionFromDurations(it.durations) }
        if (audioImpacts.size in 1..2) {
            warnings += "Only ${audioImpacts.size} bounce sound(s) detected; at least 3 are needed for timing-based restitution."
        }

        val eFit = audioE ?: visionE
        if (eFit == null) {
            warnings += "Need at least 3 bounce impacts (2 flight intervals) to measure restitution."
            return abstain(warnings)
        }
        if (audioE != null && visionE != null && abs(audioE.e - visionE.e) > 0.05) {
            warnings += "Sound timing and camera tracking disagree on restitution (%.2f vs %.2f)."
                .format(java.util.Locale.US, audioE.e, visionE.e)
        }
        val e = eFit.e
        if (!(e > 0.05 && e < 0.99)) {
            warnings += "Measured restitution %.2f is outside the physical range for a bounce (0 < e < 1); check for missed or extra impacts."
                .format(java.util.Locale.US, e)
            return abstain(warnings, confidence = 0.2)
        }

        val gMeasured = arcFit?.g
        if (gMeasured == null) {
            warnings += "g not measured (no calibrated camera track); heights use standard gravity 9.81 m/s²."
        } else if (abs(gMeasured / STANDARD_G - 1.0) > 0.15) {
            warnings += "Measured g = %.2f m/s² is far from 9.81; check the in-plane calibration."
                .format(java.util.Locale.US, gMeasured)
        }
        val gUsed = gMeasured?.takeIf { it > 0.0 } ?: STANDARD_G

        // Timeline of impacts used for heights and curves.
        val impacts = if (audioImpacts.size >= 3) audioImpacts else segmentTimes
        val flightTimes = intervals(impacts)
        val apexHeights = flightTimes.map { gUsed * it * it / 8.0 }
        val firstApex = apexHeights.firstOrNull() ?: return abstain(warnings)
        val dropHeight = track?.maxHeightBefore(impacts.first())?.takeIf { it > firstApex }
            ?: (firstApex / (e * e))

        val rSquared = arcFit?.rSquared ?: if (eFit.count >= 3) eFit.rSquared else 1.0
        var confidence = (if (flightTimes.size >= 3) 0.95 else 0.75) * rSquared.coerceIn(0.0, 1.0)
        if (gMeasured != null && abs(gMeasured / STANDARD_G - 1.0) > 0.15) confidence *= 0.6
        if (audioE != null && visionE != null && abs(audioE.e - visionE.e) > 0.05) confidence *= 0.8
        if (confidence < 0.5) {
            warnings += "Measurement is too noisy to trust (fit quality R² = %.2f).".format(java.util.Locale.US, rSquared)
            return abstain(warnings, confidence)
        }

        val (measured, ideal) = buildCurves(impacts, flightTimes, dropHeight, gUsed)
        return PhysicsResult(
            experimentType = ExperimentType.BALL_BOUNCE,
            gMeasured = gMeasured,
            restitutionE = e,
            energyLossPct = (1.0 - e * e) * 100.0,
            dampingGamma = null,
            releaseAngleDeg = null,
            periodMeasuredSec = null,
            periodIdealSec = null,
            rSquared = rSquared,
            sketchRmse = null,
            idealCurvePoints = ideal,
            measuredCurvePoints = measured,
            misconceptionCode = MisconceptionCode.INSUFFICIENT_DATA,
            confidenceScore = confidence,
            measurementWarnings = warnings,
        )
    }

    /** Apex height after each measured impact, h_n = g Δt_n² / 8 (m). Exposed for UI and tests. */
    fun apexHeights(impactTimesSec: List<Double>, g: Double = STANDARD_G): List<Double> =
        intervals(sanitizeImpacts(impactTimesSec)).map { g * it * it / 8.0 }

    // ------------------------------------------------------------------------------------------

    private data class RestitutionFit(val e: Double, val rSquared: Double, val count: Int)

    /** [durations] are (index, duration) pairs; index gaps from skipped arcs are allowed. */
    private fun restitutionFromDurations(durations: List<Pair<Int, Double>>): RestitutionFit? {
        val valid = durations.filter { it.second > 0.0 && it.second.isFinite() }
        if (valid.size < 2) return null
        val x = DoubleArray(valid.size) { valid[it].first.toDouble() }
        val y = DoubleArray(valid.size) { ln(valid[it].second) }
        val fit = Numerics.linearFit(x, y) ?: return null
        return RestitutionFit(exp(fit.slope), fit.rSquared, valid.size)
    }

    private fun intervals(impacts: List<Double>): List<Double> =
        impacts.zipWithNext { a, b -> b - a }

    private fun buildCurves(
        impacts: List<Double>,
        flights: List<Double>,
        dropHeight: Double,
        g: Double,
    ): Pair<List<Point2D>, List<Point2D>> {
        val fallTime = sqrt(2.0 * dropHeight / g)
        val tStart = impacts.first() - fallTime
        val tEnd = impacts.last()
        val idealPeriod = 2.0 * fallTime
        val n = curveResolution.coerceAtLeast(16)
        val measured = ArrayList<Point2D>(n)
        val ideal = ArrayList<Point2D>(n)
        for (i in 0 until n) {
            val x = i.toDouble() / (n - 1)
            val t = tStart + x * (tEnd - tStart)
            val hMeasured = if (t < impacts.first()) {
                val tau = t - tStart
                dropHeight - 0.5 * g * tau * tau
            } else {
                var k = impacts.indexOfLast { it <= t }.coerceAtMost(flights.size - 1)
                if (k < 0) k = 0
                val tau = t - impacts[k]
                0.5 * g * tau * (flights[k] - tau)
            }
            val hIdeal = if (t < impacts.first()) {
                val tau = t - tStart
                dropHeight - 0.5 * g * tau * tau
            } else {
                val tau = (t - impacts.first()) % idealPeriod
                0.5 * g * tau * (idealPeriod - tau)
            }
            measured += Point2D(x.toFloat(), (hMeasured / dropHeight).coerceIn(0.0, 1.0).toFloat())
            ideal += Point2D(x.toFloat(), (hIdeal / dropHeight).coerceIn(0.0, 1.0).toFloat())
        }
        return measured to ideal
    }

    private fun abstain(warnings: List<String>, confidence: Double = 0.0) = PhysicsResult(
        experimentType = ExperimentType.BALL_BOUNCE,
        gMeasured = null,
        restitutionE = null,
        energyLossPct = null,
        dampingGamma = null,
        releaseAngleDeg = null,
        periodMeasuredSec = null,
        periodIdealSec = null,
        rSquared = 0.0,
        sketchRmse = null,
        idealCurvePoints = emptyList(),
        measuredCurvePoints = emptyList(),
        misconceptionCode = MisconceptionCode.INSUFFICIENT_DATA,
        confidenceScore = confidence.coerceAtMost(0.49),
        measurementWarnings = warnings,
    )

    // ---- Vision -------------------------------------------------------------------------------

    /** Calibrated track: time (s) and ball-bottom height above the contact level (m). */
    private class VisionTrack(val t: DoubleArray, val h: DoubleArray) {

        fun maxHeightBefore(time: Double): Double? =
            t.indices.filter { t[it] < time }.maxOfOrNull { h[it] }

        /** Impacts = local minima near the contact level, merged within 80 ms. */
        fun detectImpacts(): List<Double> {
            if (h.size < 5) return emptyList()
            val maxH = h.max()
            val threshold = 0.1 * maxH + 0.01
            val candidates = mutableListOf<Int>()
            for (i in 1 until h.size - 1) {
                if (h[i] <= h[i - 1] && h[i] <= h[i + 1] && h[i] < threshold) candidates += i
            }
            val merged = mutableListOf<Int>()
            for (i in candidates) {
                val last = merged.lastOrNull()
                if (last != null && t[i] - t[last] < 0.08) {
                    if (h[i] < h[last]) merged[merged.size - 1] = i
                } else {
                    merged += i
                }
            }
            return merged.map { t[it] }
        }

        companion object {
            fun from(input: BounceInput, warnings: MutableList<String>): VisionTrack? {
                if (input.trajectory.isEmpty()) return null
                val ppm = input.pxPerMeter
                if (ppm == null || !(ppm > 0.0) || !ppm.isFinite()) {
                    warnings += "Camera track ignored: no in-plane calibration (pixels per meter)."
                    return null
                }
                val valid = input.trajectory
                    .filter { s -> s.xPx?.isFinite() == true && s.yPx?.isFinite() == true && s.tSec.isFinite() }
                    .sortedBy { it.tSec }
                val dropped = input.trajectory.size - valid.size
                if (dropped > 0) warnings += "$dropped camera frame(s) were dropped or blurred and were skipped."
                if (valid.size < 10) {
                    warnings += "Camera track too short to use (${valid.size} usable frames)."
                    return null
                }
                val radius = input.ballDiameterM / 2.0
                val floor = input.floorYPx
                val heights = if (floor != null && floor.isFinite()) {
                    DoubleArray(valid.size) { (floor - valid[it].yPx!!) / ppm - radius }
                } else {
                    val lowest = valid.maxOf { it.yPx!! }
                    DoubleArray(valid.size) { (lowest - valid[it].yPx!!) / ppm }
                }
                return VisionTrack(DoubleArray(valid.size) { valid[it].tSec }, heights)
            }
        }
    }

    private class ArcFit(val g: Double, val rSquared: Double, val durations: List<Pair<Int, Double>>)

    /** Joint fit with shared curvature over every complete arc between consecutive impacts. */
    private fun fitArcs(track: VisionTrack, impacts: List<Double>, fps: Double): ArcFit? {
        if (impacts.size < 2) return null
        val margin = 1.5 / fps
        data class Arc(val index: Int, val mid: Double, val samples: List<Int>)
        val arcs = (0 until impacts.size - 1).mapNotNull { k ->
            val lo = impacts[k] + margin
            val hi = impacts[k + 1] - margin
            val idx = track.t.indices.filter { track.t[it] > lo && track.t[it] < hi }
            if (idx.size >= 5) Arc(k, 0.5 * (impacts[k] + impacts[k + 1]), idx) else null
        }
        if (arcs.isEmpty()) return null
        val p = 1 + 2 * arcs.size
        val rows = mutableListOf<DoubleArray>()
        val ys = mutableListOf<Double>()
        arcs.forEachIndexed { j, arc ->
            for (i in arc.samples) {
                val tau = track.t[i] - arc.mid
                val row = DoubleArray(p)
                row[0] = tau * tau
                row[1 + 2 * j] = tau
                row[2 + 2 * j] = 1.0
                rows += row
                ys += track.h[i]
            }
        }
        val y = ys.toDoubleArray()
        val beta = Numerics.leastSquares(rows, y) ?: return null
        val fitted = DoubleArray(rows.size) { r -> rows[r].indices.sumOf { c -> rows[r][c] * beta[c] } }
        val a = beta[0]
        if (!(a < 0.0)) return null
        val durations = arcs.mapIndexedNotNull { j, arc ->
            val b = beta[1 + 2 * j]
            val c = beta[2 + 2 * j]
            val disc = b * b - 4 * a * c
            if (disc > 0.0) arc.index to sqrt(disc) / abs(a) else null
        }
        return ArcFit(g = -2.0 * a, rSquared = Numerics.rSquared(y, fitted), durations = durations)
    }

    private companion object {
        /** Finite, sorted, de-duplicated; impacts closer than the 90 ms refractory window are echoes. */
        fun sanitizeImpacts(raw: List<Double>): List<Double> {
            val sorted = raw.filter { it.isFinite() && it >= 0.0 }.sorted()
            val out = mutableListOf<Double>()
            for (t in sorted) if (out.isEmpty() || t - out.last() >= 0.09) out += t
            return out
        }
    }
}
