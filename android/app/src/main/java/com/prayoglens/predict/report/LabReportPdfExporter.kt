package com.prayoglens.predict.report

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.Point2D
import com.prayoglens.predict.ui.factLabel
import java.io.File
import java.io.OutputStream
import java.util.Locale

/**
 * One-page, print-friendly A4 practical record for school submission, drawn with Android's
 * [PdfDocument]. It is built from the same grounded numbers as the coach (never from model text
 * except the already-verified coach summary) and needs no network to create or share.
 *
 * Sections: Aim, Apparatus, Observations, Prediction vs. Measured graph, Residual table,
 * Misconception summary, Verification retest check.
 */
class LabReportPdfExporter {

    companion object {
        const val PAGE_W = 595
        const val PAGE_H = 842
        private const val M = 36f
        private val INK = Color.rgb(30, 30, 36)
        private val MUTED = Color.rgb(100, 100, 110)
        private val PREDICT = Color.rgb(196, 112, 0)
        private val MEASURED = Color.rgb(0, 128, 128)
        private val IDEAL = Color.rgb(120, 120, 130)
        private val GRID = Color.rgb(215, 215, 222)

        fun fileName(type: ExperimentType, nowMs: Long): String {
            val slug = if (type == ExperimentType.BALL_BOUNCE) "ball_bounce" else "damped_pendulum"
            return "PrayogLens_${slug}_$nowMs.pdf"
        }
    }

    /** Writes the report to [dir] (created if needed) and returns the file. */
    fun export(data: LabReportData, dir: File, nowMs: Long = System.currentTimeMillis()): File {
        dir.mkdirs()
        val file = File(dir, fileName(data.result.experimentType, nowMs))
        file.outputStream().use { render(data, it) }
        return file
    }

    fun render(data: LabReportData, out: OutputStream) {
        val doc = PdfDocument()
        try {
            val page = doc.startPage(PdfDocument.PageInfo.Builder(PAGE_W, PAGE_H, 1).create())
            drawPage(page.canvas, data)
            doc.finishPage(page)
            doc.writeTo(out)
        } finally {
            doc.close()
        }
    }

    // ------------------------------------------------------------------------------------------

