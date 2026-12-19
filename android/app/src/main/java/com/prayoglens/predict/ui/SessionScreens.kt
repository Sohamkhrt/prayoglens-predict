package com.prayoglens.predict.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.MassProbeAnswer
import com.prayoglens.contracts.SessionPhase
import com.prayoglens.predict.camera.CameraSession
import com.prayoglens.predict.capture.CaptureSnapshot
import com.prayoglens.predict.scan.ScanStage
import com.prayoglens.predict.sensors.Horizon
import com.prayoglens.predict.sensors.ImuHorizonStabilizer
import com.prayoglens.predict.session.SessionController
import com.prayoglens.predict.session.SessionUiState
import com.prayoglens.predict.session.SessionViewModel
import com.prayoglens.predict.sketch.SketchMath
import com.prayoglens.predict.vision.FrameGeometry
import com.prayoglens.predict.vision.LiveVision
import com.prayoglens.slm.CoachLanguage
import com.prayoglens.slm.CoachMode
import com.prayoglens.slm.GroundedDeterministicCoach
import com.prayoglens.vision.InPlaneAutoCalibrator
import java.util.Locale
import kotlin.math.abs
import kotlin.math.roundToInt

private val LIVE_PERMISSIONS = arrayOf(Manifest.permission.CAMERA, Manifest.permission.RECORD_AUDIO)

/**
 * What to tell the student after the live-run permission prompt. Null when everything was granted.
 * A denial is never a dead end: Demo Replay Mode needs neither the camera nor the microphone.
 */
internal fun permissionOutcomeNote(granted: Map<String, Boolean>): String? {
    val camera = granted[Manifest.permission.CAMERA] != false
    val mic = granted[Manifest.permission.RECORD_AUDIO] != false
    return when {
        camera && mic -> null
        !camera && !mic -> "Camera and microphone are off for this app, so a live run can't start. " +
            "Turn on Demo Replay Mode to try a recorded run, or allow both in Settings."
        !camera -> "The camera is off for this app, so a live run can't start. " +
            "Turn on Demo Replay Mode to try a recorded run, or allow the camera in Settings."
        else -> "The microphone is off for this app, so bounce sounds can't be timed. " +
            "Turn on Demo Replay Mode to try a recorded run, or allow the microphone in Settings."
    }
}

/** Live phases in which the camera feed is shown (and bound). */
private val CAMERA_PHASES = setOf(
    SessionPhase.CALIBRATING, SessionPhase.PREDICTING, SessionPhase.CAPTURING, SessionPhase.RELEASING_VISION,
)

