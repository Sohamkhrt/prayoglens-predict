package com.prayoglens.predict.session

import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.MassProbeAnswer
import com.prayoglens.contracts.PhysicsResult
import com.prayoglens.contracts.SketchPrediction
import com.prayoglens.contracts.SocraticPromptPayload
import com.prayoglens.physics.BounceInput
import com.prayoglens.physics.BouncePhysicsSolver
import com.prayoglens.physics.MisconceptionDiagnoser
import com.prayoglens.physics.PendulumInput
import com.prayoglens.physics.PendulumPhysicsSolver
import com.prayoglens.predict.capture.CaptureRecording

data class Analysis(val result: PhysicsResult, val payload: SocraticPromptPayload)

/** Recording → deterministic `:core-physics` truth → diagnosis → grounded coach payload. */
class PhysicsPipeline(
    private val bounceSolver: BouncePhysicsSolver = BouncePhysicsSolver(),
    private val pendulumSolver: PendulumPhysicsSolver = PendulumPhysicsSolver(),
    private val diagnoser: MisconceptionDiagnoser = MisconceptionDiagnoser(),
) {
    fun analyze(recording: CaptureRecording, sketch: SketchPrediction?, massProbe: MassProbeAnswer?): Analysis {
        val raw = when (recording.experimentType) {
            ExperimentType.BALL_BOUNCE -> bounceSolver.solve(
                BounceInput(
                    impactTimesSec = recording.impacts.map { it.timestampSec },
                    trajectory = recording.samples,
                    pxPerMeter = recording.pxPerMeter,
                    floorYPx = recording.floorYPx,
                    fps = recording.fps,
                ),
            )
            ExperimentType.DAMPED_PENDULUM -> pendulumSolver.solve(
                PendulumInput(
                    samples = recording.samples,
                    pivotPx = recording.pivotPx,
                    pxPerMeter = recording.pxPerMeter,
                    lengthM = recording.lengthM,
                ),
            )
        }
        val diagnosed = diagnoser.diagnose(raw, sketch, massProbe)
        return Analysis(diagnosed, diagnoser.buildSocraticPayload(diagnosed))
    }
}
