package com.prayoglens.predict

import android.content.pm.ActivityInfo
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.hasAnyDescendant
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.SessionPhase
import com.prayoglens.predict.capture.VisionGate
import com.prayoglens.predict.session.SessionController
import com.prayoglens.predict.session.SessionUiState
import com.prayoglens.predict.sketch.SketchMath
import com.prayoglens.predict.ui.CaptureScreen
import com.prayoglens.predict.ui.CoachingScreen
import com.prayoglens.predict.ui.HomeScreen
import com.prayoglens.predict.ui.LabColors
import com.prayoglens.predict.ui.LabLayout
import com.prayoglens.predict.ui.LabTheme
import com.prayoglens.predict.ui.PredictScreen
import com.prayoglens.predict.ui.orientationFor
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Landscape and tablet layouts of the real session screens, rendered by Robolectric at the window
 * sizes named in each test. Geometry is checked from the laid-out semantics tree, so these run in
 * the normal gate (no screenshots needed).
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-port-xxhdpi")
class AdaptiveLayoutTest {

    @get:Rule
    val compose = createComposeRule()

    // ---- pure rules

    @Test
    fun windowSizesMapToTheExpectedArrangement() {
        assertFalse("phone portrait", LabLayout(400f, 860f).twoPane)
        assertTrue("phone landscape", LabLayout(860f, 400f).twoPane)
        assertTrue("small phone landscape", LabLayout(640f, 360f).twoPane)
        assertFalse("tablet portrait", LabLayout(800f, 1280f).twoPane)
        assertTrue("tablet landscape", LabLayout(1280f, 800f).twoPane)
        assertTrue("unfolded foldable, taller than wide", LabLayout(840f, 900f).twoPane)
        assertFalse("split-screen half of a phone", LabLayout(560f, 400f).twoPane)
        assertEquals(640f, LabLayout(800f, 1280f).columnWidthDp)
        assertEquals(400f, LabLayout(400f, 860f).columnWidthDp)
    }

    @Test
    fun liveCameraStepsStayPortraitEverythingElseFollowsTheDevice() {
        val portrait = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        val free = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        for (p in listOf(SessionPhase.CALIBRATING, SessionPhase.PREDICTING, SessionPhase.CAPTURING, SessionPhase.RELEASING_VISION)) {
            assertEquals("live $p", portrait, orientationFor(p, demoMode = false))
            assertEquals("demo $p", free, orientationFor(p, demoMode = true))
        }
        for (p in listOf(SessionPhase.IDLE, SessionPhase.REASONING_SLM, SessionPhase.COACHING)) {
            assertEquals("live $p", free, orientationFor(p, demoMode = false))
        }
    }

    // ---- rendered screens

    private fun TestScope.newController() = SessionController(
        scope = this,
        sources = AppTestSupport.factory(),
        visionGate = VisionGate { },
        computeDispatcher = StandardTestDispatcher(testScheduler),
    )

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun TestScope.finishedBounce(): SessionUiState {
        val c = newController()
        c.begin(); c.confirmCalibration()
        c.updateSketch(SketchMath.fromKeepFraction(0.8f, ExperimentType.BALL_BOUNCE))
        c.startCapture()
        advanceUntilIdle()
        check(c.state.value.phase == SessionPhase.COACHING)
        return c.state.value
    }

    private fun show(content: @Composable () -> Unit) {
        compose.mainClock.autoAdvance = false // the overlay's impact ripples animate forever
        compose.setContent {
            LabTheme {
                Surface(color = LabColors.Paper, modifier = Modifier.fillMaxSize()) { Box(Modifier.fillMaxSize()) { content() } }
            }
        }
        compose.mainClock.advanceTimeBy(400)
    }

    private fun coaching(s: SessionUiState) = show {
        CoachingScreen(state = s, frozen = null, rotationDeg = 0f, playing = false, onPlay = {}, onStopSound = {}, onRetest = {}, onHome = {})
    }

    private fun boundsOfDescription(prefix: String): DpRect =
        compose.onNode(hasContentDescription(prefix, substring = true)).getUnclippedBoundsInRoot()

    private fun boundsOfText(text: String): DpRect = compose.onNodeWithText(text).getUnclippedBoundsInRoot()

    private fun rootBounds(): DpRect = compose.onRoot().getUnclippedBoundsInRoot()

