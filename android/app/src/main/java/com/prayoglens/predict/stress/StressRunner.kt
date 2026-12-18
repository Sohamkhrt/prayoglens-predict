package com.prayoglens.predict.stress

import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.SessionPhase
import com.prayoglens.predict.session.SessionController
import com.prayoglens.predict.sketch.SketchMath
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.TimeoutCancellationException
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout

/**
 * Drives [SessionController] through N back-to-back Demo Replay cycles
 * (Phase A → Phase B → Retest) for `scripts/stress_test_adb.sh`. It uses the same public
 * controller calls as the buttons, so it exercises the real state machine, handoff and coach.
 *
 * Progress goes to [log] as `PrayogStress` lines: `START`, `CYCLE i/N ok`, then `DONE` or `FAIL`.
 * Launched only from a debuggable build (see `MainActivity`).
 */
class StressRunner(
    private val controller: SessionController,
    private val scope: CoroutineScope,
    private val log: (String) -> Unit,
    private val phaseTimeoutMs: Long = 120_000,
) {
    fun start(type: ExperimentType, cycles: Int): Job = scope.launch {
        log("START experiment=${type.name} cycles=$cycles")
        try {
            if (controller.state.value.phase != SessionPhase.IDLE) controller.abort()
            controller.setDemoMode(true)
            controller.selectExperiment(type)
            controller.begin()
            for (i in 1..cycles) {
                await(SessionPhase.CALIBRATING)
                controller.confirmCalibration()
                await(SessionPhase.PREDICTING)
                controller.updateSketch(SketchMath.fromKeepFraction(0.6f, type))
                controller.startCapture()
                await(SessionPhase.COACHING)
                val reply = controller.state.value.coachReply
                log("CYCLE $i/$cycles ok mode=${reply?.mode?.name ?: "none"} reason=${reply?.reason?.name ?: "none"}")
                if (i < cycles) controller.retest()
            }
            controller.abort()
            log("DONE cycles=$cycles")
        } catch (e: TimeoutCancellationException) {
            log("FAIL reason=timeout phase=${controller.state.value.phase}")
        } catch (e: Exception) {
            log("FAIL reason=${e.javaClass.simpleName} message=${e.message?.replace(' ', '_')}")
        }
    }

    private suspend fun await(phase: SessionPhase) {
        withTimeout(phaseTimeoutMs) { controller.state.first { it.phase == phase } }
    }
}
