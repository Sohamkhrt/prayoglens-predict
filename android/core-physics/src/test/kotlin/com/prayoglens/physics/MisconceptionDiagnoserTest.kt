package com.prayoglens.physics

import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.MassProbeAnswer
import com.prayoglens.contracts.MisconceptionCode
import com.prayoglens.contracts.PhysicsResult
import com.prayoglens.contracts.SketchPrediction
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.pow

class MisconceptionDiagnoserTest {

    private val diagnoser = MisconceptionDiagnoser()
    private val bounce: PhysicsResult by lazy { BouncePhysicsSolver().solve(TestSupport.bounceVisionInput()) }
    private val pendLarge: PhysicsResult by lazy { PendulumPhysicsSolver().solve(TestSupport.pendulumInput(TestSupport.pendulumLarge)) }
    private val pendSmall: PhysicsResult by lazy { PendulumPhysicsSolver().solve(TestSupport.pendulumInput(TestSupport.pendulumSmall)) }

    private val flatSwings = TestSupport.peaksSketch(ExperimentType.DAMPED_PENDULUM, List(9) { 1.0 })

    @Test
    fun equalStepPeaksAreLinearBounceDecay() {
        val sketch = TestSupport.peaksSketch(ExperimentType.BALL_BOUNCE, listOf(0.8, 0.6, 0.4, 0.2))
        assertEquals(MisconceptionCode.LINEAR_BOUNCE_DECAY, diagnoser.diagnose(bounce, sketch).misconceptionCode)
    }

    @Test
    fun drawnLinearCurveIsLinearBounceDecay() {
        val sketch = TestSupport.drawnBounceSketch(listOf(0.8, 0.6, 0.4, 0.2))
        val r = diagnoser.diagnose(bounce, sketch)
        assertEquals(MisconceptionCode.LINEAR_BOUNCE_DECAY, r.misconceptionCode)
        assertTrue(r.sketchRmse!! > 0.1)
    }

    @Test
    fun fullHeightBouncesAssumeEnergyConservation() {
        val sketch = TestSupport.drawnBounceSketch(listOf(1.0, 1.0, 1.0, 1.0))
        assertEquals(MisconceptionCode.ENERGY_CONSERVATION_ASSUMED, diagnoser.diagnose(bounce, sketch).misconceptionCode)
    }

    @Test
    fun sketchMatchingNatureIsAccurate() {
        val sketch = SketchPrediction(ExperimentType.BALL_BOUNCE, bounce.measuredCurvePoints, emptyList())
        val r = diagnoser.diagnose(bounce, sketch)
        assertEquals(MisconceptionCode.ACCURATE_INTUITION, r.misconceptionCode)
        assertEquals(0.0, r.sketchRmse!!, 1e-6)
    }

    @Test
    fun geometricPeakTapsNearMeasuredRatioAreAccurate() {
        val e2 = bounce.restitutionE!!.pow(2)
        val sketch = TestSupport.peaksSketch(ExperimentType.BALL_BOUNCE, (1..4).map { e2.pow(it) + 0.02 })
        assertEquals(MisconceptionCode.ACCURATE_INTUITION, diagnoser.diagnose(bounce, sketch).misconceptionCode)
    }

    @Test
    fun heavierFallsFasterBeliefIsSurfaced() {
        val accurate = SketchPrediction(ExperimentType.BALL_BOUNCE, bounce.measuredCurvePoints, emptyList())
        assertEquals(
            MisconceptionCode.MASS_FALL_FALLACY,
            diagnoser.diagnose(bounce, accurate, MassProbeAnswer.HEAVIER_FASTER).misconceptionCode,
        )
        assertEquals(
            MisconceptionCode.ACCURATE_INTUITION,
            diagnoser.diagnose(bounce, accurate, MassProbeAnswer.SAME).misconceptionCode,
        )
    }

