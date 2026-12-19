package com.prayoglens.predict

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsAtLeast
import androidx.compose.ui.test.assertWidthIsAtLeast
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.height
import androidx.compose.ui.unit.width
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.prayoglens.predict.metrics.GuardrailStatus
import com.prayoglens.predict.metrics.HackMetrics
import com.prayoglens.predict.metrics.MemoryPhase
import com.prayoglens.predict.metrics.OfflineBadge
import com.prayoglens.predict.ui.HackTrackerHud
import com.prayoglens.predict.ui.HudPanelMaxHeight
import com.prayoglens.predict.ui.HudPanelWidth
import com.prayoglens.predict.ui.LabTheme
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xxhdpi")
class HackTrackerHudTest {

    @get:Rule
    val compose = createComposeRule()

    private val metrics = HackMetrics(
        phase = MemoryPhase.B_SLM, run = 4, visionFps = 29.7, delegate = "CV_FALLBACK", acousticSyncMs = -3.2,
        tokensPerSecond = 18.4, guardrail = GuardrailStatus.VERIFIED, nativeHeapMb = 41.0, dalvikHeapMb = 9.0,
        rssMb = 388.0, thermal = "LIGHT", offline = OfflineBadge.OFFLINE_100,
    )

    private fun panel() = compose.onNode(hasContentDescription("Profiling HUD. ", substring = true))

    @Test
    fun toggleShowsAndHidesThePanelAndSpeaksItsState() {
        compose.setContent {
            LabTheme {
                var on by remember { mutableStateOf(false) }
                HackTrackerHud(metrics, on, onToggle = { on = !on })
            }
        }
        panel().assertDoesNotExist()
        compose.onNodeWithContentDescription("Profiling HUD").performClick()
        panel().assertExists()
        // The panel is one screen-reader node that speaks every row.
        for (part in listOf("Phase B: SLM  · run 4", "29.7 fps", "CV_FALLBACK", "-3.2 ms", "18.4 tok/s", "VERIFIED", "388 MB", "LIGHT", "OFFLINE 100%")) {
            compose.onNode(hasContentDescription(part, substring = true)).assertExists()
        }
        compose.onNodeWithContentDescription("Profiling HUD").performClick()
        panel().assertDoesNotExist()
    }

    @Test
    fun toggleIsAtLeast48dp() {
        compose.setContent { LabTheme { HackTrackerHud(metrics, visible = false, onToggle = {}) } }
        compose.onNodeWithContentDescription("Profiling HUD").assertHeightIsAtLeast(48.dp).assertWidthIsAtLeast(48.dp)
    }

    @Test
    fun touchesOnArControlsPassThroughThePanel() {
        var taps = 0
        compose.setContent {
            LabTheme {
                Box(Modifier.fillMaxSize()) {
                    // Stands in for an AR control that sits under the HUD panel.
                    Box(Modifier.fillMaxSize().testTag("under").clickable { taps++ })
                    HackTrackerHud(metrics, visible = true, onToggle = {}, modifier = Modifier.align(Alignment.TopEnd))
                }
            }
        }
        panel().assertExists()
        // Tap the middle of the panel itself, wherever it lands.
        val b = panel().fetchSemanticsNode().boundsInRoot
        compose.onNodeWithTag("under").performTouchInput { click(Offset(b.center.x, b.center.y)) }
        assertEquals("a tap on the panel must reach the control underneath", 1, taps)
    }

    @Test
    fun panelIsCompactSoItStaysAboveTheCoachingControls() {
        compose.setContent { LabTheme { HackTrackerHud(metrics, visible = true, onToggle = {}) } }
        val r = panel().getUnclippedBoundsInRoot()
        assertTrue("panel is ${r.height} tall, limit $HudPanelMaxHeight", r.height <= HudPanelMaxHeight)
        assertTrue("panel is ${r.width} wide, limit $HudPanelWidth", r.width <= HudPanelWidth)
    }
}