@Composable
fun SessionApp(vm: SessionViewModel) {
    val c = vm.controller
    val state by c.state.collectAsStateWithLifecycle()
    val playing by vm.playing.collectAsStateWithLifecycle()
    val frozen by vm.camera.frozenFrame.collectAsStateWithLifecycle()
    val speaking by vm.speaking.collectAsStateWithLifecycle()
    val coachNote by vm.coachNote.collectAsStateWithLifecycle()
    val answer by vm.answer.collectAsStateWithLifecycle()

    val context = LocalContext.current
    val stabilizer = remember { ImuHorizonStabilizer(context) }
    DisposableEffect(stabilizer) {
        stabilizer.start()
        onDispose { stabilizer.stop() }
    }
    val horizon by stabilizer.horizon.collectAsStateWithLifecycle()
    val micLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { vm.listenForAnswer() }
    val visionStatus by vm.vision.status.collectAsStateWithLifecycle()
    val hudVisible by vm.monitor.hudVisible.collectAsStateWithLifecycle()
    val hudMetrics by vm.monitor.metrics.collectAsStateWithLifecycle()
    val scanState by vm.scan.state.collectAsStateWithLifecycle()
    LaunchedEffect(horizon.rollDeg) { vm.updateRoll(horizon.rollDeg) }

    // Horizon at the moment vision was released: keeps the frozen-frame overlay gravity-aligned.
    var releaseHorizon by remember { mutableStateOf(Horizon.LEVEL) }
    LaunchedEffect(state.phase) {
        if (state.phase == SessionPhase.RELEASING_VISION) releaseHorizon = horizon
        if (state.phase == SessionPhase.IDLE) vm.camera.clearFrozenFrame()
    }

    // Live camera steps stay portrait (the tilt and camera maths assume it); the rest follows the device.
    LaunchedEffect(state.phase, state.demoMode) {
        context.findActivity()?.requestedOrientation = orientationFor(state.phase, state.demoMode)
    }

    BackHandler(enabled = state.phase != SessionPhase.IDLE) {
        vm.stopSound()
        c.abort()
    }

    val live = !state.demoMode
    // Pendulum Setup: a tap anywhere the controls don't use marks the pivot on the preview.
    val pivotTapActive = live && state.phase == SessionPhase.CALIBRATING &&
        state.experimentType == ExperimentType.DAMPED_PENDULUM && visionStatus.imageWidthPx > 0
    var rootSize by remember { mutableStateOf(IntSize.Zero) }
    Surface(color = LabColors.mood(state.phase), modifier = Modifier.fillMaxSize()) {
        Box(
            Modifier
                .fillMaxSize()
                .onSizeChanged { rootSize = it }
                .pointerInput(pivotTapActive, visionStatus.imageWidthPx, visionStatus.imageHeightPx) {
                    if (!pivotTapActive) return@pointerInput
                    detectTapGestures { tap ->
                        val map = FrameGeometry.PreviewMapping(
                            rootSize.width.toFloat(), rootSize.height.toFloat(),
                            visionStatus.imageWidthPx, visionStatus.imageHeightPx,
                        )
                        val (x, y) = map.toImage(tap.x, tap.y)
                        vm.setPivot(x, y)
                    }
                },
        ) {
            if (live && state.phase in CAMERA_PHASES) {
                CameraBackdrop(vm.camera, Modifier.fillMaxSize())
                // A wash of the step colour keeps ink text readable over the live preview.
                Box(Modifier.fillMaxSize().background(LabColors.mood(state.phase).copy(alpha = 0.55f)))
                VisionOverlay(visionStatus, Modifier.fillMaxSize())
            }
            if (state.phase == SessionPhase.IDLE && scanState.stage != ScanStage.CLOSED) {
                Box(Modifier.fillMaxSize().safeDrawingPadding()) {
                    ScanFlow(
                        state = scanState,
                        newPhotoUri = vm::newScanPhotoUri,
                        onPhoto = vm::scanPhoto,
                        actions = ScanActions(
                            onTakePhoto = {},
                            onPickPhoto = {},
                            onSubmitText = vm.scan::submitText,
                            onEditText = vm.scan::editText,
                            onExperiment = vm.scan::setExperiment,
                            onGoal = vm.scan::toggleGoal,
                            onField = vm.scan::setField,
                            onSolve = vm.scan::solve,
                            onBack = { if (scanState.stage == ScanStage.START) vm.closeScan() else vm.scan.back() },
                            onClose = vm::closeScan,
                            onScanAnother = vm.scan::open,
                            onTryInLab = { type -> vm.closeScan(); c.selectExperiment(type) },
                            onSpeak = vm::speakText,
                        ),
                        narrator = vm.captionNarrator,
                        onPacing = vm.scanMetrics::onAnimationPacing,
                    )
                }
                return@Box
            }
            Column(Modifier.fillMaxSize().safeDrawingPadding()) {
                PhaseHeader(state.phase)
                Box(Modifier.weight(1f).fillMaxWidth()) {
                    when (state.phase) {
                        SessionPhase.IDLE -> HomeScreen(state, c, onScan = vm::openScan)
                        SessionPhase.CALIBRATING -> CalibrateScreen(state, horizon, stabilizer.mode, c, visionStatus)
                        SessionPhase.PREDICTING -> PredictScreen(state, c)
                        SessionPhase.CAPTURING -> CaptureScreen(state, c, visionStatus)
                        SessionPhase.RELEASING_VISION -> WorkingScreen("Closing the camera to free memory for reasoning…")
                        SessionPhase.REASONING_SLM -> WorkingScreen("Working out what nature did…")
                        SessionPhase.COACHING -> CoachingScreen(
                            state = state,
                            frozen = frozen,
                            rotationDeg = if (frozen != null) releaseHorizon.overlayRotationDeg else 0f,
                            playing = playing,
                            onPlay = vm::playDifference,
                            onStopSound = vm::stopSound,
                            onRetest = { vm.stopSound(); c.retest() },
                            onHome = { vm.stopSound(); c.abort() },
                            speaking = speaking,
                            answer = answer,
                            note = coachNote,
                            onLanguage = vm::setLanguage,
                            onSpeak = vm::speakCoach,
                            onStopSpeak = vm::stopSpeaking,
                            onListen = {
                                val granted = ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
                                if (granted) vm.listenForAnswer() else micLauncher.launch(Manifest.permission.RECORD_AUDIO)
                            },
                            onAnswer = vm::setAnswer,
                            onExport = {
                                vm.exportReport { uri ->
                                    val send = Intent(Intent.ACTION_SEND).apply {
                                        type = "application/pdf"
                                        putExtra(Intent.EXTRA_STREAM, uri)
                                        addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                    }
                                    context.startActivity(Intent.createChooser(send, "Share lab report"))
                                }
                            },
                        )
                    }
                }
            }
            // Below the phase header so "Step n of 4" stays readable; touches pass through the panel.
            HackTrackerHud(
                metrics = hudMetrics,
                visible = hudVisible,
                onToggle = { vm.monitor.setHudVisible(!hudVisible) },
                modifier = Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(top = 56.dp, end = 8.dp),
            )
        }
    }
}

