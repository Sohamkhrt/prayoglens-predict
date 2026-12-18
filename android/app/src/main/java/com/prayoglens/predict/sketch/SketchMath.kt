package com.prayoglens.predict.sketch

import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.Point2D
import com.prayoglens.contracts.SketchPrediction
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Maps between the normalized curve space of [SketchPrediction]/[com.prayoglens.contracts.PhysicsResult]
 * and a plot rectangle on screen (y-down pixels).
 *
 * Bounce: y 0 (floor) .. 1 (release height), bottom to top.
 * Pendulum: y −1..1 (θ/θ0), centered vertically.
 */
data class PlotFrame(
    val left: Float,
    val top: Float,
    val width: Float,
    val height: Float,
    val type: ExperimentType,
) {
    val right: Float get() = left + width
    val bottom: Float get() = top + height
    private val signed: Boolean get() = type == ExperimentType.DAMPED_PENDULUM

    fun toScreen(p: Point2D): Point2D {
        val sx = left + p.x * width
        val sy = if (signed) top + height / 2f - p.y * height / 2f else bottom - p.y * height
        return Point2D(sx, sy)
    }

    fun toNormalized(sx: Float, sy: Float): Point2D {
        val x = ((sx - left) / width).coerceIn(0f, 1f)
        val y = if (signed) {
            ((top + height / 2f - sy) / (height / 2f)).coerceIn(-1f, 1f)
        } else {
            ((bottom - sy) / height).coerceIn(0f, 1f)
        }
        return Point2D(x, y)
    }

    companion object {
        /** Plot area inside a canvas, leaving room for axis labels. */
        fun inset(canvasWidth: Float, canvasHeight: Float, type: ExperimentType, margin: Float): PlotFrame =
            PlotFrame(
                left = margin,
                top = margin,
                width = max(1f, canvasWidth - 2 * margin),
                height = max(1f, canvasHeight - 2 * margin),
                type = type,
            )
    }
}

/** Pure geometry for the prediction canvas; JVM-testable. */
object SketchMath {

    const val CURVE_SAMPLES = 200

    /**
     * Centripetal-free uniform Catmull-Rom spline through [points] (endpoints duplicated), with
     * [samplesPerSegment] points per segment. Passes through every input point.
     */
    fun catmullRom(points: List<Point2D>, samplesPerSegment: Int = 8): List<Point2D> {
        require(samplesPerSegment >= 1)
        if (points.size < 3) return points
        val out = ArrayList<Point2D>((points.size - 1) * samplesPerSegment + 1)
        for (i in 0 until points.size - 1) {
            val p0 = points[max(0, i - 1)]
            val p1 = points[i]
            val p2 = points[i + 1]
            val p3 = points[min(points.size - 1, i + 2)]
            for (k in 0 until samplesPerSegment) {
                val t = k.toFloat() / samplesPerSegment
                out += Point2D(cr(p0.x, p1.x, p2.x, p3.x, t), cr(p0.y, p1.y, p2.y, p3.y, t))
            }
        }
        out += points.last()
        return out
    }

    private fun cr(p0: Float, p1: Float, p2: Float, p3: Float, t: Float): Float {
        val t2 = t * t
        val t3 = t2 * t
        return 0.5f * (2 * p1 + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t2 + (-p0 + 3 * p1 - 3 * p2 + p3) * t3)
    }

    /**
     * Turns raw normalized finger points into a clean function of time: drops back-tracking in x
     * (a prediction is height vs. time), smooths with Catmull-Rom, clamps to the valid range and
     * resamples to [CURVE_SAMPLES] evenly spaced x values across the drawn span.
     */
    fun cleanStroke(raw: List<Point2D>, type: ExperimentType): List<Point2D> {
        val forward = ArrayList<Point2D>(raw.size)
        for (p in raw) {
            if (!p.x.isFinite() || !p.y.isFinite()) continue
            val last = forward.lastOrNull()
            if (last == null || p.x > last.x + 1e-4f) forward += p
        }
        if (forward.size < 2) return emptyList()
        val smooth = catmullRom(forward).let { s ->
            // Catmull-Rom can overshoot slightly in x; keep it monotone.
            val mono = ArrayList<Point2D>(s.size)
            for (p in s) if (mono.isEmpty() || p.x > mono.last().x) mono += p
            mono
        }
        val lo = if (type == ExperimentType.DAMPED_PENDULUM) -1f else 0f
        val x0 = smooth.first().x
        val x1 = smooth.last().x
        if (x1 - x0 < 1e-3f) return emptyList()
        val out = ArrayList<Point2D>(CURVE_SAMPLES)
        var j = 0
        for (i in 0 until CURVE_SAMPLES) {
            val x = x0 + (x1 - x0) * i / (CURVE_SAMPLES - 1)
            while (j < smooth.size - 2 && smooth[j + 1].x < x) j++
            val a = smooth[j]
            val b = smooth[j + 1]
            val u = if (b.x - a.x <= 0f) 0f else ((x - a.x) / (b.x - a.x)).coerceIn(0f, 1f)
            out += Point2D(x, (a.y + (b.y - a.y) * u).coerceIn(lo, 1f))
        }
        return out
    }

