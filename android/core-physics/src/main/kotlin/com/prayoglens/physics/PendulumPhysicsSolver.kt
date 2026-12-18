package com.prayoglens.physics

import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.MisconceptionCode
import com.prayoglens.contracts.PhysicsResult
import com.prayoglens.contracts.Point2D
import com.prayoglens.contracts.TrajectorySample
import java.util.Locale
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.exp
import kotlin.math.hypot
import kotlin.math.ln
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Measurement input for one pendulum run.
 *
 * @property samples bob-center track in image pixels (+y down); null coordinates = dropped frames.
 * @property pivotPx pivot point from the ID-badge pre-release lock.
 * @property pxPerMeter in-plane scale from calibration.
 * @property lengthM pivot-to-bob-center length; when null it is measured from the track geometry.
 */
data class PendulumInput(
    val samples: List<TrajectorySample>,
    val pivotPx: Point2D?,
    val pxPerMeter: Double?,
    val lengthM: Double? = null,
)

/**
 * Deterministic damped-pendulum solver.
 *
 * 1. θ(t) = atan2(x − x_pivot, y − y_pivot) from the calibrated track.
 * 2. Release: the 1-second static lock gives θ0; release is the first frame that leaves the lock
 *    band, back-dated by the time the bob needs to move that far from rest.
 * 3. Period: zero crossings give half-periods H_k; each is corrected to its small-angle value with
 *    the series T(A)/T0 = 1 + A²/16 + 11A⁴/3072 + 173A⁶/737280, using that half-swing's peak A_k.
 * 4. Damping γ: slope of ln A_k against time, fitting θ(t) = θ0 e^(−γt) cos(ωt + φ).
 * 5. g = L (ω_d² + γ²) with ω_d = 2π / T0 (undoing damping's frequency shift).
 *
 * Large release angles (> 15°) are flagged because 2π√(L/g) then underestimates the period.
 */