@Composable
internal fun PhaseHeader(phase: SessionPhase) {
    val (step, label) = when (phase) {
        SessionPhase.IDLE -> null to "PrayogLens Predict"
        SessionPhase.CALIBRATING -> 1 to "Set up"
        SessionPhase.PREDICTING -> 2 to "Predict"
        SessionPhase.CAPTURING -> 3 to "Observe"
        SessionPhase.RELEASING_VISION, SessionPhase.REASONING_SLM -> 4 to "Explain"
        SessionPhase.COACHING -> 4 to "Explain"
    }
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, top = 14.dp, bottom = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        // Hand-lettered poster title; screen readers get the normal-case words.
        Text(
            text = label.uppercase(Locale.ROOT),
            style = LabType.poster,
            color = LabColors.Ink,
            modifier = Modifier.weight(1f).semantics {
                heading()
                contentDescription = label
            },
        )
        if (step != null) {
            Text(
                text = "Step $step of 4",
                style = MaterialTheme.typography.labelLarge,
                color = LabColors.Ink,
                modifier = Modifier
                    .border(2.dp, LabColors.Ink, RoundedCornerShape(50))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
            )
        }
    }
}

// ------------------------------------------------------------------ IDLE

@Composable
internal fun HomeScreen(state: SessionUiState, c: SessionController, onScan: () -> Unit = {}) {
    val context = LocalContext.current
    var permissionNote by remember { mutableStateOf<String?>(null) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { granted ->
        permissionNote = permissionOutcomeNote(granted)
        if (granted.values.all { it }) c.begin()
    }

    ReadableColumn(spacing = 16.dp) {
        Text(
            "Your Intuition vs. Nature",
            style = LabType.poster.copy(fontSize = 40.sp, lineHeight = 42.sp),
            color = LabColors.Ink,
            modifier = Modifier.semantics { heading() },
        )
        Text(
            "Predict what will happen, watch it happen, then explore the gap. Every guess teaches something.",
            style = MaterialTheme.typography.bodyLarge,
            color = LabColors.InkMuted,
        )

        Column(Modifier.selectableGroup(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            ExperimentCard(
                type = ExperimentType.BALL_BOUNCE,
                title = "Ball bounce",
                detail = "Drop a 40 mm ping-pong ball. How high does each bounce get?",
                selected = state.experimentType == ExperimentType.BALL_BOUNCE,
                onSelect = { c.selectExperiment(ExperimentType.BALL_BOUNCE) },
            )
            ExperimentCard(
                type = ExperimentType.DAMPED_PENDULUM,
                title = "Pendulum swing",
                detail = "Swing an ID card on a lanyard. How do the swings shrink?",
                selected = state.experimentType == ExperimentType.DAMPED_PENDULUM,
                onSelect = { c.selectExperiment(ExperimentType.DAMPED_PENDULUM) },
            )
        }

        ScanEntryCard(onScan)

        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .clipCard()
                .toggleable(value = state.demoMode, role = Role.Switch, onValueChange = c::setDemoMode)
                .padding(horizontal = 16.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text("Demo Replay Mode", style = MaterialTheme.typography.titleMedium, color = LabColors.Ink)
                Text(
                    "Replays a recorded run through the same pipeline. No ball needed.",
                    style = MaterialTheme.typography.bodyMedium,
                    color = LabColors.InkMuted,
                )
            }
            Switch(checked = state.demoMode, onCheckedChange = null)
        }

        (state.notice ?: permissionNote)?.let {
            Text(
                it,
                style = MaterialTheme.typography.bodyMedium,
                color = LabColors.Ink,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }

        PrimaryButton(text = if (state.demoMode) "Start demo" else "Start experiment") {
            if (state.demoMode) {
                c.begin()
            } else {
                val missing = LIVE_PERMISSIONS.filter {
                    ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
                }
                if (missing.isEmpty()) {
                    c.begin()
                } else {
                    permissionNote = "Live runs use the camera to show the experiment and the microphone to time bounces."
                    launcher.launch(missing.toTypedArray())
                }
            }
        }
        Spacer(Modifier.height(8.dp))
    }
}

/** Home entry for Scan a question: a textbook problem becomes a simulation, a diagram and an explanation. */
@Composable
private fun ScanEntryCard(onScan: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 72.dp)
            .clipCard(highlight = true, fill = LabColors.Lavender)
            .clickable(role = Role.Button, onClickLabel = "Open scan a question", onClick = onScan)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text("SCAN A QUESTION", style = MaterialTheme.typography.titleMedium, color = LabColors.Ink, modifier = Modifier.semantics { contentDescription = "Scan a question" })
            Text(
                "Photograph a bounce or pendulum problem from your book. Get the answer, a moving diagram and the intuition. Works offline.",
                style = MaterialTheme.typography.bodyMedium,
                color = LabColors.InkMuted,
            )
        }
        Text("→", style = MaterialTheme.typography.headlineMedium, color = LabColors.Ink, modifier = Modifier.padding(start = 8.dp).clearAndSetSemantics {})
    }
}