    @Test
    fun phonePortraitExplainStacksGraphAboveTheCoach() = runTest {
        coaching(finishedBounce())
        val graph = boundsOfDescription("Three curves")
        val save = boundsOfText("Save lab report (PDF) to share")
        assertEquals(360f, graph.width.value, 1f) // 400 dp minus 20 dp padding each side
        assertTrue("controls below the graph", save.top >= graph.bottom)
        assertEquals(graph.left.value, save.left.value, 1f)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun tabletLandscapeExplainPutsTheGraphBesideTheCoach() = runTest {
        coaching(finishedBounce())
        val root = rootBounds()
        val graph = boundsOfDescription("Three curves")
        val save = boundsOfText("Save lab report (PDF) to share")
        val headline = boundsOfText("Your Intuition vs. Nature")
        assertTrue("coach pane right of the graph", headline.left >= graph.right && save.left >= graph.right)
        assertTrue("coach starts at the top, not below the graph", headline.top < graph.bottom)
        assertTrue("graph fits on screen without scrolling", graph.bottom <= root.bottom && graph.top >= 0.dp)
        assertTrue("graph uses the pane height (${graph.height})", graph.height >= 500.dp)
        assertEquals("graph keeps its 1.1:1 shape", 1.1f, graph.width / graph.height, 0.02f)
        compose.onNodeWithText("Hear the Difference", substring = true).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w800dp-h1280dp-port-mdpi")
    fun tabletPortraitExplainIsOneCentredReadableColumn() = runTest {
        coaching(finishedBounce())
        val graph = boundsOfDescription("Three curves")
        val save = boundsOfText("Save lab report (PDF) to share")
        assertEquals(600f, graph.width.value, 1f) // 640 dp column minus padding
        assertEquals(100f, graph.left.value, 1f) // (800 − 640) / 2 + 20
        assertTrue(save.top >= graph.bottom)
    }

    @Test
    @Config(qualifiers = "w860dp-h400dp-land-xxhdpi")
    fun phoneLandscapeExplainKeepsEveryControlReachable() = runTest {
        coaching(finishedBounce())
        val root = rootBounds()
        val graph = boundsOfDescription("Three curves")
        assertTrue("graph fits the short screen (${graph.bottom} vs ${root.bottom})", graph.bottom <= root.bottom)
        // The right pane scrolls far enough to bring its last button fully on screen. (Checked from
        // the scroll range: performScrollTo animates, and the overlay's endless ripple keeps the
        // test clock on manual advance, so the animation would never finish.)
        val pane = compose.onNode(hasScrollAction() and hasAnyDescendant(hasText("Test again")))
        val paneBounds = pane.getUnclippedBoundsInRoot()
        val range = pane.fetchSemanticsNode().config[SemanticsProperties.VerticalScrollAxisRange]
        val density = compose.density.density
        assertTrue("pane is the right-hand column", paneBounds.left >= graph.right)
        for (label in listOf("Listen to the coach", "Answer by voice", "Save lab report (PDF) to share", "Test again", "Home")) {
            val b = boundsOfText(label)
            assertTrue("$label is in the right pane", b.left >= graph.right)
            assertTrue("$label is at least 48 dp tall (${b.height})", b.height >= 48.dp)
            val overflowPx = (b.bottom - paneBounds.bottom).value * density
            assertTrue("$label can be scrolled into view ($overflowPx px needed, ${range.maxValue()} available)", overflowPx <= range.maxValue() + 1f)
        }
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun tabletLandscapePredictPutsTheCanvasBesideTheControls() = runTest {
        val c = newController()
        c.begin(); c.confirmCalibration()
        val s = c.state.first()
        show { PredictScreen(s, c) }
        val canvas = boundsOfDescription("Drag a finger")
        val play = boundsOfText("Play the run")
        assertTrue("controls right of the canvas", play.left >= canvas.right)
        assertTrue("canvas fully on screen", canvas.bottom <= rootBounds().bottom)
        assertEquals(1.1f, canvas.width / canvas.height, 0.02f)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun tabletLandscapeDemoReplaySitsBesideItsControls() = runTest {
        val c = newController()
        c.begin(); c.confirmCalibration()
        val snap = AppTestSupport.demoSource(ExperimentType.BALL_BOUNCE).capture().first()
        val s = c.state.value.copy(phase = SessionPhase.CAPTURING, capture = snap)
        show { CaptureScreen(s, c) }
        val replay = boundsOfDescription("Replay of the ball drop")
        val skip = boundsOfText("Skip to the end")
        assertTrue("button right of the replay", skip.left >= replay.right)
        assertTrue("replay fills the pane height", replay.height >= 600.dp)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land-mdpi")
    fun tabletLandscapeHomeCapsTheColumnWidth() = runTest {
        val c = newController()
        val s = c.state.value
        show { HomeScreen(s, c) }
        val title = boundsOfText("Your Intuition vs. Nature")
        assertTrue("column centred, not stretched (${title.left})", title.left >= 320.dp) // (1280 − 640) / 2
        assertTrue(title.right <= 960.dp)
    }
}
