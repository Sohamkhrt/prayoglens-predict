package com.prayoglens.predict.ui

import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.Point2D
import com.prayoglens.predict.sketch.PlotFrame

/** Stroke patterns that keep the three curves distinguishable without color. */
enum class CurveStyle { DASHED, SOLID, DOTTED }

internal fun DrawScope.drawCurve(
    points: List<Point2D>,
    frame: PlotFrame,
    color: Color,
    style: CurveStyle,
    widthPx: Float,
) {
    if (points.size < 2) return
    val path = Path()
    points.forEachIndexed { i, p ->
        val s = frame.toScreen(p)
        if (i == 0) path.moveTo(s.x, s.y) else path.lineTo(s.x, s.y)
    }
    val effect = when (style) {
        CurveStyle.DASHED -> PathEffect.dashPathEffect(floatArrayOf(widthPx * 4f, widthPx * 2.5f))
        CurveStyle.SOLID -> null
        CurveStyle.DOTTED -> PathEffect.dashPathEffect(floatArrayOf(0.1f, widthPx * 2.2f))
    }
    drawPath(path, color, style = Stroke(width = widthPx, cap = StrokeCap.Round, pathEffect = effect))
}

/** Faint axes: floor line (bounce) or rest line (pendulum), plus a frame. */
internal fun DrawScope.drawPlotGrid(frame: PlotFrame, color: Color, widthPx: Float) {
    val baseY = if (frame.type == ExperimentType.DAMPED_PENDULUM) frame.top + frame.height / 2f else frame.bottom
    drawLine(color, Offset(frame.left, baseY), Offset(frame.right, baseY), strokeWidth = widthPx * 1.5f)
    for (k in 1..3) {
        val y = frame.top + frame.height * k / 4f
        if (y != baseY) {
            drawLine(color.copy(alpha = 0.45f), Offset(frame.left, y), Offset(frame.right, y), strokeWidth = widthPx)
        }
    }
    drawLine(color, Offset(frame.left, frame.top), Offset(frame.left, frame.bottom), strokeWidth = widthPx)
}
