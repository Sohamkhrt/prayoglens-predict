package com.prayoglens.predict

import android.content.pm.PackageManager
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.prayoglens.predict.scan.ScanUiState
import com.prayoglens.predict.ui.LabColors
import com.prayoglens.predict.ui.LabTheme
import com.prayoglens.predict.ui.ScanScreen
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** The scan screens on the JVM: what the student sees, screen-reader text and 48 dp targets. */
@RunWith(AndroidJUnit4::class)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xxhdpi")
class ScanScreenTest {

    @get:Rule
    val compose = createComposeRule()

    private fun show(state: ScanUiState) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            LabTheme {
                Surface(color = LabColors.Lavender, modifier = Modifier.fillMaxSize()) {
                    ScanScreen(state, ScanTestSupport.noActions, animate = false)
                }
            }
        }
        compose.mainClock.advanceTimeBy(100)
    }

    private fun assertTouchTargets() {
        val nodes = compose.onAllNodes(hasClickAction()).fetchSemanticsNodes()
        assertTrue(nodes.isNotEmpty())
        for (n in nodes) {
            val h = with(compose.density) { n.size.height.toDp() }
            val label = n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.Text) { null }?.joinToString()
                ?: n.config.getOrElseNullable(androidx.compose.ui.semantics.SemanticsProperties.EditableText) { null }?.text
            assertTrue("touch target '$label' is $h tall", h >= 47.5.dp)
        }
    }

    @Test
    fun solvedBounceShowsTheAnswerDiagramWorkingCheckAndIntuition() {
        show(ScanTestSupport.solved(ScanTestSupport.BOUNCE))
        compose.onNodeWithText("Matched a solved problem type: height after n bounces.").assertExists()
        compose.onNodeWithText("Height after bounce 3").assertExists()
        compose.onNodeWithText("0.524 m").assertExists()
        compose.onNode(hasContentDescription("h1 1.28 m", substring = true)).assertExists()
        compose.onNode(hasContentDescription("Solid cyan: this problem", substring = true)).assertExists()
        compose.onNodeWithText("h3 = 0.800^6 × 2.00 = 0.524 m").assertExists()
        compose.onNodeWithText("Checked by the lab's solvers ✓").assertExists()
        compose.onNode(hasText("Intuition says a ball loses the same amount of height", substring = true)).assertExists()
        compose.onNodeWithText("Grounded template coach").assertExists()
        assertTouchTargets()
    }

    @Test
    fun solvedPendulumLabelsTheDiagramAndShowsTheWorkedSpeed() {
        show(ScanTestSupport.solved(ScanTestSupport.PENDULUM))
        compose.onNodeWithText("2.21 m/s").assertExists()
        compose.onNode(hasContentDescription("string length 0.500 m, released from 60.0°", substring = true)).assertExists()
        compose.onNodeWithText("2. Speed at the bottom").assertExists()
        compose.onNode(hasText("At 60.0° the swing is wide", substring = true)).assertExists()
        assertTouchTargets()
    }

    @Test
    fun unsupportedQuestionIsNamedAndSolveIsDisabled() {
        show(ScanTestSupport.review(ScanTestSupport.PROJECTILE))
        compose.onNode(hasText("This looks like a projectile question", substring = true)).assertExists()
        compose.onNodeWithText("Read this text again").assertExists()
        assertTrue("no solve button before an experiment is chosen", compose.onAllNodesWithText("Solve").fetchSemanticsNodes().isEmpty())
        assertTouchTargets()
    }

    @Test
    fun missingValueIsAskedForAndSolveWaitsForIt() {
        show(ScanTestSupport.review(ScanTestSupport.MISSING_E))
        compose.onNode(hasText("To finish, I still need: Coefficient of restitution e", substring = true)).assertExists()
        compose.onNodeWithText("Coefficient of restitution e").assertExists()
        compose.onNodeWithText("From: dropped from a height of 4 m").assertExists()
        assertTouchTargets()
    }

    @Test
    fun lowConfidencePhotoSaysSoBeforeAnyAnswer() {
        show(ScanTestSupport.review(ScanTestSupport.BOUNCE, ocrConfidence = 0.42))
        compose.onNode(hasText("text confidence 42%. Please check it carefully.", substring = true)).assertExists()
        compose.onNode(hasText("hard to read", substring = true)).assertExists()
    }

    @Test
    fun appDeclaresNoNetworkPermissionEvenWithTheOcrLibrary() {
        val ctx = ApplicationProvider.getApplicationContext<android.content.Context>()
        val info = ctx.packageManager.getPackageInfo(ctx.packageName, PackageManager.GET_PERMISSIONS)
        val requested = info.requestedPermissions?.toList().orEmpty()
        assertTrue(requested.toString(), "android.permission.CAMERA" in requested)
        assertFalse(requested.toString(), "android.permission.INTERNET" in requested)
        assertFalse(requested.toString(), "android.permission.ACCESS_NETWORK_STATE" in requested)
    }
}
