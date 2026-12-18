package com.prayoglens.predict

import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.SessionPhase
import com.prayoglens.predict.session.SessionController
import com.prayoglens.predict.stress.StressRunner
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class StressRunnerTest {

    private fun TestScope.controller() = SessionController(
        scope = this,
        sources = AppTestSupport.factory(),
        visionGate = { },
        computeDispatcher = StandardTestDispatcher(testScheduler),
    )

    @Test
    fun runsEveryRequestedCycleThroughPhaseAThenBThenRetest() = runTest {
        val c = controller()
        val log = mutableListOf<String>()
        StressRunner(c, this, log::add).start(ExperimentType.BALL_BOUNCE, cycles = 15)
        advanceUntilIdle()
        assertEquals("START experiment=BALL_BOUNCE cycles=15", log.first())
        val cycles = log.filter { it.startsWith("CYCLE") }
        assertEquals(15, cycles.size)
        assertTrue(cycles.last().startsWith("CYCLE 15/15 ok mode=GROUNDED_TEMPLATE"), cycles.last())
        assertEquals("DONE cycles=15", log.last())
        assertTrue(log.none { it.startsWith("FAIL") })
        assertEquals(SessionPhase.IDLE, c.state.value.phase)
        // 15 full passes = 15 x (CALIBRATING, PREDICTING, CAPTURING, RELEASING_VISION, REASONING_SLM, COACHING).
        val phases = c.phaseLog
        assertEquals(15, phases.count { it == SessionPhase.COACHING })
        assertEquals(15, phases.count { it == SessionPhase.RELEASING_VISION })
        assertEquals(15, phases.count { it == SessionPhase.CALIBRATING })
    }

    @Test
    fun pendulumRunsToo() = runTest {
        val c = controller()
        val log = mutableListOf<String>()
        StressRunner(c, this, log::add).start(ExperimentType.DAMPED_PENDULUM, cycles = 3)
        advanceUntilIdle()
        assertEquals("DONE cycles=3", log.last(), log.toString())
    }

    @Test
    fun aStalledRunReportsFailInsteadOfHanging() = runTest {
        // A source that never produces a result: capture never reaches COACHING.
        val c = SessionController(
            scope = this,
            sources = { _, _ -> object : com.prayoglens.predict.capture.CaptureSource {
                override val experimentType = ExperimentType.BALL_BOUNCE
                override val source = com.prayoglens.predict.capture.CaptureRecording.Source.DEMO_REPLAY
                override val calibration: com.prayoglens.contracts.CalibrationLock? = null
                override fun finishEarly() = Unit
                override fun capture() = kotlinx.coroutines.flow.flow<com.prayoglens.predict.capture.CaptureSnapshot> { kotlinx.coroutines.awaitCancellation() }
            } },
            visionGate = { },
            computeDispatcher = StandardTestDispatcher(testScheduler),
        )
        val log = mutableListOf<String>()
        StressRunner(c, this, log::add, phaseTimeoutMs = 5_000).start(ExperimentType.BALL_BOUNCE, cycles = 2)
        advanceUntilIdle()
        assertTrue(log.last().startsWith("FAIL reason=timeout"), log.toString())
        c.abort()
    }

    @Test
    fun everyTransitionReachesThePhaseCallbackEvenWhenDrivenBackToBack() = runTest {
        val seen = mutableListOf<SessionPhase>()
        val c = SessionController(
            scope = this,
            sources = AppTestSupport.factory(),
            visionGate = { },
            computeDispatcher = StandardTestDispatcher(testScheduler),
            onPhaseChanged = { seen += it },
        )
        c.setDemoMode(true)
        c.begin(); c.confirmCalibration()
        c.updateSketch(com.prayoglens.predict.sketch.SketchMath.fromKeepFraction(0.6f, ExperimentType.BALL_BOUNCE))
        c.startCapture()
        advanceUntilIdle()
        assertEquals(
            listOf(
                SessionPhase.CALIBRATING, SessionPhase.PREDICTING, SessionPhase.CAPTURING,
                SessionPhase.RELEASING_VISION, SessionPhase.REASONING_SLM, SessionPhase.COACHING,
            ),
            seen,
        )
    }
}
