package com.prayoglens.slm

import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.MisconceptionCode
import com.prayoglens.contracts.PhysicsResult
import com.prayoglens.contracts.Point2D
import com.prayoglens.contracts.SocraticPromptPayload
import com.prayoglens.physics.SocraticPayloadBuilder

/** Results shaped like the solvers' output on the golden fixtures. */
object TestResults {
    private val curve = listOf(Point2D(0f, 1f), Point2D(0.5f, 0.4f), Point2D(1f, 0f))

    fun bounce(code: MisconceptionCode = MisconceptionCode.LINEAR_BOUNCE_DECAY, confidence: Double = 0.9) = PhysicsResult(
        experimentType = ExperimentType.BALL_BOUNCE,
        gMeasured = 9.81, restitutionE = 0.78, energyLossPct = (1 - 0.78 * 0.78) * 100,
        dampingGamma = null, releaseAngleDeg = null, periodMeasuredSec = null, periodIdealSec = null,
        rSquared = 0.98, sketchRmse = 0.12, idealCurvePoints = curve, measuredCurvePoints = curve,
        misconceptionCode = code, confidenceScore = confidence, measurementWarnings = emptyList(),
    )

    fun pendulum(code: MisconceptionCode = MisconceptionCode.LARGE_ANGLE_SHM_BREAKDOWN, confidence: Double = 0.9) = PhysicsResult(
        experimentType = ExperimentType.DAMPED_PENDULUM,
        gMeasured = null, restitutionE = null, energyLossPct = null,
        dampingGamma = 0.04, releaseAngleDeg = 28.0, periodMeasuredSec = 1.7567, periodIdealSec = 1.7373,
        rSquared = 0.99, sketchRmse = 0.1, idealCurvePoints = curve, measuredCurvePoints = curve,
        misconceptionCode = code, confidenceScore = confidence, measurementWarnings = emptyList(),
    )

    fun payload(r: PhysicsResult): SocraticPromptPayload = SocraticPayloadBuilder.build(r)

    val bouncePayload get() = payload(bounce())
    val pendulumPayload get() = payload(pendulum())

    /** One result per misconception the builder can produce, with its experiment. */
    fun allCases(): List<PhysicsResult> = listOf(
        bounce(MisconceptionCode.LINEAR_BOUNCE_DECAY),
        bounce(MisconceptionCode.ENERGY_CONSERVATION_ASSUMED),
        bounce(MisconceptionCode.MASS_FALL_FALLACY),
        bounce(MisconceptionCode.ACCURATE_INTUITION),
        bounce(MisconceptionCode.INSUFFICIENT_DATA),
        bounce(MisconceptionCode.LINEAR_BOUNCE_DECAY, confidence = 0.2),
        pendulum(MisconceptionCode.LARGE_ANGLE_SHM_BREAKDOWN),
        pendulum(MisconceptionCode.UNDAMPED_IDEAL_EXPECTATION),
        pendulum(MisconceptionCode.ACCURATE_INTUITION),
        pendulum(MisconceptionCode.INSUFFICIENT_DATA),
        pendulum(MisconceptionCode.LARGE_ANGLE_SHM_BREAKDOWN, confidence = 0.2),
    )
}