@Composable
private fun ExperimentCard(type: ExperimentType, title: String, detail: String, selected: Boolean, onSelect: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 96.dp)
            .clipCard(highlight = selected, fill = LabColors.experiment(type))
            .selectable(selected = selected, role = Role.RadioButton, onClick = onSelect)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        ExperimentDoodle(type, Modifier.size(76.dp))
        Column(Modifier.weight(1f).padding(horizontal = 10.dp)) {
            Text(title.uppercase(Locale.ROOT), style = MaterialTheme.typography.titleMedium, color = LabColors.Ink, modifier = Modifier.semantics { contentDescription = title })
            Text(detail, style = MaterialTheme.typography.bodyMedium, color = LabColors.InkMuted)
        }
        RadioButton(selected = selected, onClick = null)
    }
}

// ------------------------------------------------------------------ CALIBRATING

@Composable
internal fun CalibrateScreen(
    state: SessionUiState,
    horizon: Horizon,
    mode: ImuHorizonStabilizer.Mode,
    c: SessionController,
    vision: LiveVision.Status = LiveVision.Status(),
) {
    ReadableColumn(spacing = 16.dp) {
        if (state.demoMode) {
            val cal = state.calibration
            InfoCard(
                title = "Calibrated from the recording",
                body = if (cal != null) {
                    "Scale locked from the ${cal.referenceObjectMm.roundToInt()} mm reference object: " +
                        "${cal.pxPerMeter.roundToInt()} pixels per metre."
                } else {
                    "Scale comes from the recording."
                },
            )
        } else {
            Text(
                if (state.experimentType == ExperimentType.BALL_BOUNCE) {
                    "Hold the phone upright with the whole drop and the floor in view. The microphone times each bounce; " +
                        "the camera measures the 40 mm ball to find the scale."
                } else {
                    "Hold the phone upright with the pivot and the whole swing in view. Hold the badge still, facing the camera."
                },
                style = MaterialTheme.typography.bodyLarge,
                color = LabColors.Ink,
            )
            VisionCalibrationCard(state, vision)
        }

        TiltIndicator(horizon, available = mode != ImuHorizonStabilizer.Mode.UNAVAILABLE)

        val levelOk = state.demoMode || !horizon.isTilted || mode == ImuHorizonStabilizer.Mode.UNAVAILABLE
        val needsLock = !state.demoMode && state.experimentType == ExperimentType.DAMPED_PENDULUM
        val locked = state.calibration != null
        val audioOnly = !state.demoMode && state.experimentType == ExperimentType.BALL_BOUNCE && !locked
        PrimaryButton(
            text = when {
                !levelOk -> "Straighten the phone to continue"
                needsLock && !locked -> "Measuring the badge…"
                audioOnly -> "Continue with bounce timing only"
                else -> "Looks good — predict next"
            },
            enabled = levelOk && (!needsLock || locked),
            onClick = c::confirmCalibration,
        )
        SecondaryButton("Back to start", onClick = c::abort)
    }
}

