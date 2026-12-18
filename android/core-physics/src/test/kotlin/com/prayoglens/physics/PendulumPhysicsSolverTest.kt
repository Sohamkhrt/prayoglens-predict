package com.prayoglens.physics

import com.prayoglens.contracts.MisconceptionCode
import com.prayoglens.contracts.TrajectoryFixture
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.util.Random

class PendulumPhysicsSolverTest {

    private val solver = PendulumPhysicsSolver()

    private fun fx(name: String): TrajectoryFixture = when (name) {
        "large" -> TestSupport.pendulumLarge
        else -> TestSupport.pendulumSmall
    }

    @ParameterizedTest
    @ValueSource(strings = ["large", "small"])
    fun releaseAngleWithinHalfDegree(which: String) {
        val f = fx(which)
        val r = solver.solve(TestSupport.pendulumInput(f))
        assertEquals(f.groundTruth.releaseAngleDeg!!, r.releaseAngleDeg!!, 0.5)
    }

    @ParameterizedTest
    @ValueSource(strings = ["large", "small"])
    fun periodWithinHalfPercent(which: String) {
        val f = fx(which)
        val r = solver.solve(TestSupport.pendulumInput(f))
        val truth = f.groundTruth.periodMeasuredSec!!
        assertEquals(truth, r.periodMeasuredSec!!, truth * 0.005)
        assertEquals(f.groundTruth.periodIdealSec!!, r.periodIdealSec!!, 0.01)
    }

    @ParameterizedTest
    @ValueSource(strings = ["large", "small"])
    fun gravityWithinTwoAndAHalfPercent(which: String) {
        val r = solver.solve(TestSupport.pendulumInput(fx(which)))
        assertEquals(9.81, r.gMeasured!!, 9.81 * 0.025)
    }

    @ParameterizedTest
    @ValueSource(strings = ["large", "small"])
    fun dampingWithinFifteenPercent(which: String) {
        val r = solver.solve(TestSupport.pendulumInput(fx(which)))
        assertEquals(0.04, r.dampingGamma!!, 0.04 * 0.15)
    }

    @Test
    fun largeAngleIsFlaggedSmallAngleIsNot() {
        val large = solver.solve(TestSupport.pendulumInput(TestSupport.pendulumLarge))
        val small = solver.solve(TestSupport.pendulumInput(TestSupport.pendulumSmall))
        assertTrue(large.measurementWarnings.any { it.startsWith("Large release angle") })
        assertTrue(small.measurementWarnings.none { it.startsWith("Large release angle") })
        assertTrue(large.periodMeasuredSec!! / large.periodIdealSec!! > 1.005)
        assertTrue(small.periodMeasuredSec!! / small.periodIdealSec!! < 1.005)
    }

    @Test
    fun releaseDetectedFromStaticLock() {
        val lock = solver.detectRelease(TestSupport.pendulumInput(TestSupport.pendulumLarge))
        assertNotNull(lock)
        assertTrue(lock!!.hadStaticLock)
        assertEquals(1.0, lock.releaseTimeSec, 0.05)
    }

    @Test
    fun lengthIsInferredFromGeometry() {
        val inferred = solver.solve(TestSupport.pendulumInput(TestSupport.pendulumSmall))
        val given = solver.solve(TestSupport.pendulumInput(TestSupport.pendulumSmall, withLength = true))
        assertEquals(given.periodIdealSec!!, inferred.periodIdealSec!!, given.periodIdealSec!! * 0.005)
    }

    @Test
    fun curvesStartAtReleaseAndStayNormalized() {
        val r = solver.solve(TestSupport.pendulumInput(TestSupport.pendulumLarge))
        assertEquals(1f, r.idealCurvePoints.first().y, 1e-6f)
        assertTrue(r.measuredCurvePoints.first().y > 0.95f)
        assertTrue(r.measuredCurvePoints.all { it.y in -1f..1f })
        assertTrue(r.rSquared > 0.99, "R² ${r.rSquared}")
    }

    @Test
    fun missingPivotAbstains() {
        val r = solver.solve(TestSupport.pendulumInput(TestSupport.pendulumSmall).copy(pivotPx = null))
        assertTrue(r.confidenceScore < 0.5)
        assertEquals(MisconceptionCode.INSUFFICIENT_DATA, r.misconceptionCode)
        assertNull(r.gMeasured)
    }

    @Test
    fun emptyAndTruncatedTracksAbstain() {
        val empty = solver.solve(PendulumInput(emptyList(), TestSupport.pendulumSmall.pivotPx, 900.0))
        val short = solver.solve(TestSupport.pendulumInput(TestSupport.pendulumSmall).let { it.copy(samples = it.samples.take(70)) })
        for (r in listOf(empty, short)) {
            assertTrue(r.confidenceScore < 0.5)
            assertNull(r.periodMeasuredSec)
        }
    }

    @Test
    fun randomRigs_property() {
        val rng = Random(7)
        repeat(16) { i ->
            val angle = 5.0 + rng.nextDouble() * 30.0
            val length = 0.4 + rng.nextDouble() * 0.6
            val gamma = 0.01 + rng.nextDouble() * 0.07
            val s = TestSupport.syntheticPendulum(angle, length, gamma, seed = i.toLong())
            val r = solver.solve(PendulumInput(s.samples, s.pivot, s.ppm))
            val tag = "angle=%.1f L=%.2f gamma=%.3f".format(angle, length, gamma)
            assertEquals(9.81, r.gMeasured!!, 9.81 * 0.025, tag)
            assertEquals(angle, r.releaseAngleDeg!!, 0.5, tag)
            assertEquals(angle > 15.0, r.measurementWarnings.any { it.startsWith("Large release angle") }, tag)
        }
    }
}
