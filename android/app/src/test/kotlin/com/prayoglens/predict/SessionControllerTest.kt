package com.prayoglens.predict

import com.prayoglens.contracts.AcousticImpactEvent
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.MisconceptionCode
import com.prayoglens.contracts.Point2D
import com.prayoglens.contracts.SessionPhase
import com.prayoglens.predict.capture.CaptureRecording
import com.prayoglens.predict.capture.CaptureSnapshot
import com.prayoglens.predict.capture.CaptureSource
import com.prayoglens.predict.capture.LiveAudioBounceCaptureSource
import com.prayoglens.predict.capture.VisionGate
import com.prayoglens.predict.session.SessionController
import com.prayoglens.predict.sketch.SketchMath
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionControllerTest {

    private val fullOrder = listOf(
        SessionPhase.IDLE, SessionPhase.CALIBRATING, SessionPhase.PREDICTING, SessionPhase.CAPTURING,
        SessionPhase.RELEASING_VISION, SessionPhase.REASONING_SLM, SessionPhase.COACHING,
    )

    /** Records the phase at the moment vision is released. */
    private class RecordingGate(private val phase: () -> SessionPhase) : VisionGate {
        val phasesAtRelease = mutableListOf<SessionPhase>()
        override suspend fun releaseVision() {
            phasesAtRelease += phase()
        }
    }

    private fun TestScope.controller(
        live: (ExperimentType) -> CaptureSource? = { null },
        gate: ((() -> SessionPhase) -> VisionGate)? = null,
    ): Pair<SessionController, RecordingGate?> {
        var c: SessionController? = null
        val recording = if (gate == null) RecordingGate { c!!.state.value.phase } else null
        c = SessionController(
            scope = this,
            sources = AppTestSupport.factory(live),
            visionGate = gate?.invoke { c!!.state.value.phase } ?: recording!!,
            computeDispatcher = StandardTestDispatcher(testScheduler),
        )
        return c to recording
    }

    @Test
    fun demoBounceRunWalksEveryPhaseInOrder() = runTest {
        val (c, gate) = controller()
        c.selectExperiment(ExperimentType.BALL_BOUNCE)
        c.begin()
        assertEquals(900.0, c.state.value.calibration!!.pxPerMeter, 1e-9)
        c.confirmCalibration()
        c.updateSketch(SketchMath.fromKeepFraction(0.6f, ExperimentType.BALL_BOUNCE))
        c.startCapture()
        advanceUntilIdle()

        val s = c.state.value
        assertEquals(SessionPhase.COACHING, s.phase)
        assertEquals(fullOrder, c.phaseLog)
        // Vision was released exactly once, inside RELEASING_VISION, before any reasoning ran.
        assertEquals(listOf(SessionPhase.RELEASING_VISION), gate!!.phasesAtRelease)

        val r = s.result!!
        assertEquals(0.78, r.restitutionE!!, 0.01)
        assertEquals(9.81, r.gMeasured!!, 0.1)
        assertNotNull(r.sketchRmse)
        assertEquals(r.misconceptionCode, s.payload!!.misconceptionCode)
        assertEquals("Your Intuition vs. Nature", s.payload!!.headline)
    }

    @Test
    fun aPredictionThatDecaysTooSlowlyIsDiagnosed() = runTest {
        val (c, _) = controller()
        c.begin(); c.confirmCalibration()
        c.updateSketch(SketchMath.fromKeepFraction(0.97f, ExperimentType.BALL_BOUNCE))
        c.startCapture(); advanceUntilIdle()
        assertEquals(MisconceptionCode.ENERGY_CONSERVATION_ASSUMED, c.state.value.result!!.misconceptionCode)
    }

    @Test
    fun demoPendulumShowsLargeAngleBreakdown() = runTest {
        val (c, _) = controller()
        c.selectExperiment(ExperimentType.DAMPED_PENDULUM)
        c.begin(); c.confirmCalibration()
        c.updateSketch(SketchMath.fromKeepFraction(0.95f, ExperimentType.DAMPED_PENDULUM))
        c.startCapture(); advanceUntilIdle()
        val r = c.state.value.result!!
        assertEquals(ExperimentType.DAMPED_PENDULUM, r.experimentType)
        assertEquals(MisconceptionCode.LARGE_ANGLE_SHM_BREAKDOWN, r.misconceptionCode)
        assertEquals(28.0, r.releaseAngleDeg!!, 0.5)
    }

    @Test
    fun drawnStrokeFlowsThroughTheSamePipeline() = runTest {
        val (c, _) = controller()
        c.begin(); c.confirmCalibration()
        val stroke = (0..60).map { i ->
            val x = i / 60f
            Point2D(x, (1f - x).coerceAtLeast(0f) * kotlin.math.abs(kotlin.math.cos(x * 9f)))
        }
        c.updateSketch(SketchMath.fromStroke(stroke, ExperimentType.BALL_BOUNCE))
        c.startCapture(); advanceUntilIdle()
        assertEquals(SessionPhase.COACHING, c.state.value.phase)
        assertNotNull(c.state.value.result!!.sketchRmse)
    }

    @Test
    fun illegalTransitionsAreRejected() = runTest {
        val (c, _) = controller()
        assertThrows(IllegalStateException::class.java) { c.confirmCalibration() } // IDLE → PREDICTING
        assertThrows(IllegalStateException::class.java) { c.startCapture() } // no source, IDLE
        c.begin()
        assertThrows(IllegalStateException::class.java) { c.startCapture() } // CALIBRATING → CAPTURING
        assertThrows(IllegalStateException::class.java) { c.retest() } // CALIBRATING → CALIBRATING
        assertEquals(SessionPhase.CALIBRATING, c.state.value.phase)
    }

    @Test
    fun inputsAreOnlyAcceptedInTheirPhase() = runTest {
        val (c, _) = controller()
        c.updateSketch(SketchMath.fromKeepFraction(0.5f, ExperimentType.BALL_BOUNCE))
        assertNull(c.state.value.sketch) // ignored in IDLE
        c.begin()
        c.selectExperiment(ExperimentType.DAMPED_PENDULUM)
        c.setDemoMode(false)
        assertEquals(ExperimentType.BALL_BOUNCE, c.state.value.experimentType) // locked after IDLE
        assertTrue(c.state.value.demoMode)
        c.confirmCalibration()
        assertThrows(IllegalArgumentException::class.java) {
            c.updateSketch(SketchMath.fromKeepFraction(0.5f, ExperimentType.DAMPED_PENDULUM))
        }
    }

    @Test
    fun abortMidCaptureCancelsAndReturnsHome() = runTest {
        val (c, gate) = controller()
        c.begin(); c.confirmCalibration()
        c.updateSketch(SketchMath.fromKeepFraction(0.6f, ExperimentType.BALL_BOUNCE))
        c.startCapture()
        advanceTimeBy(1000)
        assertEquals(SessionPhase.CAPTURING, c.state.value.phase)
        c.abort()
        advanceUntilIdle()
        val s = c.state.value
        assertEquals(SessionPhase.IDLE, s.phase)
        assertNull(s.result)
        assertNull(s.capture)
        assertTrue(gate!!.phasesAtRelease.isEmpty())
    }

    @Test
    fun retestStartsAFreshRunOfTheSameExperiment() = runTest {
        val (c, _) = controller()
        c.selectExperiment(ExperimentType.DAMPED_PENDULUM)
        c.begin(); c.confirmCalibration()
        c.updateSketch(SketchMath.fromKeepFraction(0.9f, ExperimentType.DAMPED_PENDULUM))
        c.startCapture(); advanceUntilIdle()
        c.retest()
        val s = c.state.value
        assertEquals(SessionPhase.CALIBRATING, s.phase)
        assertEquals(ExperimentType.DAMPED_PENDULUM, s.experimentType)
        assertNull(s.sketch); assertNull(s.result)
        assertEquals(fullOrder + SessionPhase.CALIBRATING, c.phaseLog)
    }

    @Test
    fun livePendulumIsUnavailableAndSaysWhatToDo() = runTest {
        val (c, _) = controller()
        c.selectExperiment(ExperimentType.DAMPED_PENDULUM)
        c.setDemoMode(false)
        c.begin()
        val s = c.state.value
        assertEquals(SessionPhase.IDLE, s.phase)
        assertTrue(s.notice!!.contains("Demo Replay"))
        assertShameFree(s.notice!!)
    }

    @Test
    fun liveBounceUsesAudioTimingWithoutVision() = runTest {
        val impacts = listOf(0.70, 1.40, 1.95, 2.38, 2.72)
        val (c, _) = controller(live = { type ->
            if (type == ExperimentType.BALL_BOUNCE) {
                LiveAudioBounceCaptureSource(impacts = {
                    flow {
                        var now = 0.0
                        for (t in impacts) {
                            kotlinx.coroutines.delay(((t - now) * 1000).toLong()); now = t
                            emit(AcousticImpactEvent(t, -8f, 28f))
                        }
                        kotlinx.coroutines.awaitCancellation()
                    }
                })
            } else {
                null
            }
        })
        c.setDemoMode(false)
        c.begin()
        assertNull(c.state.value.calibration)
        c.confirmCalibration()
        c.updateSketch(SketchMath.fromKeepFraction(0.6f, ExperimentType.BALL_BOUNCE))
        c.startCapture(); advanceUntilIdle()
        val r = c.state.value.result!!
        assertEquals(SessionPhase.COACHING, c.state.value.phase)
        assertNull(r.gMeasured) // no camera track: g is not claimed
        assertTrue(r.restitutionE!! in 0.7..0.85)
    }

    @Test
    fun microphoneDeniedReturnsHomeWithAShameFreeNotice() = runTest {
        val denied = object : CaptureSource {
            override val experimentType = ExperimentType.BALL_BOUNCE
            override val source = CaptureRecording.Source.LIVE
            override val calibration = null
            override fun capture(): Flow<CaptureSnapshot> = flow { throw SecurityException("RECORD_AUDIO") }
            override fun finishEarly() = Unit
        }
        val (c, gate) = controller(live = { denied })
        c.setDemoMode(false)
        c.begin(); c.confirmCalibration()
        c.updateSketch(SketchMath.fromKeepFraction(0.6f, ExperimentType.BALL_BOUNCE))
        c.startCapture(); advanceUntilIdle()
        val s = c.state.value
        assertEquals(SessionPhase.IDLE, s.phase)
        assertTrue(s.notice!!.contains("microphone"))
        assertShameFree(s.notice!!)
        assertTrue(gate!!.phasesAtRelease.isEmpty())
        assertTrue(!s.demoMode)
    }

    @Test
    fun captureThatEndsWithoutARecordingIsHandled() = runTest {
        val broken = object : CaptureSource {
            override val experimentType = ExperimentType.BALL_BOUNCE
            override val source = CaptureRecording.Source.LIVE
            override val calibration = null
            override fun capture(): Flow<CaptureSnapshot> = flowOf()
            override fun finishEarly() = Unit
        }
        val (c, _) = controller(live = { broken })
        c.setDemoMode(false)
        c.begin(); c.confirmCalibration()
        c.updateSketch(SketchMath.fromKeepFraction(0.6f, ExperimentType.BALL_BOUNCE))
        c.startCapture(); advanceUntilIdle()
        assertEquals(SessionPhase.IDLE, c.state.value.phase)
        assertShameFree(c.state.value.notice!!)
    }

    private fun assertShameFree(text: String) {
        val lower = text.lowercase()
        listOf("wrong", "fail", "bad", "incorrect", "mistake").forEach {
            assertTrue(it !in lower, "\"$it\" in: $text")
        }
    }
}
