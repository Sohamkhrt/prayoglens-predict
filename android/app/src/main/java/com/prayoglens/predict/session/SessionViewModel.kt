package com.prayoglens.predict.session

import android.app.Application
import android.net.Uri
import android.util.Log
import androidx.core.content.FileProvider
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
import com.prayoglens.predict.handoff.AndroidThermalGate
import com.prayoglens.predict.handoff.LogcatCoachTelemetry
import com.prayoglens.predict.handoff.PhaseHandoffCoordinator
import com.prayoglens.predict.metrics.AndroidDeviceProbe
import com.prayoglens.predict.metrics.HackMetricsMonitor
import com.prayoglens.predict.stress.StressRunner
import com.prayoglens.predict.report.LabReportData
import com.prayoglens.predict.report.LabReportPdfExporter
import com.prayoglens.predict.scan.MlKitQuestionReader
import com.prayoglens.predict.scan.ScanController
import com.prayoglens.predict.scan.UriScanImage
import com.prayoglens.predict.voice.OfflineVoiceController
import com.prayoglens.predict.voice.SpeakResult
import com.prayoglens.slm.CoachLanguage
import com.prayoglens.slm.GuardedCoach
import com.prayoglens.slm.LiteRtLmEngine
import com.prayoglens.slm.ModelLocator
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

    /**
     * The on-device model is used only if a `.litertlm` file was sideloaded into
     * `/Android/data/<package>/files/models/`; otherwise the grounded template coach answers and
     * says so in its badge.
     */
    private val coach = GuardedCoach(
        model = ModelLocator.find(app.getExternalFilesDir("models"))?.let { LiteRtLmEngine(it, app.cacheDir.path) },
        thermal = AndroidThermalGate(app),
        telemetry = LogcatCoachTelemetry(),
    )

    /** Two-phase memory handoff: camera + tracker are released before the model may run. */
    val handoff = PhaseHandoffCoordinator(
        unbindCamera = { camera.releaseVision() },
        closeTracker = { vision.closeAndRelease() },
        coach = coach,
        report = { Log.i("PrayogHandoff", "${it.step} rssKb=${it.rssKb}") },
    )

    val controller = SessionController(
        scope = viewModelScope,
        sources = CaptureSourceFactoryImpl(fixtures, vision, onSyncOffset = { monitorRef?.reportAcousticSync(it) }) { liveAudio.impacts() },
        visionGate = handoff,
        computeDispatcher = Dispatchers.Default,
        coachGateway = handoff,
        onPhaseChanged = { monitorRef?.onPhase(it) },
    )

    // ---- profiling HUD + PrayogMetrics logcat

    private var monitorRef: HackMetricsMonitor? = null

    /** One `PrayogMetrics` line per phase transition (always); live HUD refresh only while shown. */
    val monitor = HackMetricsMonitor(
        scope = viewModelScope,
        session = controller.state,
        vision = vision.status,
        probe = AndroidDeviceProbe(app),
        log = { Log.i("PrayogMetrics", it) },
        clockMs = android.os.SystemClock::elapsedRealtime,
    ).also { monitorRef = it }

    // ---- scan a question (photo or typed text → on-device OCR → parser → textbook solver → coach)

    /**
     * The scan flow shares the session's [coach], so a scanned question gets the same rules as a lab run:
     * grounded template by default, the on-device model only when installed and the phone is not too
     * hot, and every model number checked by the guardrail. A fresh ML Kit recognizer is made per photo
     * and closed before the coach runs (rule 3).
     */
    val scan = ScanController(
        scope = viewModelScope,
        readerFactory = { MlKitQuestionReader(app) },
        coach = { payload -> coach.coach(payload, CoachLanguage.ENGLISH).also { coach.releaseKvCache() } },
        computeDispatcher = Dispatchers.Default,
        log = { Log.i("PrayogScan", it) },
    )

    /** Where the system camera writes the question photo (overwritten by the next scan). */
    fun newScanPhotoUri(): Uri {
        val app = getApplication<Application>()
        val dir = java.io.File(app.cacheDir, "scans").apply { mkdirs() }
        val file = java.io.File(dir, "question.jpg")
        return FileProvider.getUriForFile(app, "${app.packageName}.fileprovider", file)
    }

    /** A photo of the question was taken or picked: read it on the device. */
    fun scanPhoto(uri: Uri) = scan.readPhoto(UriScanImage(uri))

    /** Reads scan text aloud with the offline voice (English, like the scan coach). */
    fun speakText(text: String) {
        _coachNote.value = null
        voice.speak(text, CoachLanguage.ENGLISH) { r -> if (r is SpeakResult.Unavailable) _coachNote.value = r.reason }
    }

    fun openScan() {
        stopSound()
        scan.open()
    }

    /** Leaving the scan flow unloads the model so a later camera run starts with free memory. */
    fun closeScan() {
        scan.close()
        coach.close()
    }

    private val stress = StressRunner(controller, viewModelScope, log = { Log.i("PrayogStress", it) })

    /** Debug builds only (`MainActivity` checks): N back-to-back Demo Replay cycles. */
    fun startStress(type: ExperimentType, cycles: Int) {
        stress.start(type, cycles)
    }

    // ---- voice

    private val voice = OfflineVoiceController(app)
    val speaking: StateFlow<Boolean> = voice.speaking
    private val _coachNote = MutableStateFlow<String?>(null)
    /** Shame-free note when a voice pack is missing or a report failed; the text path always works. */
    val coachNote: StateFlow<String?> = _coachNote.asStateFlow()
    private val _answer = MutableStateFlow("")
    /** The student's spoken or typed reply to the coach's questions. */
    val answer: StateFlow<String> = _answer.asStateFlow()

    fun speakCoach() {
        val reply = controller.state.value.coachReply ?: return
        _coachNote.value = null
        voice.speak(reply.text, reply.language) { r -> if (r is SpeakResult.Unavailable) _coachNote.value = r.reason }
    }

    fun stopSpeaking() = voice.stopSpeaking()

    fun listenForAnswer() {
        _coachNote.value = null
        voice.listen(
            controller.state.value.language,
            onPartial = { _answer.value = it },
            onResult = { _answer.value = it },
            onUnavailable = { _coachNote.value = it },
        )
    }

    fun setAnswer(text: String) { _answer.value = text }

    fun setLanguage(language: CoachLanguage) {
        voice.stopSpeaking()
        controller.setLanguage(language)
    }

    // ---- lab report

    /** Writes the PDF off the main thread and hands back a shareable content Uri (no network involved). */
    fun exportReport(onReady: (Uri) -> Unit) {
        val s = controller.state.value
        val result = s.result ?: return
        viewModelScope.launch {
            val uri = runCatching {
                withContext(Dispatchers.IO) {
                    val dir = (getApplication<Application>().getExternalFilesDir("reports") ?: java.io.File(getApplication<Application>().cacheDir, "reports"))
                    val data = LabReportData(
                        result = result,
                        sketch = s.sketch,
                        payload = s.payload,
                        coachText = s.coachReply?.text,
                        calibration = s.calibration,
                        demoMode = s.demoMode,
                        dateText = java.text.SimpleDateFormat("d MMM yyyy", java.util.Locale.getDefault()).format(java.util.Date()),
                    )
                    val file = LabReportPdfExporter().export(data, dir)
                    FileProvider.getUriForFile(getApplication(), "${getApplication<Application>().packageName}.fileprovider", file)
                }
            }
            uri.onSuccess(onReady).onFailure { _coachNote.value = "The report couldn't be saved (${it.message}). Try again." }
        }
    }

    private val userPrefs = UserPrefs(SharedPreferencesStore(app))

    init {
        // Restore the last language / demo-vs-live / experiment choice, then keep saving changes.
        userPrefs.load().let { saved ->
            saved.experiment?.let(controller::selectExperiment)
            saved.demoMode?.let(controller::setDemoMode)
            saved.language?.let(controller::setLanguage)
        }
        viewModelScope.launch {
            controller.state
                .map { Triple(it.language, it.demoMode, it.experimentType) }
                .distinctUntilChanged()
                .collect { (language, demo, type) -> userPrefs.save(language, demo, type) }
        }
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
        voice.stopSpeaking()
        _answer.value = ""
        _coachNote.value = null
    }

    override fun onCleared() {
        player.release()
        voice.shutdown()
        handoff.onEnd()
        camera.shutdown()
        vision.closeAndRelease()
        super.onCleared()
    }
}

private fun ExperimentType.targetKind(): TargetKind = when (this) {
    ExperimentType.BALL_BOUNCE -> TargetKind.BALL
    ExperimentType.DAMPED_PENDULUM -> TargetKind.BADGE
}
