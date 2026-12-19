package com.prayoglens.textbook

import com.prayoglens.contracts.Point2D
import com.prayoglens.contracts.TrajectorySample
import com.prayoglens.physics.PING_PONG_DIAMETER_M
import java.util.Locale
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.log10
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** Number formatting shared by the parser, the solver and the coach facts (always Locale.US). */
object Fmt {
    /** Three significant figures, without scientific notation for textbook-sized values. */
    fun num(v: Double): String {
        if (!v.isFinite()) return "—"
        if (v == 0.0) return "0"
        val a = abs(v)
        val decimals = when {
            a >= 100 -> 0
            else -> (2 - floor(log10(a)).toInt()).coerceIn(0, 6)
        }
        return String.format(Locale.US, "%.${decimals}f", v)
    }

    fun withUnit(v: Double, unit: String): String = when (unit) {
        "" -> num(v)
        "°", "%" -> num(v) + unit
        else -> num(v) + " " + unit
    }
}

/**
 * Ideal bounce train: dropped from rest at t = 0 from [h0], every impact keeps a fraction [e] of
 * the speed (so e² of the height). Used for the animated simulation, the plotted curve and to
 * synthesise a measurement for the cross-check against [com.prayoglens.physics.BouncePhysicsSolver].
 */
class BounceKinematics(val h0: Double, val e: Double, val g: Double, maxImpacts: Int = 12) {
    /** Impact times, first at sqrt(2 h0 / g). Stops when a flight is shorter than 1 ms. */
    val impactTimes: List<Double>

    init {
        val fall = sqrt(2 * h0 / g)
        val out = mutableListOf(fall)
        var k = 1
        while (out.size < maxImpacts) {
            val flight = 2 * e.pow(k) * fall
            if (flight < 1e-3) break
            out += out.last() + flight
            k++
        }
        impactTimes = out
    }

    fun apexHeight(n: Int): Double = h0 * e.pow(2 * n)

    /** Ball height (bottom of the ball above the floor) at time [t]. Rests on the floor after the last impact. */
    fun heightAt(t: Double): Double {
        if (t <= 0) return h0
        val first = impactTimes.first()
        if (t < first) return h0 - 0.5 * g * t * t
        for (i in 0 until impactTimes.size - 1) {
            val a = impactTimes[i]
            val b = impactTimes[i + 1]
            if (t < b) {
                val v = g * (b - a) / 2.0
                val tau = t - a
                return (v * tau - 0.5 * g * tau * tau).coerceAtLeast(0.0)
            }
        }
        return 0.0
    }

    val endTime: Double get() = impactTimes.last()

    /** Normalised curve (x = time / [window], y = height / h0) as the app's overlays expect. */
    fun curve(window: Double, n: Int = 240): List<Point2D> = List(n) { i ->
        val t = window * i / (n - 1)
        Point2D((t / window).toFloat(), (heightAt(t) / h0).toFloat())
    }

    /** A camera track of this motion (ball centre in pixels, +y down) for the solver cross-check. */
    fun syntheticTrack(fps: Double, pxPerMeter: Double, floorYPx: Double, untilSec: Double): List<TrajectorySample> {
        val r = PING_PONG_DIAMETER_M / 2.0
        val frames = (untilSec * fps).toInt()
        return List(frames) { i ->
            val t = i / fps
            TrajectorySample(i, t, 320.0, floorYPx - (heightAt(t) + r) * pxPerMeter)
        }
    }
}

/**
 * Nonlinear damped pendulum θ'' = −(g/L) sin θ − 2γ θ', released from rest at [theta0Deg]
 * (RK4, 1 ms steps), tabulated once. Amplitude decays as e^(−γt), matching the measurement model
 * of [com.prayoglens.physics.PendulumPhysicsSolver].
 */
class PendulumKinematics(val lengthM: Double, val theta0Deg: Double, val g: Double, val gamma: Double, val durationSec: Double) {
    private val dt = 1e-3
    private val table: DoubleArray

    init {
        val steps = (durationSec / dt).toInt() + 2
        table = DoubleArray(steps)
        var th = Math.toRadians(theta0Deg)
        var om = 0.0
        fun acc(t: Double, o: Double) = -(g / lengthM) * sin(t) - 2 * gamma * o
        for (i in 0 until steps) {
            table[i] = th
            val k1t = om; val k1o = acc(th, om)
            val k2t = om + 0.5 * dt * k1o; val k2o = acc(th + 0.5 * dt * k1t, om + 0.5 * dt * k1o)
            val k3t = om + 0.5 * dt * k2o; val k3o = acc(th + 0.5 * dt * k2t, om + 0.5 * dt * k2o)
            val k4t = om + dt * k3o; val k4o = acc(th + dt * k3t, om + dt * k3o)
            th += dt / 6 * (k1t + 2 * k2t + 2 * k3t + k4t)
            om += dt / 6 * (k1o + 2 * k2o + 2 * k3o + k4o)
        }
    }

    /** Angle in radians at [t] (linear interpolation of the table; held at the end). */
    fun angleAt(t: Double): Double {
        if (t <= 0) return table[0]
        val x = t / dt
        val i = x.toInt()
        if (i >= table.size - 1) return table.last()
        val f = x - i
        return table[i] * (1 - f) + table[i + 1] * f
    }

    /** Normalised curve (x = time / [window], y = θ / θ₀ in −1..1). */
    fun curve(window: Double, n: Int = 360): List<Point2D> {
        val th0 = Math.toRadians(theta0Deg)
        return List(n) { i ->
            val t = window * i / (n - 1)
            Point2D((t / window).toFloat(), (angleAt(t) / th0).toFloat().coerceIn(-1f, 1f))
        }
    }

    /** A camera track with a 1 s static pre-release lock (the app's lanyard protocol), for the cross-check. */
    fun syntheticTrack(fps: Double, pivot: Point2D, pxPerMeter: Double, holdSec: Double = 1.0): List<TrajectorySample> {
        val r = lengthM * pxPerMeter
        val frames = ((holdSec + durationSec) * fps).toInt()
        return List(frames) { i ->
            val t = i / fps
            val th = if (t < holdSec) table[0] else angleAt(t - holdSec)
            TrajectorySample(i, t, pivot.x + r * sin(th), pivot.y + r * cos(th))
        }
    }
}
