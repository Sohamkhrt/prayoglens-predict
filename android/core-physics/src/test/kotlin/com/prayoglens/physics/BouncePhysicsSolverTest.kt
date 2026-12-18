package com.prayoglens.physics

import com.prayoglens.contracts.MisconceptionCode
import com.prayoglens.contracts.TrajectorySample
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.util.Random
import kotlin.math.abs
import kotlin.math.pow

class BouncePhysicsSolverTest {

    private val solver = BouncePhysicsSolver()
    private val gt = TestSupport.bounce.groundTruth

    @Test
    fun audioOnlyRestitutionWithinTwoHundredths() {
        val r = solver.solve(BounceInput(impactTimesSec = gt.impactTimesSec))
        assertEquals(0.78, r.restitutionE!!, 0.02)
        assertTrue(r.confidenceScore >= 0.9, "confidence ${r.confidenceScore}")
    }

    @Test
    fun energyLossFollowsRestitution() {
        val r = solver.solve(BounceInput(impactTimesSec = gt.impactTimesSec))
        val e = r.restitutionE!!
        assertEquals((1 - e * e) * 100, r.energyLossPct!!, 1e-9)
        assertEquals((1 - 0.78 * 0.78) * 100, r.energyLossPct!!, 2.0)
    }

    @Test
    fun audioOnlyDoesNotInventGravity() {
        val r = solver.solve(BounceInput(impactTimesSec = gt.impactTimesSec))
        assertNull(r.gMeasured)
        assertTrue(r.measurementWarnings.any { it.startsWith("g not measured") })
    }

    @Test
    fun apexHeightsFollowEighthGDeltaTSquared() {
        val heights = solver.apexHeights(gt.impactTimesSec)
        assertEquals(gt.apexHeightsM.size - 1, heights.size)
        heights.forEachIndexed { i, h -> assertEquals(gt.apexHeightsM[i], h, gt.apexHeightsM[i] * 0.02, "apex $i") }
    }

    @Test
    fun visionGravityWithinTwoAndAHalfPercent() {
        val r = solver.solve(TestSupport.bounceVisionInput())
        assertEquals(9.81, r.gMeasured!!, 9.81 * 0.025)
    }

    @Test
    fun visionOnlyMeasuresBothGravityAndRestitution() {
        val r = solver.solve(TestSupport.bounceVisionInput(withAudio = false))
        assertEquals(9.81, r.gMeasured!!, 9.81 * 0.025)
        assertEquals(0.78, r.restitutionE!!, 0.02)
    }

    @Test
    fun visionWithoutFloorLineStillMeasuresGravity() {
        val r = solver.solve(TestSupport.bounceVisionInput(withFloor = false))
        assertEquals(9.81, r.gMeasured!!, 9.81 * 0.025)
    }

    @Test
    fun fusedAudioAndVisionAgree() {
        val r = solver.solve(TestSupport.bounceVisionInput())
        assertTrue(r.measurementWarnings.none { it.contains("disagree") }, r.measurementWarnings.toString())
        assertTrue(r.confidenceScore >= 0.9)
        assertTrue(r.rSquared > 0.99, "R² ${r.rSquared}")
    }

    @Test
    fun droppedFramesAreReportedAndBridged() {
        val r = solver.solve(TestSupport.bounceVisionInput())
        assertTrue(r.measurementWarnings.any { it.startsWith("3 camera frame") }, r.measurementWarnings.toString())
        assertTrue(r.measuredCurvePoints.all { it.y.isFinite() && it.x.isFinite() })
    }

    @Test
    fun constantAudioLatencyCancelsOut() {
        val base = solver.solve(BounceInput(impactTimesSec = gt.impactTimesSec)).restitutionE!!
        val shifted = solver.solve(BounceInput(impactTimesSec = gt.impactTimesSec.map { it + 0.137 })).restitutionE!!
        assertEquals(base, shifted, 1e-9)
    }

    @Test
    fun echoesInsideRefractoryWindowAreIgnored() {
        val withEchoes = gt.impactTimesSec.flatMap { listOf(it, it + 0.025) }
        val r = solver.solve(BounceInput(impactTimesSec = withEchoes))
        assertEquals(0.78, r.restitutionE!!, 0.02)
    }

    @Test
    fun jitteredTimestampsStayAccurate_property() {
        repeat(50) { seed ->
            val rng = Random(seed.toLong())
            val noisy = gt.impactTimesSec.map { it + (rng.nextDouble() * 4 - 2) / 1000.0 }
            val e = solver.solve(BounceInput(impactTimesSec = noisy)).restitutionE
            assertNotNull(e, "seed $seed")
            assertEquals(0.78, e!!, 0.03, "seed $seed")
        }
    }

