package com.prayoglens.predict

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.MassProbeAnswer
import com.prayoglens.contracts.Point2D
import com.prayoglens.contracts.SessionPhase
import com.prayoglens.predict.capture.CaptureSnapshot
import com.prayoglens.predict.capture.VisionGate
import com.prayoglens.predict.sensors.Horizon
import com.prayoglens.predict.sensors.ImuHorizonStabilizer
import com.prayoglens.predict.session.SessionController
import com.prayoglens.predict.session.SessionUiState
import com.prayoglens.predict.sketch.SketchMath
import com.prayoglens.predict.ui.CalibrateScreen
import com.prayoglens.predict.ui.CaptureScreen
import com.prayoglens.predict.ui.CoachingScreen
import com.prayoglens.predict.ui.HomeScreen
import com.prayoglens.predict.ui.LabColors
import com.prayoglens.predict.ui.LabTheme
import com.prayoglens.predict.ui.PhaseHeader
import com.prayoglens.predict.ui.PredictScreen
import java.io.File
import kotlin.math.abs
import kotlin.math.cos
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Renders the real session screens on the JVM (Robolectric native graphics) with state produced by
 * the real [SessionController] + Demo Replay fixtures. Run with:
 * `./gradlew :app:testDebugUnitTest -Pscreenshots` → PNGs in `docs/screenshots/`.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xxhdpi")
class AppScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    private val outDir = File(requireNotNull(System.getProperty("prayog.screenshots"))).also { it.mkdirs() }

    private fun TestScope.newController(): SessionController {
        var c: SessionController? = null
        c = SessionController(
            scope = this,
            sources = AppTestSupport.factory(),
            visionGate = VisionGate { },
            computeDispatcher = StandardTestDispatcher(testScheduler),
        )
        return c
    }

    /** A wobbly, human-looking bounce stroke (decays too slowly: intuition vs. nature). */
    private fun handDrawnStroke(): List<Point2D> = (0..80).map { i ->
        val x = i / 80f
        val envelope = 1f - 0.55f * x
        Point2D(0.03f + x * 0.95f, envelope * abs(cos(x * 8.6f + 0.02f)) + 0.01f * cos(x * 40f))
    }

    private fun shoot(name: String, phase: SessionPhase, content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            LabTheme {
                Surface(color = LabColors.mood(phase), modifier = Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize()) {
                        PhaseHeader(phase)
                        Box(Modifier.fillMaxWidth().weight(1f)) { content() }
                    }
                }
            }
        }
        compose.mainClock.advanceTimeBy(400)
        compose.onRoot().captureRoboImage(File(outDir, "$name.png").path)
    }

    @Test
    fun home() = runTest {
        val c = newController()
        val home = c.state.value
        shoot("01_home", SessionPhase.IDLE) { HomeScreen(home, c) }
    }

    @Test
    fun calibrateLiveTilted() = runTest {
        val c = newController()
        c.begin()
        val s = c.state.value.copy(demoMode = false)
        shoot("02_setup_tilt_warning", SessionPhase.CALIBRATING) {
            CalibrateScreen(s, Horizon(rollDeg = 16f, pitchDeg = 4f), ImuHorizonStabilizer.Mode.ROTATION_VECTOR, c)
        }
    }

    @Test
    fun predictDrawn() = runTest {
        val c = newController()
        c.begin(); c.confirmCalibration()
        c.updateSketch(SketchMath.fromStroke(handDrawnStroke(), ExperimentType.BALL_BOUNCE))
        c.answerMassProbe(MassProbeAnswer.SAME)
        val predict = c.state.value
        shoot("03_predict_draw", SessionPhase.PREDICTING) { PredictScreen(predict, c) }
    }

    @Test
    fun captureReplayMidRun() = runTest {
        val c = newController()
        c.begin(); c.confirmCalibration()
        // Freeze the demo replay just after the second bounce was heard.
        val snaps = AppTestSupport.demoSource(ExperimentType.BALL_BOUNCE).capture()
            .takeWhile { it.elapsedSec <= 1.50 }.toList()
        val snap: CaptureSnapshot = snaps.last()
        val s = c.state.value.copy(phase = SessionPhase.CAPTURING, capture = snap)
        shoot("04_observe_demo_replay", SessionPhase.CAPTURING) { CaptureScreen(s, c) }
    }

    @Test
    @Config(qualifiers = "w400dp-h1500dp-xxhdpi")
    fun coachingBounce() = runTest {
        val s = finishedRun(ExperimentType.BALL_BOUNCE) { SketchMath.fromStroke(handDrawnStroke(), ExperimentType.BALL_BOUNCE) }
        shoot("05_explain_bounce", SessionPhase.COACHING) { coaching(s) }
    }

    @Test
    @Config(qualifiers = "w400dp-h1500dp-xxhdpi")
    fun coachingPendulum() = runTest {
        val s = finishedRun(ExperimentType.DAMPED_PENDULUM) { SketchMath.fromKeepFraction(0.97f, ExperimentType.DAMPED_PENDULUM) }
        shoot("06_explain_pendulum", SessionPhase.COACHING) { coaching(s) }
    }

    @Composable
    private fun coaching(s: SessionUiState) = CoachingScreen(
        state = s, frozen = null, rotationDeg = 0f, playing = false,
        onPlay = {}, onStopSound = {}, onRetest = {}, onHome = {},
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.finishedRun(
        type: ExperimentType,
        sketch: () -> com.prayoglens.contracts.SketchPrediction?,
    ): SessionUiState {
        val c = newController()
        c.selectExperiment(type)
        c.begin(); c.confirmCalibration()
        c.updateSketch(sketch())
        c.startCapture()
        advanceUntilIdle()
        check(c.state.value.phase == SessionPhase.COACHING)
        return c.state.value
    }

    // ---- landscape and tablet layouts (see AdaptiveLayoutTest for the geometry checks)

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun tabletLandscapeExplain() = runTest {
        val s = finishedRun(ExperimentType.BALL_BOUNCE) { SketchMath.fromStroke(handDrawnStroke(), ExperimentType.BALL_BOUNCE) }
        shoot("10_tablet_landscape_explain", SessionPhase.COACHING) { coaching(s) }
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun tabletLandscapePredict() = runTest {
        val c = newController()
        c.begin(); c.confirmCalibration()
        c.updateSketch(SketchMath.fromStroke(handDrawnStroke(), ExperimentType.BALL_BOUNCE))
        val predict = c.state.value
        shoot("11_tablet_landscape_predict", SessionPhase.PREDICTING) { PredictScreen(predict, c) }
    }

    @Test
    @Config(qualifiers = "w800dp-h1280dp-port-mdpi")
    fun tabletPortraitExplain() = runTest {
        val s = finishedRun(ExperimentType.DAMPED_PENDULUM) { SketchMath.fromKeepFraction(0.97f, ExperimentType.DAMPED_PENDULUM) }
        shoot("12_tablet_portrait_explain", SessionPhase.COACHING) { coaching(s) }
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xxhdpi")
    fun phoneLandscapeExplain() = runTest {
        val s = finishedRun(ExperimentType.BALL_BOUNCE) { SketchMath.fromStroke(handDrawnStroke(), ExperimentType.BALL_BOUNCE) }
        shoot("13_phone_landscape_explain", SessionPhase.COACHING) { coaching(s) }
    }

    @Test
    @Config(qualifiers = "w400dp-h1500dp-xxhdpi")
    fun profilingHudOverCoaching() = runTest {
        val s = finishedRun(ExperimentType.BALL_BOUNCE) { SketchMath.fromStroke(handDrawnStroke(), ExperimentType.BALL_BOUNCE) }
        val m = com.prayoglens.predict.metrics.HackMetrics(
            phase = com.prayoglens.predict.metrics.MemoryPhase.B_SLM, run = 7, visionFps = 29.7, delegate = "CV_FALLBACK",
            acousticSyncMs = -3.2, tokensPerSecond = 18.4, guardrail = com.prayoglens.predict.metrics.GuardrailStatus.VERIFIED,
            nativeHeapMb = 41.0, dalvikHeapMb = 9.0, rssMb = 388.0, thermal = "LIGHT",
            offline = com.prayoglens.predict.metrics.OfflineBadge.OFFLINE_100,
        )
        shoot("09_profiling_hud", SessionPhase.COACHING) {
            Box(Modifier.fillMaxSize()) {
                coaching(s)
                // Same placement as SessionScreens: below the phase header, right edge.
                com.prayoglens.predict.ui.HackTrackerHud(
                    m, visible = true, onToggle = {},
                    modifier = Modifier.align(androidx.compose.ui.Alignment.TopEnd).padding(top = 56.dp, end = 8.dp),
                )
            }
        }
    }
}