    @Test
    fun noSketchMeansNoDiagnosisUnlessProbeAnswered() {
        val none = diagnoser.diagnose(bounce, null)
        assertEquals(MisconceptionCode.INSUFFICIENT_DATA, none.misconceptionCode)
        assertNull(none.sketchRmse)
        assertEquals(MisconceptionCode.MASS_FALL_FALLACY, diagnoser.diagnose(bounce, null, MassProbeAnswer.HEAVIER_FASTER).misconceptionCode)
    }

    @Test
    fun largeAnglePendulumBreaksShm() {
        assertEquals(MisconceptionCode.LARGE_ANGLE_SHM_BREAKDOWN, diagnoser.diagnose(pendLarge, flatSwings).misconceptionCode)
        assertEquals(MisconceptionCode.LARGE_ANGLE_SHM_BREAKDOWN, diagnoser.diagnose(pendLarge, null).misconceptionCode)
    }

    @Test
    fun smallAngleFlatSwingsAreUndampedExpectationNotLargeAngle() {
        val r = diagnoser.diagnose(pendSmall, flatSwings)
        assertEquals(MisconceptionCode.UNDAMPED_IDEAL_EXPECTATION, r.misconceptionCode)
        assertNotEquals(MisconceptionCode.LARGE_ANGLE_SHM_BREAKDOWN, r.misconceptionCode)
    }

    @Test
    fun smallAngleDecayingSketchIsAccurate() {
        val measured = diagnoser.extractPeaks(pendSmall.measuredCurvePoints, absolute = true)
        assertTrue(measured.size >= 8, "found ${measured.size} swing peaks")
        val sketch = TestSupport.peaksSketch(ExperimentType.DAMPED_PENDULUM, measured)
        assertEquals(MisconceptionCode.ACCURATE_INTUITION, diagnoser.diagnose(pendSmall, sketch).misconceptionCode)
    }

    @Test
    fun smallAngleNeverTriggersLargeAngle_property() {
        val sketches = listOf(
            flatSwings,
            TestSupport.peaksSketch(ExperimentType.DAMPED_PENDULUM, List(9) { 1.0 - 0.1 * it }),
            TestSupport.peaksSketch(ExperimentType.DAMPED_PENDULUM, List(9) { 0.5 }),
            null,
        )
        for (s in sketches) {
            assertNotEquals(MisconceptionCode.LARGE_ANGLE_SHM_BREAKDOWN, diagnoser.diagnose(pendSmall, s).misconceptionCode)
            assertEquals(MisconceptionCode.LARGE_ANGLE_SHM_BREAKDOWN, diagnoser.diagnose(pendLarge, s).misconceptionCode)
        }
    }

    @Test
    fun abstainedMeasurementIsNeverDiagnosed() {
        val abstained = BouncePhysicsSolver().solve(BounceInput())
        val sketch = TestSupport.drawnBounceSketch(listOf(0.8, 0.6, 0.4, 0.2))
        val r = diagnoser.diagnose(abstained, sketch, MassProbeAnswer.HEAVIER_FASTER)
        assertEquals(MisconceptionCode.INSUFFICIENT_DATA, r.misconceptionCode)
        assertNull(r.sketchRmse)
    }

    @Test
    fun sketchForTheOtherExperimentIsIgnored() {
        val r = diagnoser.diagnose(bounce, flatSwings)
        assertEquals(MisconceptionCode.INSUFFICIENT_DATA, r.misconceptionCode)
        assertTrue(r.measurementWarnings.any { it.contains("different experiment") })
    }

    @Test
    fun rmseGrowsAsTheSketchDrifts_property() {
        var previous = -1.0
        for (scale in listOf(1.0, 0.9, 0.75, 0.5, 0.25)) {
            val pts = bounce.measuredCurvePoints.map { it.copy(y = it.y * scale.toFloat()) }
            val rmse = diagnoser.diagnose(bounce, SketchPrediction(ExperimentType.BALL_BOUNCE, pts, emptyList())).sketchRmse!!
            assertTrue(rmse > previous, "scale $scale rmse $rmse previous $previous")
            previous = rmse
        }
    }
}