    @Test
    fun randomBallsAndHeights_property() {
        val rng = Random(42)
        repeat(40) {
            val eTrue = 0.55 + rng.nextDouble() * 0.37
            val h0 = 0.5 + rng.nextDouble()
            val impacts = TestSupport.bounceImpacts(eTrue, h0).map { it + (rng.nextDouble() - 0.5) / 1000.0 }
            val r = solver.solve(BounceInput(impactTimesSec = impacts))
            assertEquals(eTrue, r.restitutionE!!, 0.02, "e=$eTrue h0=$h0")
            assertEquals((1 - eTrue * eTrue) * 100, r.energyLossPct!!, 3.0)
        }
    }

    @Test
    fun curvesAreNormalizedAndOrdered() {
        val r = solver.solve(TestSupport.bounceVisionInput())
        for (curve in listOf(r.measuredCurvePoints, r.idealCurvePoints)) {
            assertTrue(curve.size >= 100)
            assertEquals(0f, curve.first().x)
            assertEquals(1f, curve.last().x)
            assertTrue(curve.zipWithNext().all { (a, b) -> b.x > a.x })
            assertTrue(curve.all { it.y in 0f..1f })
        }
    }

    @Test
    fun idealGhostKeepsFullHeightAndMeasuredPeaksDecayGeometrically() {
        val r = solver.solve(TestSupport.bounceVisionInput())
        val diag = MisconceptionDiagnoser()
        val idealPeaks = diag.extractPeaks(r.idealCurvePoints, absolute = false)
        assertTrue(idealPeaks.isNotEmpty())
        idealPeaks.forEach { assertEquals(1.0, it, 0.01) }
        val measuredPeaks = diag.extractPeaks(r.measuredCurvePoints, absolute = false)
        assertEquals(4, measuredPeaks.size)
        measuredPeaks.forEachIndexed { i, p -> assertEquals(0.78.pow(2 * (i + 1)), p, 0.03, "peak $i") }
    }

    @Test
    fun emptyInputAbstainsCleanly() {
        val r = solver.solve(BounceInput())
        assertTrue(r.confidenceScore < 0.5)
        assertEquals(MisconceptionCode.INSUFFICIENT_DATA, r.misconceptionCode)
        assertNull(r.restitutionE)
        assertNull(r.gMeasured)
        assertTrue(r.measuredCurvePoints.isEmpty())
        assertTrue(r.measurementWarnings.isNotEmpty())
    }

    @Test
    fun twoImpactsAreNotEnough() {
        val r = solver.solve(BounceInput(impactTimesSec = gt.impactTimesSec.take(2)))
        assertTrue(r.confidenceScore < 0.5)
        assertNull(r.restitutionE)
    }

    @Test
    fun garbageTimestampsAreSanitized() {
        val dirty = listOf(Double.NaN, -1.0, Double.POSITIVE_INFINITY) + gt.impactTimesSec.reversed()
        val r = solver.solve(BounceInput(impactTimesSec = dirty))
        assertEquals(0.78, r.restitutionE!!, 0.02)
    }

    @Test
    fun growingIntervalsAreRejectedAsUnphysical() {
        val superElastic = listOf(0.5, 0.8, 1.2, 1.7, 2.3)
        val r = solver.solve(BounceInput(impactTimesSec = superElastic))
        assertTrue(r.confidenceScore < 0.5)
        assertNull(r.restitutionE)
        assertTrue(r.measurementWarnings.any { it.contains("outside the physical range") })
    }

    @Test
    fun uncalibratedTrackFallsBackToAudio() {
        val r = solver.solve(TestSupport.bounceVisionInput().copy(pxPerMeter = null))
        assertNull(r.gMeasured)
        assertEquals(0.78, r.restitutionE!!, 0.02)
        assertTrue(r.measurementWarnings.any { it.contains("no in-plane calibration") })
    }

    @Test
    fun corruptedTrackWithoutAudioAbstains() {
        val blank = TestSupport.bounce.samples.map { TrajectorySample(it.frameIndex, it.tSec, null, null) }
        val r = solver.solve(BounceInput(trajectory = blank, pxPerMeter = 900.0))
        assertTrue(r.confidenceScore < 0.5)
        assertEquals(MisconceptionCode.INSUFFICIENT_DATA, r.misconceptionCode)
        assertTrue(abs(r.rSquared) < 1e-12)
    }
}
