package com.prayoglens.predict.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.semantics.clearAndSetSemantics
import com.prayoglens.contracts.ExperimentType

/**
 * Black line-art characters in the poster style: a ping-pong ball with a face that has just
 * bounced, and an ID badge with a face swinging on its lanyard. Purely decorative, so they are
 * hidden from screen readers. Drawn in a 100 × 100 box and scaled to the canvas.
 */
@Composable
fun ExperimentDoodle(type: ExperimentType, modifier: Modifier = Modifier, ink: Color = LabColors.Ink, fill: Color = LabColors.Paper) {
    Canvas(modifier.clearAndSetSemantics {}) {
        val u = size.minDimension / 100f
        val line = Stroke(width = 3.2f * u, cap = StrokeCap.Round, join = StrokeJoin.Round)
        when (type) {
            ExperimentType.BALL_BOUNCE -> bouncyBall(u, ink, fill, line)
            ExperimentType.DAMPED_PENDULUM -> swingingBadge(u, ink, fill, line)
        }
    }
}

private fun DrawScope.p(x: Float, y: Float, u: Float) = Offset(x * u, y * u)

private fun DrawScope.bouncyBall(u: Float, ink: Color, fill: Color, line: Stroke) {
    // Floor with a scuff where it landed.
    drawLine(ink, p(8f, 92f, u), p(92f, 92f, u), strokeWidth = line.width, cap = StrokeCap.Round)
    drawLine(ink, p(36f, 86f, u), p(30f, 80f, u), strokeWidth = line.width * 0.8f, cap = StrokeCap.Round)
    drawLine(ink, p(64f, 86f, u), p(70f, 80f, u), strokeWidth = line.width * 0.8f, cap = StrokeCap.Round)
    // Earlier bounce arcs, dashed by hand: three short strokes each.
    for ((cx, r) in listOf(18f to 10f, 82f to 7f)) {
        for (a in listOf(200f, 245f, 290f)) {
            val t1 = Math.toRadians(a.toDouble()); val t2 = Math.toRadians((a + 22f).toDouble())
            drawLine(
                ink,
                p(cx + r * kotlin.math.cos(t1).toFloat(), 78f + r * kotlin.math.sin(t1).toFloat(), u),
                p(cx + r * kotlin.math.cos(t2).toFloat(), 78f + r * kotlin.math.sin(t2).toFloat(), u),
                strokeWidth = line.width * 0.8f, cap = StrokeCap.Round,
            )
        }
    }
    // The ball, slightly squashed from the landing.
    val c = p(50f, 52f, u)
    drawOval(fill, topLeft = Offset(c.x - 27f * u, c.y - 25f * u), size = Size(54f * u, 50f * u))
    drawOval(ink, topLeft = Offset(c.x - 27f * u, c.y - 25f * u), size = Size(54f * u, 50f * u), style = line)
    // Big eyes looking up at where it fell from.
    for (ex in listOf(41f, 58f)) {
        drawCircle(fill, radius = 6.5f * u, center = p(ex, 44f, u))
        drawCircle(ink, radius = 6.5f * u, center = p(ex, 44f, u), style = Stroke(line.width * 0.8f))
        drawCircle(ink, radius = 2.8f * u, center = p(ex + 1f, 41.5f, u))
    }
    // Grin.
    val grin = Path().apply {
        moveTo(40f * u, 60f * u)
        quadraticTo(50f * u, 70f * u, 61f * u, 59f * u)
    }
    drawPath(grin, ink, style = line)
    // Motion ticks above: "boing".
    drawLine(ink, p(30f, 18f, u), p(34f, 25f, u), strokeWidth = line.width, cap = StrokeCap.Round)
    drawLine(ink, p(50f, 12f, u), p(50f, 21f, u), strokeWidth = line.width, cap = StrokeCap.Round)
    drawLine(ink, p(70f, 18f, u), p(66f, 25f, u), strokeWidth = line.width, cap = StrokeCap.Round)
}

private fun DrawScope.swingingBadge(u: Float, ink: Color, fill: Color, line: Stroke) {
    val pivot = p(50f, 8f, u)
    // Hook.
    drawLine(ink, p(36f, 8f, u), p(64f, 8f, u), strokeWidth = line.width, cap = StrokeCap.Round)
    // Swing arc, behind everything.
    val arc = Path().apply {
        moveTo(18f * u, 80f * u)
        quadraticTo(50f * u, 102f * u, 82f * u, 80f * u)
    }
    drawPath(arc, ink.copy(alpha = 0.55f), style = Stroke(line.width * 0.7f, cap = StrokeCap.Round))
    rotate(degrees = -24f, pivot = pivot) {
        // Lanyard.
        drawLine(ink, pivot, p(50f, 52f, u), strokeWidth = line.width, cap = StrokeCap.Round)
        // Badge card.
        val topLeft = Offset(31f * u, 52f * u)
        val sz = Size(38f * u, 30f * u)
        drawRoundRect(fill, topLeft = topLeft, size = sz, cornerRadius = androidx.compose.ui.geometry.CornerRadius(4f * u))
        drawRoundRect(ink, topLeft = topLeft, size = sz, cornerRadius = androidx.compose.ui.geometry.CornerRadius(4f * u), style = line)
        // Clip slot.
        drawLine(ink, p(45f, 57f, u), p(55f, 57f, u), strokeWidth = line.width * 0.8f, cap = StrokeCap.Round)
        // Face: dizzy-happy eyes and a smile.
        drawCircle(ink, radius = 2.6f * u, center = p(43f, 66f, u))
        drawCircle(ink, radius = 2.6f * u, center = p(57f, 66f, u))
        val smile = Path().apply {
            moveTo(43f * u, 73f * u)
            quadraticTo(50f * u, 79f * u, 57f * u, 73f * u)
        }
        drawPath(smile, ink, style = Stroke(line.width * 0.8f, cap = StrokeCap.Round))
    }
    // Whoosh lines on the trailing side (it is swinging to the right).
    drawLine(ink, p(8f, 52f, u), p(20f, 56f, u), strokeWidth = line.width * 0.8f, cap = StrokeCap.Round)
    drawLine(ink, p(6f, 62f, u), p(19f, 63f, u), strokeWidth = line.width * 0.8f, cap = StrokeCap.Round)
}
