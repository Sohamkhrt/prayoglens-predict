package com.prayoglens.predict

import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.MisconceptionCode
import com.prayoglens.contracts.PhysicsResult
import com.prayoglens.contracts.Point2D
import com.prayoglens.contracts.SocraticPromptPayload
import com.prayoglens.physics.SocraticPayloadBuilder

object TestPayloads {
    val curve = listOf(Point2D(0f, 1f), Point2D(0.3f, 0.5f), Point2D(0.6f, 0.2f), Point2D(1f, 0f))

    fun bounceResult() = PhysicsResult(
        experimentType = ExperimentType.BALL_BOUNCE,
        gMeasured = 9.81, restitutionE = 0.78, energyLossPct = (1 - 0.78 * 0.78) * 100,
        dampingGamma = null, releaseAngleDeg = null, periodMeasuredSec = null, periodIdealSec = null,
        rSquared = 0.98, sketchRmse = 0.12, idealCurvePoints = curve, measuredCurvePoints = curve,
        misconceptionCode = MisconceptionCode.LINEAR_BOUNCE_DECAY, confidenceScore = 0.9, measurementWarnings = emptyList(),
    )

    fun bounce(): SocraticPromptPayload = SocraticPayloadBuilder.build(bounceResult())
}
