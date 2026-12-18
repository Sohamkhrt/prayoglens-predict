package com.prayoglens.vision

/**
 * 2D constant-acceleration Kalman filter over the state [x, y, vx, vy, ay] (pixels, seconds).
 *
 * - x moves at constant velocity (sideways drift); y has its own acceleration term so gravity is
 *   learned from the track itself (no calibration needed).
 * - Missing measurements (motion blur, dropped frames) are bridged by prediction for up to
 *   [maxBridgedFrames] consecutive frames; after that the track is LOST and the next
 *   measurement re-initializes it.
 * - Bounces and the moment of release are abrupt manoeuvres: when a measurement's normalized
 *   innovation exceeds [gateChi2], the velocity (and, less so, acceleration) uncertainty is
 *   inflated so the filter re-converges within a couple of frames instead of lagging.
 */
class KalmanTracker2D(
    private val measurementSigmaPx: Double = 1.0,
    /** Spectral density of horizontal acceleration noise, (px/s²)²·s. */
    private val accelNoiseX: Double = 400.0 * 400.0,
    /** Spectral density of vertical jerk noise, (px/s³)²·s. */
    private val jerkNoiseY: Double = 20_000.0 * 20_000.0,
    val maxBridgedFrames: Int = 5,
    private val gateChi2: Double = 25.0,
    /** Optional starting guess for ay (e.g. g · pxPerMeter); 0 when unknown. */
    private val ayPrior: Double = 0.0,
) {
    enum class Status { MEASURED, BRIDGED, LOST }

    data class Estimate(
        val tSec: Double,
        val x: Double,
        val y: Double,
        val vx: Double,
        val vy: Double,
        val ay: Double,
        val status: Status,
        val bridgedFrames: Int,
    )

    private val s = DoubleArray(N)
    private val p = Array(N) { DoubleArray(N) }
    private var initialized = false
    private var lastT = 0.0
    private var bridged = 0

    val isTracking: Boolean get() = initialized

    /**
     * Advances to [tSec] and fuses ([mx], [my]) when present. Returns the estimate, or a LOST
     * estimate (with the last known state) once more than [maxBridgedFrames] frames are missing.
     */
    fun step(tSec: Double, mx: Double?, my: Double?, sigmaPx: Double = measurementSigmaPx): Estimate? {
        val hasMeasurement = mx != null && my != null && mx.isFinite() && my.isFinite()
        if (!initialized) {
            if (!hasMeasurement) return null
            init(tSec, mx!!, my!!)
            return estimate(Status.MEASURED)
        }
        val dt = tSec - lastT
        require(dt >= 0.0) { "Time went backwards: $lastT → $tSec" }
        if (dt > 0.0) predict(dt)
        lastT = tSec

        if (!hasMeasurement) {
            bridged++
            if (bridged > maxBridgedFrames) {
                initialized = false
                return estimate(Status.LOST)
            }
            return estimate(Status.BRIDGED)
        }
        update(mx!!, my!!, sigmaPx)
        bridged = 0
        return estimate(Status.MEASURED)
    }

    /** Predicted position at [tSec] without changing the filter, or null with no live track. */
    fun peek(tSec: Double): Pair<Double, Double>? {
        if (!initialized) return null
        val dt = (tSec - lastT).coerceAtLeast(0.0)
        return Pair(s[0] + s[2] * dt, s[1] + s[3] * dt + 0.5 * s[4] * dt * dt)
    }

    fun reset() {
        initialized = false
        bridged = 0
    }

    private fun init(t: Double, x: Double, y: Double) {
        s[0] = x; s[1] = y; s[2] = 0.0; s[3] = 0.0; s[4] = ayPrior
        for (i in 0 until N) p[i].fill(0.0)
        val r = measurementSigmaPx * measurementSigmaPx
        p[0][0] = r; p[1][1] = r
        p[2][2] = VEL_UNKNOWN_VAR; p[3][3] = VEL_UNKNOWN_VAR
        p[4][4] = if (ayPrior != 0.0) AY_REOPEN_VAR else AY_UNKNOWN_VAR
        lastT = t
        bridged = 0
        initialized = true
    }

    private fun predict(dt: Double) {
        val dt2 = dt * dt
        // State transition.
        s[0] += s[2] * dt
        s[1] += s[3] * dt + 0.5 * s[4] * dt2
        s[3] += s[4] * dt

        // P = F P Fᵀ + Q, with F = I except F[0][2]=dt, F[1][3]=dt, F[1][4]=dt²/2, F[3][4]=dt.
        val f = Array(N) { i -> DoubleArray(N) { j -> if (i == j) 1.0 else 0.0 } }
        f[0][2] = dt; f[1][3] = dt; f[1][4] = 0.5 * dt2; f[3][4] = dt
        val fp = mul(f, p)
        val fpft = mulT(fp, f)
        // Horizontal: white acceleration noise on (x, vx).
        val qa = accelNoiseX
        fpft[0][0] += qa * dt2 * dt / 3; fpft[0][2] += qa * dt2 / 2; fpft[2][0] += qa * dt2 / 2; fpft[2][2] += qa * dt
        // Vertical: white jerk noise on (y, vy, ay).
        val qj = jerkNoiseY
        val d3 = dt2 * dt; val d4 = d3 * dt; val d5 = d4 * dt
        val iy = intArrayOf(1, 3, 4)
        val qy = arrayOf(
            doubleArrayOf(d5 / 20, d4 / 8, d3 / 6),
            doubleArrayOf(d4 / 8, d3 / 3, dt2 / 2),
            doubleArrayOf(d3 / 6, dt2 / 2, dt),
        )
        for (a in 0..2) for (b in 0..2) fpft[iy[a]][iy[b]] += qj * qy[a][b]
        for (i in 0 until N) fpft[i].copyInto(p[i])
    }

    private fun update(mx: Double, my: Double, sigma: Double) {
        val r = sigma * sigma
        var nu0 = mx - s[0]
        var nu1 = my - s[1]
        // Per-axis manoeuvre test (a bounce flips vy; release starts the fall).
        val jumpX = nu0 * nu0 / (p[0][0] + r) > gateChi2
        val jumpY = nu1 * nu1 / (p[1][1] + r) > gateChi2
        if (jumpX || jumpY) {
            // Soft re-initialization of the jumping axis: snap to the measurement, forget its
            // velocity (re-learned from the next frame), keep acceleration (gravity survives a
            // bounce) but loosen it in case the motion regime itself changed.
            if (jumpX) resetAxis(pos = 0, vel = 2, value = mx, r = r)
            if (jumpY) {
                resetAxis(pos = 1, vel = 3, value = my, r = r)
                p[4][4] += AY_REOPEN_VAR
            }
            if (jumpX && jumpY) return
            nu0 = mx - s[0]
            nu1 = my - s[1]
        }
        val sInv = innovationInverse(r) ?: return
        // K = P Hᵀ S⁻¹ (H selects x, y).
        val k = Array(N) { i ->
            doubleArrayOf(
                p[i][0] * sInv[0] + p[i][1] * sInv[2],
                p[i][0] * sInv[1] + p[i][1] * sInv[3],
            )
        }
        for (i in 0 until N) s[i] += k[i][0] * nu0 + k[i][1] * nu1
        // Joseph-free form P = (I − K H) P, then symmetrize.
        val np = Array(N) { i -> DoubleArray(N) { j -> p[i][j] - k[i][0] * p[0][j] - k[i][1] * p[1][j] } }
        for (i in 0 until N) for (j in 0 until N) p[i][j] = 0.5 * (np[i][j] + np[j][i])
    }

    private fun resetAxis(pos: Int, vel: Int, value: Double, r: Double) {
        s[pos] = value
        s[vel] = 0.0
        for (i in 0 until N) {
            p[pos][i] = 0.0; p[i][pos] = 0.0
            p[vel][i] = 0.0; p[i][vel] = 0.0
        }
        p[pos][pos] = r
        p[vel][vel] = VEL_UNKNOWN_VAR
    }

    /** Row-major inverse of S = H P Hᵀ + R·I (2×2), or null if singular. */
    private fun innovationInverse(r: Double): DoubleArray? {
        val a = p[0][0] + r
        val b = p[0][1]
        val c = p[1][0]
        val d = p[1][1] + r
        val det = a * d - b * c
        if (det <= 1e-12) return null
        return doubleArrayOf(d / det, -b / det, -c / det, a / det)
    }

    private fun estimate(status: Status) = Estimate(lastT, s[0], s[1], s[2], s[3], s[4], status, bridged)

    companion object {
        private const val N = 5
        /** ±3000 px/s: a ping-pong ball at 1 m drop peaks near 4000 px/s at 900 px/m. */
        private const val VEL_UNKNOWN_VAR = 3000.0 * 3000.0
        private const val AY_UNKNOWN_VAR = 20_000.0 * 20_000.0
        private const val AY_REOPEN_VAR = 3000.0 * 3000.0

        /** Ballistic flight: near-constant sideways drift, constant vertical acceleration (g). */
        fun forBall(gravityPxPerS2: Double = 0.0, measurementSigmaPx: Double = 1.0) = KalmanTracker2D(
            measurementSigmaPx = measurementSigmaPx,
            accelNoiseX = 150.0 * 150.0,
            jerkNoiseY = 1500.0 * 1500.0,
            ayPrior = gravityPxPerS2,
        )

        /** Pendulum bob: smooth but continuously curving, so acceleration changes are expected. */
        fun forPendulum(measurementSigmaPx: Double = 1.0) = KalmanTracker2D(
            measurementSigmaPx = measurementSigmaPx,
            accelNoiseX = 20_000.0 * 20_000.0 / 60.0,
            jerkNoiseY = 20_000.0 * 20_000.0,
        )

        private fun mul(a: Array<DoubleArray>, b: Array<DoubleArray>): Array<DoubleArray> =
            Array(N) { i -> DoubleArray(N) { j -> var acc = 0.0; for (k in 0 until N) acc += a[i][k] * b[k][j]; acc } }

        /** a · bᵀ */
        private fun mulT(a: Array<DoubleArray>, b: Array<DoubleArray>): Array<DoubleArray> =
            Array(N) { i -> DoubleArray(N) { j -> var acc = 0.0; for (k in 0 until N) acc += a[i][k] * b[j][k]; acc } }
    }
}