/** Bubble-level style horizon line plus a plain-language tilt readout (±12° limit). */
@Composable
private fun TiltIndicator(horizon: Horizon, available: Boolean) {
    val tilted = horizon.isTilted
    val text = when {
        !available -> "Tilt sensor not found on this phone. Line the camera up by eye."
        tilted -> "Tilted ${abs(horizon.rollDeg).roundToInt()}° sideways, ${abs(horizon.pitchDeg).roundToInt()}° forward/back. Aim for under ${Horizon.TILT_LIMIT_DEG.roundToInt()}°."
        else -> "Level. Gravity lines up with the screen."
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clipCard()
            .padding(12.dp)
            .semantics(mergeDescendants = true) {
                stateDescription = if (tilted) "Tilted" else "Level"
                liveRegion = LiveRegionMode.Polite
            },
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        val color = if (tilted) LabColors.Tomato else LabColors.Ink
        Canvas(Modifier.size(56.dp)) {
            drawCircle(LabColors.Paper, radius = size.minDimension / 2f)
            drawCircle(LabColors.Ink, radius = size.minDimension / 2f - 1.dp.toPx(), style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
            rotate(horizon.overlayRotationDeg) {
                drawLine(
                    color,
                    Offset(size.width * 0.1f, size.height / 2f),
                    Offset(size.width * 0.9f, size.height / 2f),
                    strokeWidth = 4.dp.toPx(),
                )
            }
            // Pitch shown as a bubble sliding up/down.
            val dy = (horizon.pitchDeg / 45f).coerceIn(-1f, 1f) * size.height * 0.35f
            drawCircle(color, radius = 5.dp.toPx(), center = Offset(size.width / 2f, size.height / 2f + dy))
        }
        Text(text, style = MaterialTheme.typography.bodyMedium, fontWeight = if (tilted) FontWeight.Bold else FontWeight.Normal, color = LabColors.Ink)
    }
}

// ------------------------------------------------------------------ PREDICTING

@Composable
internal fun PredictScreen(state: SessionUiState, c: SessionController) {
    val type = state.experimentType
    var mode by remember { mutableStateOf(PredictMode.DRAW_CURVE) }
    var keep by remember { mutableFloatStateOf(0.6f) }
    val bounce = type == ExperimentType.BALL_BOUNCE

    AdaptivePanes(spacing = 12.dp, lead = {
        Text(
            if (bounce) "Before you let go: how will the bounces change over time?" else "Before you let go: how will the swings change over time?",
            style = MaterialTheme.typography.bodyLarge,
            color = LabColors.Ink,
        )
        Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(
                selected = mode == PredictMode.DRAW_CURVE,
                onClick = { mode = PredictMode.DRAW_CURVE; c.updateSketch(null) },
                label = { Text("Draw the curve") },
                modifier = Modifier.semantics { contentDescription = "Draw the curve mode" },
            )
            FilterChip(
                selected = mode == PredictMode.TAP_PEAKS,
                onClick = { mode = PredictMode.TAP_PEAKS; c.updateSketch(null) },
                label = { Text(if (bounce) "Tap bounce heights" else "Tap swing sizes") },
            )
        }
    }, visual = { twoPane ->
        PredictCanvasOverlay(
            type = type,
            mode = mode,
            sketch = state.sketch,
            onSketch = c::updateSketch,
            modifier = Modifier
                .then(visualModifier(twoPane))
                .clipPanel(alpha = if (state.demoMode) 1f else 0.35f),
        )
    }) {
        // Accessible alternative to drawing: one slider sets a geometric prediction.
        Column(Modifier.fillMaxWidth().clipCard().padding(12.dp)) {
            val pct = (keep * 100).roundToInt()
            Text(
                if (bounce) "Or choose: each bounce reaches $pct% of the one before" else "Or choose: each swing keeps $pct% of the one before",
                style = MaterialTheme.typography.bodyMedium,
                color = LabColors.Ink,
            )
            Slider(
                value = keep,
                onValueChange = { keep = it },
                valueRange = 0.1f..1f,
                modifier = Modifier.semantics { contentDescription = "Predicted percent kept each time" },
            )
            OutlinedButton(
                onClick = { c.updateSketch(SketchMath.fromKeepFraction(keep, type)) },
                modifier = Modifier.heightIn(min = 48.dp),
            ) { Text("Use $pct%") }
        }

        MassProbe(state.massProbe, bounce, c::answerMassProbe)

        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SecondaryButton("Clear", Modifier.weight(1f)) { c.updateSketch(null) }
            PrimaryButton(
                text = if (state.demoMode) "Play the run" else "Release & capture",
                enabled = state.sketch != null,
                modifier = Modifier.weight(2f),
                onClick = c::startCapture,
            )
        }
        if (state.sketch == null) {
            Text(
                "Draw, tap or choose a prediction first. Any guess counts.",
                style = MaterialTheme.typography.bodyMedium,
                color = LabColors.InkMuted,
            )
        }
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun MassProbe(answer: MassProbeAnswer?, bounce: Boolean, onAnswer: (MassProbeAnswer?) -> Unit) {
    Column(Modifier.fillMaxWidth().clipCard().padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Text(
            if (bounce) "Quick check: a ball twice as heavy would fall…" else "Quick check: a bob twice as heavy would swing…",
            style = MaterialTheme.typography.bodyMedium,
            color = LabColors.Ink,
        )
        Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf(
                MassProbeAnswer.HEAVIER_FASTER to "Faster",
                MassProbeAnswer.SAME to "Same",
                MassProbeAnswer.HEAVIER_SLOWER to "Slower",
            ).forEach { (value, label) ->
                FilterChip(
                    selected = answer == value,
                    onClick = { onAnswer(if (answer == value) null else value) },
                    label = { Text(label) },
                )
            }
        }
    }
}

