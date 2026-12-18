package com.prayoglens.physics

import com.prayoglens.contracts.ContractJson
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.Point2D
import com.prayoglens.contracts.SketchPrediction
import com.prayoglens.contracts.TrajectoryFixture
import com.prayoglens.contracts.TrajectorySample
import java.io.File
import java.util.Random
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Loads golden fixtures and synthesizes extra runs for property tests. */
object TestSupport {

    private val fixturesDir = File(requireNotNull(System.getProperty("prayog.fixtures")) { "prayog.fixtures not set" })

    fun fixture(name: String): TrajectoryFixture =
        ContractJson.decodeFromString(TrajectoryFixture.serializer(), File(fixturesDir, name).readText())

    val bounce: TrajectoryFixture by lazy { fixture("bounce_pingpong_trajectory.json") }
    val pendulumLarge: TrajectoryFixture by lazy { fixture("pendulum_large_angle.json") }
    val pendulumSmall: TrajectoryFixture by lazy { fixture("pendulum_small_angle.json") }

    fun bounceVisionInput(fx: TrajectoryFixture = bounce, withAudio: Boolean = true, withFloor: Boolean = true) = BounceInput(
        impactTimesSec = if (withAudio) fx.groundTruth.impactTimesSec else emptyList(),
        trajectory = fx.samples,
        pxPerMeter = fx.pxPerMeter,
        floorYPx = if (withFloor) fx.floorYPx else null,
        fps = fx.fps,
    )

    fun pendulumInput(fx: TrajectoryFixture, withLength: Boolean = false) = PendulumInput(
        samples = fx.samples,
        pivotPx = fx.pivotPx,
        pxPerMeter = fx.pxPerMeter,
        lengthM = if (withLength) fx.groundTruth.lengthM else null,
    )

    /** Impact times of an ideal bounce train: release at [releaseT], [n] impacts. */
    fun bounceImpacts(e: Double, dropHeightM: Double, n: Int = 5, g: Double = 9.81, releaseT: Double = 0.3): List<Double> {
        val fall = sqrt(2 * dropHeightM / g)
        val out = mutableListOf(releaseT + fall)
        for (k in 1 until n) out += out.last() + 2 * e.pow(k) * fall
        return out
    }

    data class SyntheticPendulum(val samples: List<TrajectorySample>, val pivot: Point2D, val ppm: Double)

    /** RK4 nonlinear damped pendulum with a 1 s static lock, 60 FPS, clipped Gaussian jitter. */
    fun syntheticPendulum(
        releaseDeg: Double,
        lengthM: Double,
        gamma: Double,
        seed: Long,
        g: Double = 9.81,
        swingSec: Double = 9.0,
    ): SyntheticPendulum {
        val fps = 60.0
        val substeps = 100
        val dt = 1.0 / (fps * substeps)
        val ppm = 900.0
        val pivot = Point2D(360f, 140f)
        val rng = Random(seed)
        fun jitter() = (rng.nextGaussian() * 0.75).coerceIn(-1.5, 1.5)
        var th = Math.toRadians(releaseDeg)
        var om = 0.0
        fun acc(t: Double, o: Double) = -(g / lengthM) * sin(t) - 2 * gamma * o
        val samples = mutableListOf<TrajectorySample>()
        val holdFrames = fps.toInt()
        val swingFrames = (swingSec * fps).toInt()
        for (i in 0 until holdFrames + swingFrames) {
            if (i > holdFrames) {
                repeat(substeps) {
                    val k1t = om; val k1o = acc(th, om)
                    val k2t = om + 0.5 * dt * k1o; val k2o = acc(th + 0.5 * dt * k1t, om + 0.5 * dt * k1o)
                    val k3t = om + 0.5 * dt * k2o; val k3o = acc(th + 0.5 * dt * k2t, om + 0.5 * dt * k2o)
                    val k4t = om + dt * k3o; val k4o = acc(th + dt * k3t, om + dt * k3o)
                    th += dt / 6 * (k1t + 2 * k2t + 2 * k3t + k4t)
                    om += dt / 6 * (k1o + 2 * k2o + 2 * k3o + k4o)
                }
            }
            val r = lengthM * ppm
            samples += TrajectorySample(
                frameIndex = i,
                tSec = i / fps,
                xPx = pivot.x + r * sin(th) + jitter(),
                yPx = pivot.y + r * cos(th) + jitter(),
            )
        }
        return SyntheticPendulum(samples, pivot, ppm)
    }

    /** A hand-drawn-style bounce sketch: a fall from 1, then parabolic arcs with the given apexes. */
    fun drawnBounceSketch(peaks: List<Double>): SketchPrediction {
        val pts = mutableListOf<Point2D>()
        val fallEnd = 0.15
        val arcWidth = (1.0 - fallEnd) / peaks.size
        var x = 0.0
        while (x <= 1.0 + 1e-9) {
            val y = if (x < fallEnd) {
                1.0 - (x / fallEnd).pow(2)
            } else {
                val k = ((x - fallEnd) / arcWidth).toInt().coerceAtMost(peaks.size - 1)
                val u = (x - fallEnd - k * arcWidth) / arcWidth
                4.0 * peaks[k] * u * (1.0 - u)
            }
            pts += Point2D(x.toFloat(), y.toFloat())
            x += 0.005
        }
        return SketchPrediction(ExperimentType.BALL_BOUNCE, pts, emptyList())
    }

    fun peaksSketch(type: ExperimentType, peaks: List<Double>) =
        SketchPrediction(type, emptyList(), peaks.map { it.toFloat() })
}
