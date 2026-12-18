package com.prayoglens.predict.session

import com.prayoglens.contracts.CalibrationLock
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.MassProbeAnswer
import com.prayoglens.contracts.PhysicsResult
import com.prayoglens.contracts.SessionPhase
import com.prayoglens.contracts.SketchPrediction
import com.prayoglens.contracts.SocraticPromptPayload
import com.prayoglens.predict.capture.CaptureSnapshot
import com.prayoglens.predict.capture.CaptureSource
import com.prayoglens.predict.capture.VisionGate
import com.prayoglens.slm.CoachLanguage
import com.prayoglens.slm.CoachReply
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

data class SessionUiState(
    val phase: SessionPhase = SessionPhase.IDLE,
    val experimentType: ExperimentType = ExperimentType.BALL_BOUNCE,
    val demoMode: Boolean = true,
    val calibration: CalibrationLock? = null,
    val sketch: SketchPrediction? = null,
    val massProbe: MassProbeAnswer? = null,
    val capture: CaptureSnapshot? = null,
    val result: PhysicsResult? = null,
    val payload: SocraticPromptPayload? = null,
    /** Verified coaching words (model or template) with the honest mode badge. */
    val coachReply: CoachReply? = null,
    val language: CoachLanguage = CoachLanguage.ENGLISH,
    /** Shame-free, actionable note shown on the home screen after an aborted run. */
    val notice: String? = null,
)

/** Creates the data source for a run; returns null when that combination cannot run on this build. */
fun interface CaptureSourceFactory {
    fun create(type: ExperimentType, demo: Boolean): CaptureSource?
}

/**
 * The strict session state machine (CLAUDE.md rule 3):
 * IDLE → CALIBRATING → PREDICTING → CAPTURING → RELEASING_VISION → REASONING_SLM → COACHING.
 *
 * Every phase change goes through [SessionPhase.canTransitionTo]; an illegal request throws.
 * RELEASING_VISION always awaits [VisionGate.releaseVision] before reasoning starts, so camera
 * resources are gone before any model loads. Plain Kotlin: tests drive it on virtual time.
 */