// ------------------------------------------------------------------ CAPTURING

@Composable
internal fun CaptureScreen(state: SessionUiState, c: SessionController, vision: LiveVision.Status = LiveVision.Status()) {
    val snap = state.capture
    val replay = state.demoMode && snap != null
    AdaptivePanes(spacing = 12.dp, scrollable = false, visual = { _ ->
        if (replay && snap != null) {
            CaptureReplayView(
                type = state.experimentType,
                snapshot = snap,
                modifier = Modifier.fillMaxWidth().weight(1f).clipPanel(),
            )
        } else {
            Text(
                if (state.experimentType == ExperimentType.BALL_BOUNCE) {
                    "Let go of the ball now. Listening for bounces…"
                } else {
                    "Let go now. Tap Done after a few swings."
                },
                style = MaterialTheme.typography.titleLarge,
                color = LabColors.Ink,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
            Spacer(Modifier.weight(1f))
            if (vision.hudLine.isNotEmpty()) VisionHud(vision)
        }
    }) {
        snap?.let { Telemetry(it) }
        snap?.durationSec?.let { total ->
            LinearProgressIndicator(
                progress = { (snap.elapsedSec / total).toFloat().coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Replay progress" },
            )
        }
        PrimaryButton(text = if (state.demoMode) "Skip to the end" else "Done — analyse", onClick = c::finishCaptureEarly)
        Spacer(Modifier.height(8.dp))
    }
}

@Composable
private fun Telemetry(snap: CaptureSnapshot) {
    val dts = snap.impacts.map { it.timestampSec }.zipWithNext { a, b -> b - a }
    val lines = buildList {
        add(String.format(Locale.US, "t        %6.2f s", snap.elapsedSec))
        if (snap.impacts.isNotEmpty() || snap.samples.isEmpty()) add("impacts  ${snap.impacts.size}")
        if (dts.isNotEmpty()) add("Δt       " + dts.joinToString("  ") { String.format(Locale.US, "%.3f", it) })
        if (snap.liveFrames > 0) add("frames   ${snap.liveFrames}")
    }
    Column(
        Modifier
            .fillMaxWidth()
            .clipPanel()
            .padding(12.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
    ) {
        lines.forEach { Text(it, style = LabType.telemetry) }
    }
}

/** Live Setup: what the camera calibration is doing, in plain words, with a progress bar. */
@Composable
private fun VisionCalibrationCard(state: SessionUiState, vision: LiveVision.Status) {
    val lock = state.calibration
    val progress = vision.progress
    Column(
        Modifier
            .fillMaxWidth()
            .clipCard(highlight = lock != null)
            .padding(16.dp)
            .semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite },
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        when {
            lock != null -> {
                Text("Scale locked", style = MaterialTheme.typography.titleMedium, color = LabColors.Ink)
                val pend = (progress as? InPlaneAutoCalibrator.Progress.Locked)?.pendulum
                Text(
                    "${lock.pxPerMeter.roundToInt()} pixels per metre from the ${lock.referenceObjectMm.roundToInt()} mm reference" +
                        (pend?.let { String.format(Locale.US, ". Pendulum length %.2f m.", it.lengthM) } ?: "."),
                    style = MaterialTheme.typography.bodyLarge,
                    color = LabColors.Ink,
                )
            }
            vision.frames == 0 -> Text(
                "Waiting for the camera…",
                style = MaterialTheme.typography.bodyLarge,
                color = LabColors.InkMuted,
            )
            progress is InPlaneAutoCalibrator.Progress.Collecting -> {
                Text(progress.hint, style = MaterialTheme.typography.titleMedium, color = LabColors.Ink)
                LinearProgressIndicator(
                    progress = { progress.fraction },
                    modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Calibration progress" },
                )
                if (state.experimentType == ExperimentType.DAMPED_PENDULUM && vision.pivot == null) {
                    Text(
                        "Tap the camera view where the lanyard is held.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = LabColors.Ink,
                    )
                }
            }
        }
        if (vision.hudLine.isNotEmpty()) VisionHud(vision)
    }
}

/** HackTracker HUD line: which inference backend is running the tracker. */
@Composable
private fun VisionHud(vision: LiveVision.Status) {
    Text(
        "vision  ${vision.hudLine}",
        style = LabType.telemetry,
        color = LabColors.InkMuted,
        modifier = Modifier.semantics { contentDescription = "Vision backend: ${vision.delegate?.hudLabel ?: vision.hudLine}" },
    )
}

// ------------------------------------------------------------------ RELEASING / REASONING

@Composable
private fun WorkingScreen(message: String) {
    Column(
        Modifier.fillMaxSize().padding(20.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        CircularProgressIndicator(color = LabColors.Ink)
        Spacer(Modifier.height(16.dp))
        Text(
            message,
            style = MaterialTheme.typography.bodyLarge,
            color = LabColors.Ink,
            modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        )
    }
}

// ------------------------------------------------------------------ COACHING

@Composable
internal fun CoachingScreen(
    state: SessionUiState,
    frozen: androidx.compose.ui.graphics.ImageBitmap?,
    rotationDeg: Float,
    playing: Boolean,
    onPlay: () -> Unit,
    onStopSound: () -> Unit,
    onRetest: () -> Unit,
    onHome: () -> Unit,
    speaking: Boolean = false,
    answer: String = "",
    note: String? = null,
    onLanguage: (CoachLanguage) -> Unit = {},
    onSpeak: () -> Unit = {},
    onStopSpeak: () -> Unit = {},
    onListen: () -> Unit = {},
    onAnswer: (String) -> Unit = {},
    onExport: () -> Unit = {},
) {
    val result = state.result ?: return
    val payload = state.payload
    val impacts = if (result.experimentType == ExperimentType.BALL_BOUNCE) SketchMath.floorTouches(result.measuredCurvePoints) else emptyList()

    AdaptivePanes(spacing = 12.dp, visual = { twoPane ->
        Box(visualModifier(twoPane).clipPanel()) {
            frozen?.let {
                Image(
                    bitmap = it,
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.fillMaxSize(),
                    alpha = 0.45f,
                )
            }
            ThreeCurveArOverlay(
                type = result.experimentType,
                prediction = SketchMath.displayCurve(state.sketch),
                measured = result.measuredCurvePoints,
                ideal = result.idealCurvePoints,
                impactXs = impacts,
                rotationDeg = rotationDeg,
                modifier = Modifier.fillMaxSize(),
            )
        }
        CurveLegend()

        Button(
            onClick = if (playing) onStopSound else onPlay,
            modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
            colors = ButtonDefaults.buttonColors(containerColor = LabColors.Paper, contentColor = LabColors.Ink),
            border = androidx.compose.foundation.BorderStroke(2.dp, LabColors.Ink),
        ) {
            Text(if (playing) "Stop sound" else "Hear the Difference (headphones: left = you, right = nature)")
        }
    }) {
        if (payload != null) {
            val reply = state.coachReply
            CoachBadge(reply?.badge ?: CoachMode.GROUNDED_TEMPLATE.badge, reply?.tokensPerSecond)
            LanguageChips(state.language, onLanguage)
            Text(
                GroundedDeterministicCoach.headline(state.language),
                style = MaterialTheme.typography.titleLarge,
                color = LabColors.Ink,
                modifier = Modifier.semantics { heading() },
            )
            val asPayloadLayout = reply == null || (reply.mode == CoachMode.GROUNDED_TEMPLATE && state.language == CoachLanguage.ENGLISH)
            if (asPayloadLayout) {
                Text(payload.observation, style = MaterialTheme.typography.bodyLarge, color = LabColors.Ink)
                payload.socraticQuestions.forEach { q ->
                    Text("•  $q", style = MaterialTheme.typography.bodyLarge, color = LabColors.Ink)
                }
            } else {
                Text(reply.text, style = MaterialTheme.typography.bodyLarge, color = LabColors.Ink)
            }
            if (payload.facts.isNotEmpty()) {
                Column(Modifier.fillMaxWidth().clipPanel().padding(12.dp)) {
                    payload.facts.forEach { f ->
                        Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {}) {
                            Text(factLabel(f.key), style = MaterialTheme.typography.bodyMedium, color = LabColors.TextMuted, modifier = Modifier.weight(1f))
                            Text(f.display, style = LabType.telemetry)
                        }
                    }
                }
            }
            if (asPayloadLayout) {
                Text(
                    "Next: ${payload.nextStep}",
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.Bold,
                    color = LabColors.Ink,
                )
            }
            if (reply != null) {
                OutlinedButton(
                    onClick = if (speaking) onStopSpeak else onSpeak,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp),
                ) { Text(if (speaking) "Stop the voice" else "Listen to the coach") }
            }
            OutlinedTextField(
                value = answer,
                onValueChange = onAnswer,
                label = { Text("Your thinking: type it, or tap Answer by voice") },
                modifier = Modifier.fillMaxWidth().semantics { contentDescription = "Your answer to the coach's questions" },
                minLines = 2,
            )
            OutlinedButton(onClick = onListen, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) { Text("Answer by voice") }
            note?.let {
                Text(
                    it,
                    style = MaterialTheme.typography.bodyMedium,
                    color = LabColors.InkMuted,
                    modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                )
            }
        }
        result.measurementWarnings.forEach {
            Text(it, style = MaterialTheme.typography.bodyMedium, color = LabColors.InkMuted)
        }
        OutlinedButton(onClick = onExport, modifier = Modifier.fillMaxWidth().heightIn(min = 56.dp)) {
            Text("Save lab report (PDF) to share")
        }
        Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SecondaryButton("Home", Modifier.weight(1f), onClick = onHome)
            PrimaryButton("Test again", Modifier.weight(2f), onClick = onRetest)
        }
        Spacer(Modifier.height(8.dp))
    }
}