    private fun paint(size: Float, color: Int = INK, bold: Boolean = false) = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        textSize = size
        this.color = color
        typeface = if (bold) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
    }

    /** Draws the whole record onto [c] (A4, 595 × 842). Throws if a section would overflow the page. */
    internal fun drawPage(c: Canvas, d: LabReportData) {
        val bounce = d.result.experimentType == ExperimentType.BALL_BOUNCE
        val contentW = PAGE_W - 2 * M
        var y = M

        // Header
        c.drawText("PrayogLens Predict — Practical Record", M, y + 16, paint(16f, INK, bold = true))
        y += 22
        val title = if (bounce) "Ball Bounce and Coefficient of Restitution" else "Damped Pendulum and Simple Harmonic Motion"
        c.drawText(title, M, y + 12, paint(12f, INK, bold = true))
        y += 16
        val mode = if (d.demoMode) "Demo Replay data" else "Live measurement"
        c.drawText("Date: ${d.dateText}     Data: $mode     Name: ______________________   Class: ______", M, y + 10, paint(9f, MUTED))
        y += 18
        y = rule(c, y) + 8

        // Aim
        y = heading(c, "Aim", y)
        y = paragraph(
            c,
            if (bounce) "To study how a bouncing ball's height decays with each bounce and to find its coefficient of restitution."
            else "To study the damped swing of a simple pendulum and compare its period with the formula T = 2π√(L/g).",
            y, contentW, paint(9.5f), maxLines = 2,
        )

        // Apparatus
        y = heading(c, "Apparatus", y + 2)
        y = paragraph(
            c,
            if (bounce) "40 mm table-tennis ball (also the scale reference), smartphone with camera and microphone, a hard flat floor, a marked release height."
            else "ID badge 85.6 × 54 mm on a lanyard (bob and scale reference), fixed pivot, smartphone on a stand facing the swing plane.",
            y, contentW, paint(9.5f), maxLines = 3,
        )

        // Observations
        y = heading(c, "Observations (measured by the app)", y + 2)
        val facts = d.payload?.facts.orEmpty()
        if (facts.isEmpty()) {
            y = paragraph(c, "The measurement was too uncertain to quote numbers, so none are recorded.", y, contentW, paint(9.5f), maxLines = 2)
        } else {
            val colW = contentW / 2
            val p = paint(9.5f)
            val pb = paint(9.5f, INK, bold = true)
            facts.take(8).forEachIndexed { i, f ->
                val x = M + (i % 2) * colW
                val rowY = y + (i / 2) * 13f
                c.drawText("${factLabel(f.key)}:", x, rowY + 10, p)
                c.drawText(f.display, x + colW - 70, rowY + 10, pb)
            }
            y += ((facts.take(8).size + 1) / 2) * 13f + 2
        }

        // Graph
        y = heading(c, "Prediction vs. Measured", y + 4)
        val graph = RectF(M + 30, y + 18, PAGE_W - M - 4, y + 18 + 165)
        drawGraph(c, graph, d, bounce)
        y = graph.bottom + 20

        // Residual table
        y = heading(c, "Residuals (measured − predicted)", y)
        y = drawResidualTable(c, d, y, contentW, bounce)

        // Misconception summary
        y = heading(c, "Misconception summary: Your Intuition vs. Nature", y + 4)
        val summary = d.coachText?.takeIf { it.isNotBlank() } ?: d.payload?.let { it.observation + " " + it.socraticQuestions.joinToString(" ") }
            ?: "No comparison was made because no prediction was drawn."
        y = paragraph(c, summary, y, contentW, paint(9.5f), maxLines = 7)

        // Verification retest
        y = heading(c, "Verification retest check", y + 4)
        val next = d.payload?.nextStep ?: "Draw a prediction, then run the experiment again."
        y = paragraph(c, "Next step: $next", y, contentW, paint(9.5f), maxLines = 2)
        val p = paint(9.5f)
        c.drawText("Retest prediction: ____________   Retest measured: ____________", M, y + 14, p)
        box(c, M, y + 22)
        c.drawText("Gap smaller", M + 14, y + 31, p)
        box(c, M + 110, y + 22)
        c.drawText("Same / larger: new idea to test ____________________", M + 124, y + 31, p)
        y += 40

        check(y <= PAGE_H - M + 4) { "Report overflowed the page: y=$y" }
        c.drawText("Created offline by PrayogLens Predict. Numbers come from on-device measurement.", M, PAGE_H - M + 14, paint(7.5f, MUTED))
    }

    private fun rule(c: Canvas, y: Float): Float {
        c.drawLine(M, y, PAGE_W - M, y, Paint().apply { color = GRID; strokeWidth = 1f })
        return y
    }

    private fun heading(c: Canvas, text: String, y: Float): Float {
        c.drawText(text, M, y + 11, paint(10.5f, MEASURED, bold = true))
        return y + 16
    }

    private fun box(c: Canvas, x: Float, y: Float) {
        c.drawRect(x, y, x + 10, y + 10, Paint().apply { color = INK; style = Paint.Style.STROKE; strokeWidth = 1f })
    }

    /** Word-wraps [text] into at most [maxLines] lines (ellipsis when cut) and returns the new y. */
    private fun paragraph(c: Canvas, text: String, y: Float, width: Float, p: Paint, maxLines: Int): Float {
        val lines = wrap(text, p::measureText, width, maxLines)
        lines.forEachIndexed { i, line -> c.drawText(line, M, y + 10 + i * 12.5f, p) }
        return y + lines.size * 12.5f + 2
    }

    internal fun wrap(text: String, measure: (String) -> Float, width: Float, maxLines: Int): List<String> {
        val words = text.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val lines = mutableListOf<String>()
        var line = StringBuilder()
        var i = 0
        while (i < words.size) {
            val candidate = if (line.isEmpty()) words[i] else "$line ${words[i]}"
            if (measure(candidate) <= width || line.isEmpty()) {
                line = StringBuilder(candidate)
                i++
            } else {
                lines += line.toString()
                line = StringBuilder()
                if (lines.size == maxLines) break
            }
        }
        if (lines.size < maxLines && line.isNotEmpty()) lines += line.toString()
        if (i < words.size && lines.isNotEmpty()) lines[lines.lastIndex] = lines.last().trimEnd('.', ',', ' ') + "…"
        return lines.take(maxLines)
    }

    private fun drawGraph(c: Canvas, r: RectF, d: LabReportData, bounce: Boolean) {
        val axis = Paint().apply { color = INK; strokeWidth = 1.2f }
        val grid = Paint().apply { color = GRID; strokeWidth = 0.6f }
        val small = paint(7.5f, MUTED)
        val yMin = if (bounce) 0.0 else -1.0
        val yMax = 1.0
        fun px(x: Double) = r.left + (x * r.width()).toFloat()
        fun py(v: Double) = r.bottom - (((v - yMin) / (yMax - yMin)) * r.height()).toFloat()

        for (k in 0..4) {
            val gy = r.top + k * r.height() / 4
            c.drawLine(r.left, gy, r.right, gy, grid)
        }
        c.drawLine(r.left, r.top, r.left, r.bottom, axis)
        c.drawLine(r.left, r.bottom, r.right, r.bottom, axis)
        c.drawText(if (bounce) "1.0" else "+1", r.left - 20, r.top + 8, small)
        c.drawText(if (bounce) "0" else "-1", r.left - 14, r.bottom, small)
        if (!bounce) c.drawText("0", r.left - 14, py(0.0) + 3, small)
        val yLabel = if (bounce) "height / release height" else "angle / release angle"
        c.drawText(yLabel, r.right - small.measureText(yLabel), r.top - 6, small)
        c.drawText("time across the run →", r.right - 82, r.bottom + 11, small)

        fun curve(points: List<Point2D>, color: Int, width: Float, dashed: Boolean = false) {
            if (points.size < 2) return
            val path = Path()
            points.sortedBy { it.x }.forEachIndexed { i, pt ->
                val x = px(pt.x.toDouble())
                val y = py(pt.y.toDouble().coerceIn(yMin, yMax))
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                this.color = color; strokeWidth = width; style = Paint.Style.STROKE; strokeJoin = Paint.Join.ROUND
                if (dashed) pathEffect = android.graphics.DashPathEffect(floatArrayOf(5f, 4f), 0f)
            }
            c.drawPath(path, paint)
        }
        curve(d.result.idealCurvePoints, IDEAL, 1.4f, dashed = true)
        d.sketch?.let { curve(it.normalizedPoints, PREDICT, 1.8f) }
        curve(d.result.measuredCurvePoints, MEASURED, 2.2f)

        // Legend
        var lx = r.left
        listOf(
            Triple("Your prediction", PREDICT, d.sketch != null),
            Triple("Textbook ideal", IDEAL, true),
            Triple("Measured", MEASURED, true),
        ).forEach { (label, color, shown) ->
            if (!shown) return@forEach
            c.drawLine(lx, r.top - 9, lx + 16, r.top - 9, Paint().apply { this.color = color; strokeWidth = 2.5f })
            c.drawText(label, lx + 20, r.top - 6, small)
            lx += 20 + small.measureText(label) + 14
        }
    }

    private fun drawResidualTable(c: Canvas, d: LabReportData, top: Float, width: Float, bounce: Boolean): Float {
        val rows = ReportMath.residualTable(d.sketch, d.result)
        val labelW = 92f
        val colW = (width - labelW) / ReportMath.COLUMNS
        val p = paint(8f)
        val head = paint(8f, INK, bold = true)
        val line = Paint().apply { color = GRID; strokeWidth = 0.6f }
        val labels = listOf(
            "Time (fraction)",
            if (bounce) "Predicted height" else "Predicted angle",
            if (bounce) "Measured height" else "Measured angle",
            "Residual",
        )
        fun num(v: Double?) = v?.let { String.format(Locale.US, "%+.2f", it).let { s -> if (s.startsWith("+")) " ${s.drop(1)}" else s } } ?: "–"
        fun plain(v: Double?) = v?.let { String.format(Locale.US, "%.2f", it) } ?: "–"
        var y = top
        labels.forEachIndexed { r, label ->
            val ry = y + r * 13f
            c.drawText(label, M, ry + 10, if (r == 0) head else p)
            rows.forEachIndexed { i, row ->
                val text = when (r) {
                    0 -> String.format(Locale.US, "%.1f", row.t)
                    1 -> plain(row.predicted)
                    2 -> plain(row.measured)
                    else -> num(row.residual)
                }
                c.drawText(text, M + labelW + i * colW, ry + 10, if (r == 0) head else p)
            }
            c.drawLine(M, ry + 13, M + width, ry + 13, line)
        }
        y += labels.size * 13f
        val rmse = d.result.sketchRmse
        val tail = if (rmse != null) String.format(Locale.US, "Prediction RMSE: %.2f   Fit quality R²: %.2f", rmse, d.result.rSquared)
        else String.format(Locale.US, "No prediction drawn.   Fit quality R²: %.2f", d.result.rSquared)
        c.drawText(tail, M, y + 10, paint(8.5f, MUTED))
        return y + 14
    }
}
