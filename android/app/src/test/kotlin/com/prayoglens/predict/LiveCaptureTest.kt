package com.prayoglens.predict

import com.prayoglens.contracts.AcousticImpactEvent
import com.prayoglens.contracts.CalibrationLock
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.SessionPhase
import com.prayoglens.contracts.TrajectoryFixture
import com.prayoglens.predict.capture.CaptureSourceFactoryImpl
import com.prayoglens.predict.capture.LiveAudioBounceCaptureSource
import com.prayoglens.predict.capture.LivePendulumCaptureSource
import com.prayoglens.predict.capture.TimelineAligner
import com.prayoglens.predict.capture.VisionGate
import com.prayoglens.predict.session.PhysicsPipeline
import com.prayoglens.predict.session.SessionController
import com.prayoglens.predict.sketch.SketchMath
import com.prayoglens.predict.vision.VisionRecorder
import com.prayoglens.predict.vision.VisionRecording
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

/**
 * Stands in for the camera side of a live run: returns a prepared track (from the golden
 * fixtures) when recording stops, and records how it was driven.
 */
private class ScriptedRecorder(
    private val track: VisionRecording,
    override val calibration: CalibrationLock?,
) : VisionRecorder {
    var started = 0; private set
    var stopped = 0; private set
    override fun startRecording() { started++ }
    override fun recordedCount(): Int = if (started > stopped) track.samples.size / 2 else track.samples.size
    override fun stopRecording(): VisionRecording { stopped++; return track }
}

@OptIn(ExperimentalCoroutinesApi::class)
class LiveCaptureTest {
    private val bounce: TrajectoryFixture = AppTestSupport.fixtures.trajectory(ExperimentType.BALL_BOUNCE)
    private val pendulum: TrajectoryFixture = AppTestSupport.fixtures.trajectory(ExperimentType.DAMPED_PENDULUM)
    private val impactTimes = bounce.groundTruth.impactTimesSec

    private fun lock(f: TrajectoryFixture) = CalibrationLock(f.pxPerMeter, 0.95f, f.referenceObjectMm, 1L)

    /** The bounce fixture as the camera would record it: its clock lags the microphone by [lagSec]. */
    private fun bounceTrack(lagSec: Double) = VisionRecording(
        samples = TimelineAligner.shift(bounce.samples, lagSec),
        fps = bounce.fps,
        imageWidthPx = bounce.imageWidthPx,
        imageHeightPx = bounce.imageHeightPx,
        calibration = lock(bounce),
        pivotPx = null,
        lengthM = null,
    )

    private fun impactsFlow(times: List<Double>): () -> Flow<AcousticImpactEvent> = {
        flow {
            var now = 0.0
            for (t in times) {
                delay(((t - now) * 1000).toLong()); now = t
                emit(AcousticImpactEvent(t, -8f, 28f))
            }
            awaitCancellation()
        }
    }

    @Test
    fun cameraFloorTouchesLineUpWithTheMicrophonesImpacts() {
        val touches = TimelineAligner.floorTouchTimes(bounce.samples)
        assertTrue(touches.size >= 4, "found ${touches.size} floor touches")
        for (t in touches) {
            val nearest = impactTimes.minBy { abs(it - t) }
            assertTrue(abs(nearest - t) < 1.0 / 60 + 1e-9, "touch at %.3f s vs impact %.3f s".format(t, nearest))
        }
        for (lag in listOf(-0.09, -0.03, 0.05, 0.12)) {
            val offset = checkNotNull(TimelineAligner.offsetSec(TimelineAligner.shift(bounce.samples, lag), impactTimes))
            assertEquals(-lag, offset, 0.012, "lag $lag")
        }
        assertNull(TimelineAligner.offsetSec(bounce.samples, emptyList()))
        assertNull(TimelineAligner.offsetSec(bounce.samples, listOf(0.7)), "one bounce is not enough to align")
    }

    @Test
    fun liveBounceFusesTheCameraTrackSoGravityIsMeasured() = runTest {
        val recorder = ScriptedRecorder(bounceTrack(lagSec = 0.07), lock(bounce))
        val src = LiveAudioBounceCaptureSource(impactsFlow(impactTimes), recorder)
        assertEquals(900.0, src.calibration!!.pxPerMeter)
        val snaps = src.capture().toList()
        assertTrue(snaps.dropLast(1).any { it.liveFrames > 0 }, "telemetry shows frames while recording")
        val rec = snaps.last().recording!!
        assertEquals(1, recorder.started); assertEquals(1, recorder.stopped)
        assertEquals(5, rec.impacts.size)
        assertEquals(900.0, rec.pxPerMeter)
        // Re-aligned onto the microphone timeline.
        assertEquals(bounce.samples.first().tSec, rec.samples.first().tSec, 0.012)

        val analysis = PhysicsPipeline().analyze(rec, SketchMath.fromKeepFraction(0.6f, ExperimentType.BALL_BOUNCE), null)
        val g = checkNotNull(analysis.result.gMeasured) { "g should come from the camera track" }
        assertEquals(9.81, g, 0.3)
        assertEquals(0.78, analysis.result.restitutionE!!, 0.02)
    }

