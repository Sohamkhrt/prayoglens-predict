package com.prayoglens.predict

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.MisconceptionCode
import com.prayoglens.contracts.PhysicsResult
import com.prayoglens.contracts.Point2D
import com.prayoglens.contracts.SketchPrediction
import com.prayoglens.physics.SocraticPayloadBuilder
import com.prayoglens.predict.report.LabReportData
import com.prayoglens.predict.report.LabReportPdfExporter
import com.prayoglens.slm.CoachLanguage
import com.prayoglens.slm.GroundedDeterministicCoach
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.math.abs

/**
 * Draws the report onto a real bitmap canvas (Robolectric native graphics) to check layout and
 * content. Robolectric 4.15 has no `PdfDocument` implementation, so the thin file-writing wrapper
 * (`render` / `export`) is not exercised here.
 */
@RunWith(AndroidJUnit4::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35])
class LabReportPdfExporterTest {
    private val exporter = LabReportPdfExporter()
    private val amber = Color.rgb(196, 112, 0)
    private val teal = Color.rgb(0, 128, 128)

    private fun pendulumResult(): PhysicsResult = TestPayloads.bounceResult().copy(
        experimentType = ExperimentType.DAMPED_PENDULUM,
        gMeasured = null, restitutionE = null, energyLossPct = null,
        dampingGamma = 0.04, releaseAngleDeg = 28.0, periodMeasuredSec = 1.7567, periodIdealSec = 1.7373,
        misconceptionCode = MisconceptionCode.LARGE_ANGLE_SHM_BREAKDOWN,
    )

    private fun data(
        result: PhysicsResult = TestPayloads.bounceResult(),
        sketch: SketchPrediction? = SketchPrediction(result.experimentType, listOf(Point2D(0f, 1f), Point2D(1f, 0f)), emptyList()),
        coach: String? = null,
    ) = LabReportData(
        result = result, sketch = sketch, payload = SocraticPayloadBuilder.build(result),
        coachText = coach, calibration = null, demoMode = true, dateText = "18 Dec 2026",
    )

    private fun draw(d: LabReportData): Bitmap {
        val bmp = Bitmap.createBitmap(LabReportPdfExporter.PAGE_W, LabReportPdfExporter.PAGE_H, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(Color.WHITE)
        exporter.drawPage(canvas, d) // throws if any section overflows the single page
        return bmp
    }

    private fun Bitmap.count(target: Int, tolerance: Int = 12): Int {
        var n = 0
        for (y in 0 until height) for (x in 0 until width) {
            val c = getPixel(x, y)
            if (abs(Color.red(c) - Color.red(target)) <= tolerance && abs(Color.green(c) - Color.green(target)) <= tolerance &&
                abs(Color.blue(c) - Color.blue(target)) <= tolerance
            ) n++
        }
        return n
    }

    private fun Bitmap.inkRows(): Int = (0 until height).count { y -> (0 until width).any { x -> getPixel(x, y) != Color.WHITE } }

    @Test
    fun drawsEveryExperimentAndModeOnOnePage() {
        val longHindi = GroundedDeterministicCoach().coach(SocraticPayloadBuilder.build(pendulumResult()), CoachLanguage.HINDI).text.repeat(6)
        val cases = listOf(
            data(),
            data(sketch = null),
            data(result = pendulumResult(), sketch = SketchPrediction(ExperimentType.DAMPED_PENDULUM, listOf(Point2D(0f, 1f), Point2D(1f, -0.4f)), emptyList())),
            data(coach = "word ".repeat(400)),
            data(result = pendulumResult(), coach = longHindi),
            data(result = TestPayloads.bounceResult().copy(confidenceScore = 0.2)),
        )
        cases.forEachIndexed { i, d ->
            val bmp = draw(d)
            assertTrue("case $i has ink on ${bmp.inkRows()} rows", bmp.inkRows() > 250)
        }
    }

    @Test
    fun graphShowsMeasuredAndOnlyShowsPredictionWhenOneWasDrawn() {
        val withSketch = draw(data())
        assertTrue("measured curve + legend pixels: ${withSketch.count(teal)}", withSketch.count(teal) > 150)
        assertTrue("prediction curve + legend pixels: ${withSketch.count(amber)}", withSketch.count(amber) > 80)
        val without = draw(data(sketch = null))
        assertTrue(without.count(teal) > 150)
        assertEquals("no amber ink without a prediction", 0, without.count(amber))
    }

    @Test
    fun keepsTheMarginsClear() {
        val bmp = draw(data())
        fun inkIn(x0: Int, x1: Int, y0: Int, y1: Int) =
            (y0 until y1).any { y -> (x0 until x1).any { x -> bmp.getPixel(x, y) != Color.WHITE } }
        val w = LabReportPdfExporter.PAGE_W
        val h = LabReportPdfExporter.PAGE_H
        assertFalse("left margin", inkIn(0, 28, 0, h))
        assertFalse("right margin", inkIn(w - 28, w, 0, h))
        assertFalse("top margin", inkIn(0, w, 0, 28))
        assertFalse("bottom edge", inkIn(0, w, h - 12, h))
    }

    @Test
    fun longCoachTextIsCutNotOverflowed() {
        val short = draw(data(coach = "Nature kept 61% of the height."))
        val long = draw(data(coach = "word ".repeat(2000)))
        assertTrue(long.inkRows() <= short.inkRows() + 90)
    }

    @Test
    fun wrapKeepsLinesWithinWidthAndMarksCutText() {
        val measure = { t: String -> t.length * 5f } // 5 px per character
        val words = "alpha beta gamma delta epsilon zeta eta theta iota kappa lambda mu nu xi omicron pi rho sigma tau"
        val lines = exporter.wrap(words, measure, 60f, maxLines = 3)
        assertEquals(3, lines.size)
        assertTrue(lines.dropLast(1).all { measure(it) <= 60f })
        assertTrue(lines.last().endsWith("…"))
        assertEquals(listOf("one two"), exporter.wrap("one two", measure, 600f, maxLines = 3))
        assertEquals(listOf("supercalifragilistic"), exporter.wrap("supercalifragilistic", measure, 30f, maxLines = 2))
        assertEquals("PrayogLens_ball_bounce_5.pdf", LabReportPdfExporter.fileName(ExperimentType.BALL_BOUNCE, 5))
        assertEquals("PrayogLens_damped_pendulum_5.pdf", LabReportPdfExporter.fileName(ExperimentType.DAMPED_PENDULUM, 5))
    }
}
