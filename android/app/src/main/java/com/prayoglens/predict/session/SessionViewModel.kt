package com.prayoglens.predict.session

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.prayoglens.audio.CurveSonifier
import com.prayoglens.audio.CurveSonifierPlayer
import com.prayoglens.audio.LiveAudioCaptureEngine
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.SessionPhase
import com.prayoglens.predict.camera.CameraSession
import com.prayoglens.predict.capture.CaptureSourceFactoryImpl
import com.prayoglens.predict.capture.DemoFixtures
import com.prayoglens.predict.capture.VisionGate
import com.prayoglens.predict.sketch.SketchMath
import com.prayoglens.predict.vision.LiveVision
import com.prayoglens.predict.vision.TrackerFactory
import com.prayoglens.vision.HybridObjectTracker
import com.prayoglens.vision.LiteRtBackends
import com.prayoglens.vision.NeuralDetector
import com.prayoglens.vision.TargetKind
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Android host for [SessionController]; also owns the camera session, the live vision tracker
 * and the sonifier player.
 */
class SessionViewModel(app: Application) : AndroidViewModel(app) {

    /** Live tracker owner. The delegate cascade (NPU → GPU → XNNPACK → CV) runs on the first frame. */
    val vision = LiveVision(
        TrackerFactory { kind ->
            val selection = LiteRtBackends.select(app)
            TrackerFactory.Created(
                HybridObjectTracker(kind, selection.runner?.let { NeuralDetector(it) }),
                selection.hudLine,
            )
        },
    )

    val camera = CameraSession(app, vision)

    private val fixtures = DemoFixtures { name -> app.assets.open(name) }
    private val liveAudio = LiveAudioCaptureEngine(app)

    /** RELEASING_VISION: unbind the camera (stops frames), then free the tracker and its model. */
    private val visionGate = VisionGate {
        camera.releaseVision()
        vision.closeAndRelease()
    }

    val controller = SessionController(
        scope = viewModelScope,
        sources = CaptureSourceFactoryImpl(fixtures, vision) { liveAudio.impacts() },
        visionGate = visionGate,
        computeDispatcher = Dispatchers.Default,
    )

    init {
        // Live runs: a fresh calibrator + tracker each time the session enters CALIBRATING; release on exit.
        viewModelScope.launch {
            controller.state
                .map { Triple(it.phase, it.demoMode, it.experimentType) }
                .distinctUntilChanged()
                .collect { (phase, demo, type) ->
                    when {
                        phase == SessionPhase.CALIBRATING && !demo -> vision.prepare(type.targetKind())
                        phase == SessionPhase.IDLE -> vision.closeAndRelease()
                        else -> Unit
                    }
                }
        }
        // Hand the camera's scale lock to the session as soon as it locks.
        viewModelScope.launch {
            vision.status
                .map { it.lock }
                .distinctUntilChanged()
                .collect { lock -> if (lock != null) controller.lockCalibration(lock) }
        }
    }

    /** IMU roll, used to level the camera track when recording starts. */
    fun updateRoll(rollDeg: Float) {
        vision.rollDeg = rollDeg
    }

    /** Pendulum pivot tap, in upright image pixels. */
    fun setPivot(x: Double, y: Double) = vision.setPivot(x, y)

    private val sonifier = CurveSonifier()
    private val player = CurveSonifierPlayer()
    private val _playing = MutableStateFlow(false)
    val playing: StateFlow<Boolean> = _playing.asStateFlow()

    /** "Hear the Difference": left ear = prediction, right ear = measurement. */
    fun playDifference() {
        val s = controller.state.value
        val result = s.result ?: return
        viewModelScope.launch {
            val prediction = SketchMath.displayCurve(s.sketch)
            val impacts = if (result.experimentType == ExperimentType.BALL_BOUNCE) {
                SketchMath.floorTouches(result.measuredCurvePoints)
            } else {
                emptyList()
            }
            val pcm = withContext(Dispatchers.Default) { sonifier.render(prediction, result.measuredCurvePoints, impacts) }
            player.play(pcm, sonifier.config.sampleRate)
            _playing.value = true
            kotlinx.coroutines.delay((sonifier.config.durationSec * 1000).toLong())
            _playing.value = false
        }
    }

    fun stopSound() {
        player.stop()
        _playing.value = false
    }

    override fun onCleared() {
        player.release()
        camera.shutdown()
        vision.closeAndRelease()
        super.onCleared()
    }
}

private fun ExperimentType.targetKind(): TargetKind = when (this) {
    ExperimentType.BALL_BOUNCE -> TargetKind.BALL
    ExperimentType.DAMPED_PENDULUM -> TargetKind.BADGE
}
