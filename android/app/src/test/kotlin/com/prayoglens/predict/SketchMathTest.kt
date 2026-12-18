package com.prayoglens.predict

import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.Point2D
import com.prayoglens.predict.sketch.PlotFrame
import com.prayoglens.predict.sketch.SketchMath
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.pow

class SketchMathTest {

    @Test
    fun plotFrameRoundTripsBothConventions() {
        val bounce = PlotFrame(10f, 20f, 300f, 200f, ExperimentType.BALL_BOUNCE)
        val s = bounce.toScreen(Point2D(0.25f, 0.75f))
        assertEquals(85f, s.x, 1e-4f)
        assertEquals(70f, s.y, 1e-4f) // y up the plot = smaller screen y
        assertEquals(Point2D(0.25f, 0.75f), bounce.toNormalized(s.x, s.y))

        val pend = PlotFrame(0f, 0f, 100f, 200f, ExperimentType.DAMPED_PENDULUM)
        assertEquals(100f, pend.toScreen(Point2D(0f, 0f)).y, 1e-4f) // rest line is mid-height
        assertEquals(-0.5f, pend.toNormalized(50f, 150f).y, 1e-4f)
        assertEquals(1f, pend.toNormalized(50f, -40f).y) // clamped
    }

    @Test
    fun catmullRomPassesThroughControlPoints() {
        val pts = listOf(Point2D(0f, 0f), Point2D(1f, 2f), Point2D(2f, 1f), Point2D(3f, 3f))
        val s = SketchMath.catmullRom(pts, samplesPerSegment = 10)
        assertEquals(31, s.size)
        for ((i, p) in pts.withIndex()) {
            val q = s[i * 10]
            assertEquals(p.x, q.x, 1e-5f)
            assertEquals(p.y, q.y, 1e-5f)
        }
    }

    @Test
    fun strokeIsCleanedIntoAMonotoneResampledCurve() {
        // Jittery stroke that back-tracks and overshoots the box.
        val raw = listOf(
            Point2D(0.02f, 0.98f), Point2D(0.10f, 0.40f), Point2D(0.08f, 0.9f), // back-track dropped
            Point2D(0.18f, -0.2f), Point2D(0.30f, 0.6f), Point2D(0.42f, 0.0f), Point2D(0.6f, 0.35f), Point2D(0.8f, 1.4f),
        )
        val curve = SketchMath.cleanStroke(raw, ExperimentType.BALL_BOUNCE)
        assertEquals(SketchMath.CURVE_SAMPLES, curve.size)
        assertTrue(curve.zipWithNext().all { (a, b) -> b.x > a.x })
        assertTrue(curve.all { it.y in 0f..1f })
        assertEquals(0.02f, curve.first().x, 1e-5f)
        assertEquals(0.8f, curve.last().x, 1e-5f)
    }

    @Test
    fun tinyOrEmptyStrokesAreRejected() {
        assertNull(SketchMath.fromStroke(emptyList(), ExperimentType.BALL_BOUNCE))
        assertNull(SketchMath.fromStroke(listOf(Point2D(0.5f, 0.5f)), ExperimentType.BALL_BOUNCE))
        assertNull(SketchMath.fromStroke(listOf(Point2D(0.5f, 0.5f), Point2D(0.5f, 0.2f)), ExperimentType.BALL_BOUNCE))
    }

    @Test
    fun peakTapsAreOrderedAndClamped() {
        val s = SketchMath.fromPeakTaps(
            listOf(Point2D(2f, 0.3f), Point2D(0f, 0.8f), Point2D(1f, 1.4f), Point2D(3f, 0f)),
            ExperimentType.BALL_BOUNCE,
        )!!
        assertEquals(listOf(0.8f, 1f, 0.3f), s.predictedPeaks) // zero-height tap dropped
        assertTrue(s.normalizedPoints.isEmpty())
        assertNull(SketchMath.fromPeakTaps(emptyList(), ExperimentType.BALL_BOUNCE))
    }

    @Test
    fun keepFractionGivesGeometricPeaksAndAMatchingCurve() {
        val s = SketchMath.fromKeepFraction(0.6f, ExperimentType.BALL_BOUNCE)
        assertEquals(5, s.predictedPeaks.size)
        s.predictedPeaks.forEachIndexed { i, p -> assertEquals(0.6.pow(i + 1).toFloat(), p, 1e-5f) }
        val c = s.normalizedPoints
        assertEquals(1f, c.first().y, 1e-5f)
        // The curve's local maxima reproduce the peaks (within sampling resolution).
        val maxima = (1 until c.size - 1).filter { c[it].y > c[it - 1].y && c[it].y >= c[it + 1].y }.map { c[it].y }
        assertEquals(5, maxima.size)
        maxima.zip(s.predictedPeaks).forEach { (m, p) -> assertEquals(p, m, 0.02f) }
        // Touches the floor between arcs.
        assertEquals(5, SketchMath.floorTouches(c).size)
    }

    @Test
    fun pendulumPeakCurveAlternatesSign() {
        val c = SketchMath.curveFromPeaks(listOf(0.9f, 0.8f, 0.7f, 0.6f), ExperimentType.DAMPED_PENDULUM)
        assertEquals(1f, c.first().y, 1e-5f)
        assertEquals(0.6f, abs(c.last().y), 0.02f)
        assertTrue(c.any { it.y < -0.7f })
        assertTrue(c.all { it.y in -1f..1f })
    }

    @Test
    fun displayCurvePrefersTheDrawnCurve() {
        val drawn = SketchMath.fromStroke(listOf(Point2D(0f, 1f), Point2D(0.5f, 0f), Point2D(1f, 0.5f)), ExperimentType.BALL_BOUNCE)!!
        assertEquals(drawn.normalizedPoints, SketchMath.displayCurve(drawn))
        assertTrue(SketchMath.displayCurve(null).isEmpty())
        val taps = SketchMath.fromPeakTaps(listOf(Point2D(0f, 0.5f)), ExperimentType.BALL_BOUNCE)!!
        assertEquals(SketchMath.CURVE_SAMPLES, SketchMath.displayCurve(taps).size)
    }
}