class PendulumPhysicsSolver(
    private val curveResolution: Int = 360,
) {

    fun solve(input: PendulumInput): PhysicsResult {
        val warnings = mutableListOf<String>()
        val pivot = input.pivotPx
        val ppm = input.pxPerMeter
        if (pivot == null) {
            warnings += "No pivot locked; hold the ID badge still for one second before release."
            return abstain(warnings)
        }
        if (ppm == null || !(ppm > 0.0) || !ppm.isFinite()) {
            warnings += "No in-plane calibration (pixels per meter)."
            return abstain(warnings)
        }
        val valid = input.samples
            .filter { s -> s.xPx?.isFinite() == true && s.yPx?.isFinite() == true && s.tSec.isFinite() }
            .sortedBy { it.tSec }
        val dropped = input.samples.size - valid.size
        if (dropped > 0) warnings += "$dropped camera frame(s) were dropped or blurred and were skipped."
        if (valid.size < 30) {
            warnings += "Camera track too short to use (${valid.size} usable frames)."
            return abstain(warnings)
        }

        val t = DoubleArray(valid.size) { valid[it].tSec }
        val theta = DoubleArray(valid.size) {
            atan2(valid[it].xPx!! - pivot.x, valid[it].yPx!! - pivot.y)
        }
        val length = input.lengthM ?: Numerics.median(
            valid.map { hypot(it.xPx!! - pivot.x, it.yPx!! - pivot.y) / ppm },
        )
        if (!(length in 0.05..5.0)) {
            warnings += "Pendulum length %.2f m is outside 0.05–5 m; check the pivot lock.".format(Locale.US, length)
            return abstain(warnings)
        }

        // ---- Release detection ----
        val lock = findRelease(t, theta, length)
        if (lock == null) {
            warnings += "The pendulum never left the pre-release lock."
            return abstain(warnings)
        }
        if (!lock.hadStaticLock) {
            warnings += "No steady pre-release lock detected; release angle is taken from the first frame."
        }
        val releaseIndex = lock.firstMovingIndex
        val releaseTime = lock.releaseTimeSec
        val theta0 = lock.theta0Rad
        val releaseAngleDeg = abs(Math.toDegrees(theta0))
        if (releaseAngleDeg < 2.0) {
            warnings += "Release angle is too small to measure reliably (%.1f°).".format(Locale.US, releaseAngleDeg)
            return abstain(warnings)
        }

        // ---- Post-release analysis ----
        val idx = (releaseIndex until valid.size).filter { t[it] >= releaseTime }
        val tau = DoubleArray(idx.size) { t[idx[it]] - releaseTime }
        val th = DoubleArray(idx.size) { theta[idx[it]] }
        val dt = if (tau.size > 1) (tau.last() - tau.first()) / (tau.size - 1) else 0.0

        val crossings = zeroCrossings(tau, th, maxGap = 3.5 * dt)
        if (crossings.size < 3) {
            warnings += "Need at least two full half-swings after release to measure the period."
            return abstain(warnings)
        }
        data class HalfSwing(val duration: Double, val peak: Double, val peakTime: Double)
        val halfSwings = crossings.zipWithNext().mapNotNull { (a, b) ->
            val inside = tau.indices.filter { tau[it] > a && tau[it] < b }
            if (inside.size < 3) return@mapNotNull null
            val m = inside.maxBy { abs(th[it]) }
            val (peak, peakTime) = refinePeak(tau, th, m)
            HalfSwing(b - a, peak, peakTime)
        }
        if (halfSwings.size < 2) {
            warnings += "Need at least two full half-swings after release to measure the period."
            return abstain(warnings)
        }

        val periodRaw = 2.0 * halfSwings.map { it.duration }.average()
        val periodSmallAngle = 2.0 * halfSwings.map { it.duration / largeAngleFactor(it.peak) }.average()

        val decayT = DoubleArray(halfSwings.size + 1) { if (it == 0) 0.0 else halfSwings[it - 1].peakTime }
        val decayLnA = DoubleArray(halfSwings.size + 1) { if (it == 0) ln(abs(theta0)) else ln(halfSwings[it - 1].peak) }
        val decayFit = Numerics.linearFit(decayT, decayLnA)
        var gamma = -(decayFit?.slope ?: 0.0)
        if (gamma < 0.0) {
            warnings += "Swing amplitude did not decay measurably; damping set to zero."
            gamma = 0.0
        }

        val omegaD = 2.0 * PI / periodSmallAngle
        val gMeasured = length * (omegaD * omegaD + gamma * gamma)
        val periodIdeal = 2.0 * PI * sqrt(length / STANDARD_G)

        if (releaseAngleDeg > LARGE_ANGLE_DEG) {
            warnings += "Large release angle (%.0f°): the small-angle formula 2π√(L/g) predicts %.2f s but the swing took %.2f s (%.1f%% longer)."
                .format(Locale.US, releaseAngleDeg, periodIdeal, periodRaw, (periodRaw / periodIdeal - 1.0) * 100.0)
        }
        if (abs(gMeasured / STANDARD_G - 1.0) > 0.15) {
            warnings += "Measured g = %.2f m/s² is far from 9.81; check the length and calibration.".format(Locale.US, gMeasured)
        }

        // Goodness of fit of θ(τ) = e^(−γτ)(C cos ωτ + S sin ωτ), ω from the raw period.
        val omegaRaw = 2.0 * PI / periodRaw
        val rows = tau.indices.map { i ->
            val env = exp(-gamma * tau[i])
            doubleArrayOf(env * cos(omegaRaw * tau[i]), env * sin(omegaRaw * tau[i]))
        }
        val cs = Numerics.leastSquares(rows, th)
        val rSquared = if (cs == null) 0.0 else {
            Numerics.rSquared(th, DoubleArray(rows.size) { rows[it][0] * cs[0] + rows[it][1] * cs[1] })
        }

        var confidence = (if (halfSwings.size >= 4) 0.95 else 0.7) * rSquared
        if (abs(gMeasured / STANDARD_G - 1.0) > 0.15) confidence *= 0.6
        if (confidence < 0.5) {
            warnings += "Measurement is too noisy to trust (fit quality R² = %.2f).".format(Locale.US, rSquared)
            return abstain(warnings, confidence)
        }

        val window = tau.last()
        val sign = if (theta0 >= 0.0) 1.0 else -1.0
        val n = curveResolution.coerceAtLeast(16)
        val measured = ArrayList<Point2D>(n)
        val ideal = ArrayList<Point2D>(n)
        for (i in 0 until n) {
            val x = i.toDouble() / (n - 1)
            val time = x * window
            val y = sign * Numerics.interpolate(tau, th, time) / abs(theta0)
            measured += Point2D(x.toFloat(), y.coerceIn(-1.0, 1.0).toFloat())
            ideal += Point2D(x.toFloat(), cos(2.0 * PI * time / periodIdeal).toFloat())
        }

        return PhysicsResult(
            experimentType = ExperimentType.DAMPED_PENDULUM,
            gMeasured = gMeasured,
            restitutionE = null,
            energyLossPct = null,
            dampingGamma = gamma,
            releaseAngleDeg = releaseAngleDeg,
            periodMeasuredSec = periodRaw,
            periodIdealSec = periodIdeal,
            rSquared = rSquared,
            sketchRmse = null,
            idealCurvePoints = ideal,
            measuredCurvePoints = measured,
            misconceptionCode = MisconceptionCode.INSUFFICIENT_DATA,
            confidenceScore = confidence,
            measurementWarnings = warnings,
        )
    }

    /** Outcome of the pre-release lock: release time (s) and signed release angle (rad). */
    data class ReleaseLock(val releaseTimeSec: Double, val theta0Rad: Double, val firstMovingIndex: Int, val hadStaticLock: Boolean)

    /** Release detection only (used by [solve]; exposed for the HUD and tests). */
    fun detectRelease(input: PendulumInput): ReleaseLock? {
        val pivot = input.pivotPx ?: return null
        val ppm = input.pxPerMeter?.takeIf { it > 0.0 && it.isFinite() } ?: return null
        val valid = input.samples
            .filter { s -> s.xPx?.isFinite() == true && s.yPx?.isFinite() == true && s.tSec.isFinite() }
            .sortedBy { it.tSec }
        if (valid.size < 15) return null
        val t = DoubleArray(valid.size) { valid[it].tSec }
        val theta = DoubleArray(valid.size) { atan2(valid[it].xPx!! - pivot.x, valid[it].yPx!! - pivot.y) }
        val length = input.lengthM ?: Numerics.median(valid.map { hypot(it.xPx!! - pivot.x, it.yPx!! - pivot.y) / ppm })
        return findRelease(t, theta, length)
    }

    private fun findRelease(t: DoubleArray, theta: DoubleArray, length: Double): ReleaseLock? {
        val lockCount = minOf(15, theta.size)
        val lockWindow = (0 until lockCount).map { theta[it] }
        val hold = Numerics.median(lockWindow)
        val spread = lockWindow.maxOf { abs(it - hold) }
        if (spread > Math.toRadians(1.0)) {
            return ReleaseLock(t[0], theta[0], 0, hadStaticLock = false)
        }
        val band = maxOf(Math.toRadians(0.4), 3.0 * spread)
        val firstMoving = theta.indices.firstOrNull { abs(theta[it] - hold) > band } ?: return null
        // Starting from rest, |θ − θ0| ≈ |θ0| ω² τ² / 2; back-date the first moving frame by that lag.
        val omega2 = STANDARD_G / length
        val lag = sqrt(2.0 * band / (abs(hold) * omega2).coerceAtLeast(1e-9))
        return ReleaseLock(maxOf(t[0], t[firstMoving] - lag), hold, firstMoving, hadStaticLock = true)
    }

    private fun zeroCrossings(t: DoubleArray, y: DoubleArray, maxGap: Double): List<Double> {
        val out = mutableListOf<Double>()
        for (i in 0 until t.size - 1) {
            if (t[i + 1] - t[i] > maxGap) continue
            val a = y[i]
            val b = y[i + 1]
            if ((a > 0.0 && b <= 0.0) || (a < 0.0 && b >= 0.0)) {
                val tc = t[i] + (t[i + 1] - t[i]) * a / (a - b)
                if (out.isEmpty() || tc - out.last() > 0.15) out += tc
            }
        }
        return out
    }

    /** Parabolic refinement of the |θ| peak at sample [m]; returns (peak, time). */
    private fun refinePeak(t: DoubleArray, y: DoubleArray, m: Int): Pair<Double, Double> {
        val y0 = abs(y[m])
        if (m == 0 || m == y.size - 1) return y0 to t[m]
        val ym = abs(y[m - 1])
        val yp = abs(y[m + 1])
        val denom = ym - 2.0 * y0 + yp
        if (denom >= 0.0) return y0 to t[m]
        val p = (0.5 * (ym - yp) / denom).coerceIn(-0.5, 0.5)
        val peak = y0 - 0.25 * (ym - yp) * p
        val step = 0.5 * (t[m + 1] - t[m - 1])
        return peak to (t[m] + p * step)
    }

    private fun abstain(warnings: List<String>, confidence: Double = 0.0) = PhysicsResult(
        experimentType = ExperimentType.DAMPED_PENDULUM,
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

    companion object {
        /** Release angle above which the small-angle (SHM) approximation is flagged. */
        const val LARGE_ANGLE_DEG: Double = 15.0

        /** Ratio of the true period to the small-angle period at amplitude [a] (radians). */
        fun largeAngleFactor(a: Double): Double =
            1.0 + a.pow(2) / 16.0 + 11.0 * a.pow(4) / 3072.0 + 173.0 * a.pow(6) / 737280.0
    }
}