    @Test
    fun liveBounceWithoutACalibratedCameraStaysAudioOnly() = runTest {
        val recorder = ScriptedRecorder(bounceTrack(0.0), calibration = null)
        val rec = LiveAudioBounceCaptureSource(impactsFlow(impactTimes), recorder).capture().toList().last().recording!!
        assertEquals(0, recorder.started, "an uncalibrated camera is not recorded")
        assertTrue(rec.samples.isEmpty())
        assertNull(rec.pxPerMeter)
        assertNull(PhysicsPipeline().analyze(rec, null, null).result.gMeasured)
    }

    private fun pendulumTrack(samples: Int = pendulum.samples.size) = VisionRecording(
        samples = pendulum.samples.take(samples),
        fps = pendulum.fps,
        imageWidthPx = pendulum.imageWidthPx,
        imageHeightPx = pendulum.imageHeightPx,
        calibration = lock(pendulum),
        pivotPx = pendulum.pivotPx,
        lengthM = pendulum.groundTruth.lengthM,
    )

    @Test
    fun livePendulumRecordsUntilDoneAndMeasuresThePeriod() = runTest {
        val recorder = ScriptedRecorder(pendulumTrack(), lock(pendulum))
        val src = LivePendulumCaptureSource(recorder, maxSec = 2.0)
        val rec = src.capture().toList().last().recording!!
        assertEquals(1, recorder.started); assertEquals(1, recorder.stopped)
        assertEquals(pendulum.pivotPx, rec.pivotPx)
        assertEquals(0.75, rec.lengthM!!, 1e-9)
        val result = PhysicsPipeline().analyze(rec, null, null).result
        val truth = checkNotNull(pendulum.groundTruth.periodMeasuredSec)
        assertEquals(truth, result.periodMeasuredSec!!, truth * 0.01)
        assertEquals(28.0, result.releaseAngleDeg!!, 1.0)
    }

    @Test
    fun livePendulumRefusesToAnalyseATrackThatBarelyExists() = runTest {
        val recorder = ScriptedRecorder(pendulumTrack(samples = 12), lock(pendulum))
        val e = assertThrows(IllegalStateException::class.java) {
            kotlinx.coroutines.runBlocking { LivePendulumCaptureSource(recorder, maxSec = 0.1).capture().toList() }
        }
        assertTrue(e.message!!.contains("12 frames"))
        val uncalibrated = ScriptedRecorder(pendulumTrack(), calibration = null)
        assertThrows(IllegalStateException::class.java) {
            kotlinx.coroutines.runBlocking { LivePendulumCaptureSource(uncalibrated, maxSec = 0.1).capture().toList() }
        }
        assertEquals(0, uncalibrated.started)
    }

    @Test
    fun livePendulumSessionWaitsForTheBadgeLockThenRunsToCoaching() = runTest {
        var cal: CalibrationLock? = null
        val track = pendulumTrack()
        val recorder = object : VisionRecorder {
            override val calibration get() = cal
            override fun startRecording() = Unit
            override fun recordedCount() = track.samples.size
            override fun stopRecording() = track
        }
        val releasedAt = mutableListOf<SessionPhase>()
        var controller: SessionController? = null
        val factory = CaptureSourceFactoryImpl(AppTestSupport.fixtures, recorder) { impactsFlow(emptyList())() }
        val c = SessionController(
            scope = this,
            sources = { type, demo -> if (type == ExperimentType.DAMPED_PENDULUM && !demo) LivePendulumCaptureSource(recorder, maxSec = 1.0) else factory.create(type, demo) },
            visionGate = VisionGate { releasedAt += controller!!.state.value.phase },
            computeDispatcher = StandardTestDispatcher(testScheduler),
        )
        controller = c
        c.selectExperiment(ExperimentType.DAMPED_PENDULUM)
        c.setDemoMode(false)
        c.begin()
        assertEquals(SessionPhase.CALIBRATING, c.state.value.phase)
        c.confirmCalibration()
        assertEquals(SessionPhase.CALIBRATING, c.state.value.phase, "no badge lock yet: must not move on")

        cal = lock(pendulum)
        c.lockCalibration(cal!!)
        assertEquals(900.0, c.state.value.calibration!!.pxPerMeter)
        c.confirmCalibration()
        assertEquals(SessionPhase.PREDICTING, c.state.value.phase)
        c.lockCalibration(CalibrationLock(1.0, 0f, 1.0, 0)) // ignored outside CALIBRATING
        assertEquals(900.0, c.state.value.calibration!!.pxPerMeter)

        c.updateSketch(SketchMath.fromKeepFraction(0.9f, ExperimentType.DAMPED_PENDULUM))
        c.startCapture(); advanceUntilIdle()
        assertEquals(SessionPhase.COACHING, c.state.value.phase)
        assertEquals(listOf(SessionPhase.RELEASING_VISION), releasedAt)
        assertNotNull(c.state.value.result!!.periodMeasuredSec)
    }

    @Test
    fun factoryBuildsLiveSourcesForBothExperiments() {
        val recorder = ScriptedRecorder(pendulumTrack(), lock(pendulum))
        val f = CaptureSourceFactoryImpl(AppTestSupport.fixtures, recorder) { impactsFlow(emptyList())() }
        assertTrue(f.create(ExperimentType.BALL_BOUNCE, demo = false) is LiveAudioBounceCaptureSource)
        assertTrue(f.create(ExperimentType.DAMPED_PENDULUM, demo = false) is LivePendulumCaptureSource)
        val noCamera = CaptureSourceFactoryImpl(AppTestSupport.fixtures, null) { impactsFlow(emptyList())() }
        assertNull(noCamera.create(ExperimentType.DAMPED_PENDULUM, demo = false))
    }
}
