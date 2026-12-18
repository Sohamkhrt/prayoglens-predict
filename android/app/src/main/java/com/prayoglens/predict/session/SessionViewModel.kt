package com.prayoglens.predict.session

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.prayoglens.audio.CurveSonifier
import com.prayoglens.audio.CurveSonifierPlayer
import com.prayoglens.audio.LiveAudioCaptureEngine
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.predict.camera.CameraSession
import com.prayoglens.predict.capture.CaptureSourceFactoryImpl
import com.prayoglens.predict.capture.DemoFixtures
import com.prayoglens.predict.sketch.SketchMath
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Android host for [SessionController]; also owns the camera session and the sonifier player. */
class SessionViewModel(app: Application) : AndroidViewModel(app) {

    val camera = CameraSession(app)

    private val fixtures = DemoFixtures { name -> app.assets.open(name) }
    private val liveAudio = LiveAudioCaptureEngine(app)

    val controller = SessionController(
        scope = viewModelScope,
        sources = CaptureSourceFactoryImpl(fixtures) { liveAudio.impacts() },
        visionGate = camera,
        computeDispatcher = Dispatchers.Default,
    )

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
        camera.unbind()
        super.onCleared()
    }
}