class SessionController(
    private val scope: CoroutineScope,
    private val sources: CaptureSourceFactory,
    private val visionGate: VisionGate,
    private val pipeline: PhysicsPipeline = PhysicsPipeline(),
    private val computeDispatcher: CoroutineDispatcher,
    private val coachGateway: CoachGateway = TemplateCoachGateway(),
    /** Called for every transition, in order, on the thread that made it (never conflated like [state]). */
    private val onPhaseChanged: (SessionPhase) -> Unit = {},
) {
    private val _state = MutableStateFlow(SessionUiState())
    val state: StateFlow<SessionUiState> = _state.asStateFlow()

    private val _phaseLog = mutableListOf(SessionPhase.IDLE)
    /** Every phase entered, in order (for tests and the HackTracker HUD). */
    val phaseLog: List<SessionPhase> get() = synchronized(_phaseLog) { _phaseLog.toList() }

    private var source: CaptureSource? = null
    private var runJob: Job? = null

    fun selectExperiment(type: ExperimentType) {
        if (phase != SessionPhase.IDLE) return
        _state.update { it.copy(experimentType = type, notice = null) }
    }

    fun setDemoMode(enabled: Boolean) {
        if (phase != SessionPhase.IDLE) return
        _state.update { it.copy(demoMode = enabled, notice = null) }
    }

    /** IDLE → CALIBRATING. */
    fun begin() {
        val s = _state.value
        val created = sources.create(s.experimentType, s.demoMode)
        if (created == null) {
            _state.update { it.copy(notice = unavailableNotice(s.experimentType)) }
            return
        }
        source = created
        moveTo(SessionPhase.CALIBRATING)
        _state.update {
            it.copy(calibration = created.calibration, sketch = null, massProbe = null, capture = null, result = null, payload = null, coachReply = null, notice = null)
        }
    }

    /** Live runs: the camera's in-plane calibration locked (only accepted while CALIBRATING). */
    fun lockCalibration(lock: CalibrationLock) {
        if (phase != SessionPhase.CALIBRATING) return
        _state.update { it.copy(calibration = lock) }
    }

    /**
     * CALIBRATING → PREDICTING (the UI only offers this once the phone is level). A live pendulum
     * also needs the badge lock: without scale and pivot there is nothing to measure.
     */
    fun confirmCalibration() {
        val s = _state.value
        if (!s.demoMode && s.experimentType == ExperimentType.DAMPED_PENDULUM && s.calibration == null) return
        moveTo(SessionPhase.PREDICTING)
    }

    fun updateSketch(sketch: SketchPrediction?) {
        if (phase != SessionPhase.PREDICTING) return
        require(sketch == null || sketch.experimentType == _state.value.experimentType) { "Sketch is for another experiment" }
        _state.update { it.copy(sketch = sketch) }
    }

    fun answerMassProbe(answer: MassProbeAnswer?) {
        if (phase != SessionPhase.PREDICTING) return
        _state.update { it.copy(massProbe = answer) }
    }

    /** PREDICTING → CAPTURING, then on its own through RELEASING_VISION and REASONING_SLM to COACHING. */
    fun startCapture() {
        val src = checkNotNull(source) { "No capture source" }
        moveTo(SessionPhase.CAPTURING)
        runJob = scope.launch {
            try {
                var recording: com.prayoglens.predict.capture.CaptureRecording? = null
                src.capture().collect { snap ->
                    _state.update { it.copy(capture = snap) }
                    if (snap.recording != null) recording = snap.recording
                }
                val rec = checkNotNull(recording) { "Capture ended without a recording" }

                moveTo(SessionPhase.RELEASING_VISION)
                visionGate.releaseVision()

                moveTo(SessionPhase.REASONING_SLM)
                val s = _state.value
                val analysis = withContext(computeDispatcher) { pipeline.analyze(rec, s.sketch, s.massProbe) }
                _state.update { it.copy(result = analysis.result, payload = analysis.payload) }
                val reply = coachGateway.coach(analysis.payload, s.language)
                _state.update { it.copy(coachReply = reply) }

                moveTo(SessionPhase.COACHING)
            } catch (e: CancellationException) {
                throw e
            } catch (e: SecurityException) {
                failToIdle("Live timing needs microphone access. Allow it in Settings, or switch on Demo Replay to explore now.")
            } catch (e: Exception) {
                failToIdle("The capture stopped early (${e.message ?: e::class.simpleName}). Let's set up and try again, or use Demo Replay.")
            }
        }
    }

    /** English or Hindi. While coaching, the same grounded facts are re-coached in the new language. */
    fun setLanguage(language: CoachLanguage) {
        if (_state.value.language == language) return
        _state.update { it.copy(language = language) }
        val payload = _state.value.payload
        if (phase == SessionPhase.COACHING && payload != null) {
            scope.launch {
                val reply = coachGateway.coach(payload, language)
                _state.update { if (it.language == language) it.copy(coachReply = reply) else it }
            }
        }
    }

    /** Student taps Stop / Skip during CAPTURING. */
    fun finishCaptureEarly() {
        if (phase == SessionPhase.CAPTURING) source?.finishEarly()
    }

    /** COACHING → CALIBRATING with the same experiment and mode. */
    fun retest() {
        val s = _state.value
        val created = checkNotNull(sources.create(s.experimentType, s.demoMode)) { "Source vanished" }
        coachGateway.onRetest()
        moveTo(SessionPhase.CALIBRATING)
        source = created
        _state.update {
            it.copy(calibration = created.calibration, sketch = null, massProbe = null, capture = null, result = null, payload = null, coachReply = null)
        }
    }

    /** Any phase → IDLE. */
    fun abort() {
        if (phase == SessionPhase.IDLE) return
        runJob?.cancel()
        runJob = null
        source = null
        coachGateway.onEnd()
        moveTo(SessionPhase.IDLE)
        _state.update { SessionUiState(experimentType = it.experimentType, demoMode = it.demoMode, language = it.language) }
    }

    private val phase: SessionPhase get() = _state.value.phase

    private fun failToIdle(message: String) {
        source = null
        runJob = null
        coachGateway.onEnd()
        moveTo(SessionPhase.IDLE)
        _state.update { SessionUiState(experimentType = it.experimentType, demoMode = it.demoMode, language = it.language, notice = message) }
    }

    private fun moveTo(next: SessionPhase) {
        val current = phase
        check(current.canTransitionTo(next)) { "Illegal session transition $current → $next" }
        _state.update { it.copy(phase = next) }
        synchronized(_phaseLog) { _phaseLog += next }
        onPhaseChanged(next)
    }

    private fun unavailableNotice(type: ExperimentType): String = when (type) {
        ExperimentType.DAMPED_PENDULUM ->
            "Live pendulum runs need the camera, which isn't available here. Switch on Demo Replay to try it now."
        ExperimentType.BALL_BOUNCE ->
            "Live bounce timing isn't available on this device. Switch on Demo Replay to try it now."
    }
}