// ------------------------------------------------------------------ shared bits

/** Honest label for who wrote the words on screen, with the model's decode speed when it ran. */
@Composable
private fun CoachBadge(badge: String, tokensPerSecond: Double?) {
    val speed = tokensPerSecond?.let { String.format(Locale.US, "  ·  %.1f tokens/s", it) } ?: ""
    Text(
        "$badge$speed",
        style = LabType.telemetry,
        color = LabColors.Ink,
        modifier = Modifier.semantics { contentDescription = "Coach: $badge" },
    )
}

@Composable
private fun LanguageChips(selected: CoachLanguage, onSelect: (CoachLanguage) -> Unit) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.selectableGroup()) {
        listOf(CoachLanguage.ENGLISH to "English", CoachLanguage.HINDI to "हिन्दी").forEach { (lang, label) ->
            FilterChip(
                selected = selected == lang,
                onClick = { onSelect(lang) },
                label = { Text(label) },
                modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = "Coach language: $label" },
            )
        }
    }
}

/** Student-facing names for grounded facts (the keys stay machine-readable for the guardrail). */
internal fun factLabel(key: String): String = when (key) {
    "gMeasured" -> "Gravity, g"
    "restitutionE" -> "Bounciness, e"
    "heightRetainedPct" -> "Height kept per bounce"
    "energyLossPct" -> "Energy lost per bounce"
    "dampingGamma" -> "Damping rate, γ (1/s)"
    "releaseAngleDeg" -> "Release angle"
    "periodMeasuredSec" -> "Measured swing time"
    "periodIdealSec" -> "Textbook swing time"
    "periodDeviationPct" -> "Longer than textbook by"
    else -> key
}