    /** A drawn-curve prediction. Peaks are left for the diagnoser to extract from the curve. */
    fun fromStroke(raw: List<Point2D>, type: ExperimentType): SketchPrediction? {
        val curve = cleanStroke(raw, type)
        if (curve.size < 2) return null
        return SketchPrediction(type, curve, emptyList())
    }

    /** A peak-marker prediction ("tap how high each bounce/swing reaches"), ordered by tap x. */
    fun fromPeakTaps(taps: List<Point2D>, type: ExperimentType): SketchPrediction? {
        val peaks = taps.sortedBy { it.x }.map { abs(it.y).coerceIn(0f, 1f) }.filter { it > 0f }
        if (peaks.isEmpty()) return null
        return SketchPrediction(type, emptyList(), peaks)
    }

    /**
     * Accessible prediction without drawing: each bounce keeps [keepFraction] of the previous
     * height (bounce) or each half-swing keeps [keepFraction] of the previous size (pendulum).
     */
    fun fromKeepFraction(keepFraction: Float, type: ExperimentType, count: Int = 5): SketchPrediction {
        val k = keepFraction.coerceIn(0f, 1f)
        val peaks = List(count) { k.toDouble().pow(it + 1).toFloat() }
        return SketchPrediction(type, curveFromPeaks(peaks, type), peaks)
    }

    /**
     * A display curve for a peaks-only prediction. Bounce: fall from 1, then parabolic arcs whose
     * widths scale with √peak (flight time ∝ √height). Pendulum: alternating half-swings.
     */
    fun curveFromPeaks(peaks: List<Float>, type: ExperimentType): List<Point2D> {
        if (peaks.isEmpty()) return emptyList()
        val out = ArrayList<Point2D>(CURVE_SAMPLES)
        when (type) {
            ExperimentType.BALL_BOUNCE -> {
                // Durations in units of the initial fall time: fall = 1, arc k = 2·√peak_k.
                val segs = listOf(1.0) + peaks.map { 2.0 * sqrt(it.toDouble().coerceAtLeast(0.0)) }
                val total = segs.sum()
                for (i in 0 until CURVE_SAMPLES) {
                    val x = i.toDouble() / (CURVE_SAMPLES - 1)
                    var t = x * total
                    var k = 0
                    while (k < segs.size - 1 && t > segs[k]) { t -= segs[k]; k++ }
                    val u = (t / segs[k]).coerceIn(0.0, 1.0)
                    val y = if (k == 0) 1.0 - u * u else 4.0 * peaks[k - 1] * u * (1.0 - u)
                    out += Point2D(x.toFloat(), y.toFloat())
                }
            }
            ExperimentType.DAMPED_PENDULUM -> {
                val amps = listOf(1f) + peaks
                for (i in 0 until CURVE_SAMPLES) {
                    val x = i.toDouble() / (CURVE_SAMPLES - 1)
                    val phase = x * peaks.size // one half-swing per peak
                    val k = phase.toInt().coerceAtMost(peaks.size - 1)
                    val u = phase - k
                    val a = amps[k] + (amps[k + 1] - amps[k]) * u
                    out += Point2D(x.toFloat(), (a * cos(Math.PI * phase)).toFloat())
                }
            }
        }
        return out
    }

    /** The curve to draw for any prediction (drawn curve if present, else synthesized from peaks). */
    fun displayCurve(sketch: SketchPrediction?): List<Point2D> = when {
        sketch == null -> emptyList()
        sketch.normalizedPoints.size >= 2 -> sketch.normalizedPoints
        else -> curveFromPeaks(sketch.predictedPeaks, sketch.experimentType)
    }

    /** x positions (0..1) where a non-negative bounce curve touches the floor (impact ripple rings). */
    fun floorTouches(points: List<Point2D>, threshold: Float = 0.03f): List<Float> {
        if (points.size < 3) return emptyList()
        val s = points.sortedBy { it.x }
        val out = mutableListOf<Float>()
        for (i in 1 until s.size - 1) {
            if (s[i].y < threshold && s[i].y <= s[i - 1].y && s[i].y < s[i + 1].y) out += s[i].x
        }
        return out
    }
}
