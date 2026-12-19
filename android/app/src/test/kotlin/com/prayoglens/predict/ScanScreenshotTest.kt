package com.prayoglens.predict

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Surface
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.github.takahirom.roborazzi.captureRoboImage
import com.prayoglens.predict.scan.ScanStage
import com.prayoglens.predict.scan.ScanUiState
import com.prayoglens.predict.ui.LabColors
import com.prayoglens.predict.ui.LabTheme
import com.prayoglens.predict.ui.ScanScreen
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * Scan-a-question screens rendered from real parser + solver + template-coach output.
 * `./gradlew :app:testDebugUnitTest -Pscreenshots` → `docs/screenshots/1x_scan_*.png`.
 * Solved screens use a tall window so the whole scrolling page is in one image.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w400dp-h860dp-xhdpi")
class ScanScreenshotTest {

    @get:Rule
    val compose = createComposeRule()

    private val outDir = File(requireNotNull(System.getProperty("prayog.screenshots"))).also { it.mkdirs() }

    private fun shoot(name: String, state: ScanUiState) {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            LabTheme {
                Surface(color = LabColors.Lavender, modifier = Modifier.fillMaxSize()) {
                    ScanScreen(state, ScanTestSupport.noActions, animate = false)
                }
            }
        }
        compose.mainClock.advanceTimeBy(500)
        compose.onRoot().captureRoboImage(File(outDir, "$name.png"))
    }

    @Test
    fun start() = shoot("20_scan_start", ScanUiState(stage = ScanStage.START))

    @Test
    @Config(qualifiers = "w400dp-h2600dp-xhdpi")
    fun solvedBounce() = shoot("21_scan_solved_bounce", ScanTestSupport.solved(ScanTestSupport.BOUNCE))

    @Test
    @Config(qualifiers = "w400dp-h2600dp-xhdpi")
    fun solvedPendulum() = shoot("22_scan_solved_pendulum", ScanTestSupport.solved(ScanTestSupport.PENDULUM))

    @Test
    @Config(qualifiers = "w400dp-h1500dp-xhdpi")
    fun reviewMissingValue() = shoot("23_scan_review_missing_value", ScanTestSupport.review(ScanTestSupport.MISSING_E))

    @Test
    fun unsupported() = shoot("24_scan_unsupported", ScanTestSupport.review(ScanTestSupport.PROJECTILE))
}