@Composable
internal fun InfoCard(title: String, body: String) {
    Column(Modifier.fillMaxWidth().clipCard().padding(16.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        Text(title, style = MaterialTheme.typography.titleMedium, color = LabColors.Ink)
        Text(body, style = MaterialTheme.typography.bodyLarge, color = LabColors.Ink)
    }
}

@Composable
internal fun PrimaryButton(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.fillMaxWidth().heightIn(min = 56.dp),
    ) { Text(text) }
}

@Composable
internal fun SecondaryButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = modifier.heightIn(min = 56.dp)) { Text(text) }
}

/**
 * Size of a screen's main 1.1:1 visual: full width in one column; in the left pane of a wide
 * layout, as tall as the pane allows (whatever the other items leave) without exceeding its width.
 */
private fun ColumnScope.visualModifier(twoPane: Boolean): Modifier =
    if (twoPane) Modifier.weight(1f, fill = false).aspectRatio(1.1f, matchHeightConstraintsFirst = true)
    else Modifier.fillMaxWidth().aspectRatio(1.1f)

/** Poster card: a lighter tint of the block it sits on (or its own [fill]), outlined in ink. */
internal fun Modifier.clipCard(highlight: Boolean = false, fill: Color? = null): Modifier = this
    .background(fill ?: LabColors.Paper.copy(alpha = if (highlight) 0.9f else 0.32f), CardShape)
    .border(width = if (highlight) 3.dp else 2.dp, color = LabColors.Ink, shape = CardShape)

/** Ink panel for curves, replays and telemetry: dark, so the curve colours keep their contrast. */
internal fun Modifier.clipPanel(alpha: Float = 1f): Modifier = this
    .background(LabColors.Background.copy(alpha = alpha), CardShape)
    .border(width = 2.dp, color = LabColors.Ink, shape = CardShape)

private val CardShape = RoundedCornerShape(18.dp)

private tailrec fun android.content.Context.findActivity(): android.app.Activity? = when (this) {
    is android.app.Activity -> this
    is android.content.ContextWrapper -> baseContext.findActivity()
    else -> null
}
