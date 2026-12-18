package com.prayoglens.predict.ui

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.Point2D
import com.prayoglens.predict.sketch.PlotFrame

/**
 * The "Your Intuition vs. Nature" overlay: three curves at once, each with its own color AND
 * stroke pattern — dashed amber prediction, solid cyan measurement with pulsing impact ripples,
 * dotted violet textbook ghost. [rotationDeg] keeps the plot gravity-aligned on a tilted phone.
 */
@Composable
fun ThreeCurveArOverlay(
    type: ExperimentType,
    prediction: List<Point2D>,
    measured: List<Point2D>,
    ideal: List<Point2D>,
    impactXs: List<Float>,
    modifier: Modifier = Modifier,
    rotationDeg: Float = 0f,
) {
    val density = LocalDensity.current
    val marginPx = with(density) { 20.dp.toPx() }
    val strokePx = with(density) { 4.dp.toPx() }
    val gridPx = with(density) { 1.dp.toPx() }
    val rippleMaxPx = with(density) { 26.dp.toPx() }

    val ripple by rememberInfiniteTransition(label = "ripple").animateFloat(
        initialValue = 0f,
        targetValue = 1f,
        animationSpec = infiniteRepeatable(tween(1400, easing = LinearEasing), RepeatMode.Restart),
        label = "rippleProgress",
    )

    val description = buildString {
        append("Three curves. Dashed amber: your prediction")
        if (prediction.isEmpty()) append(" (none given)")
        append(". Solid cyan: what was measured")
        if (type == ExperimentType.BALL_BOUNCE && impactXs.isNotEmpty()) append(", with ${impactXs.size} impacts marked")
        append(". Dotted violet: the textbook ideal.")
    }

    Canvas(modifier = modifier.semantics { contentDescription = description }) {
        rotate(rotationDeg) {
            val f = PlotFrame.inset(size.width, size.height, type, marginPx)
            drawPlotGrid(f, LabColors.Grid, gridPx)
            drawCurve(ideal, f, LabColors.Ideal, CurveStyle.DOTTED, strokePx * 0.9f)
            drawCurve(measured, f, LabColors.Measured, CurveStyle.SOLID, strokePx)
            drawCurve(prediction, f, LabColors.Prediction, CurveStyle.DASHED, strokePx)
            for (x in impactXs) {
                val c = f.toScreen(Point2D(x, 0f))
                for (ring in 0..1) {
                    val t = (ripple + ring * 0.5f) % 1f
                    drawCircle(
                        color = LabColors.Measured.copy(alpha = (1f - t) * 0.9f),
                        radius = rippleMaxPx * t,
                        center = Offset(c.x, c.y),
                        style = Stroke(width = gridPx * 2.5f),
                    )
                }
                drawCircle(LabColors.Measured, radius = strokePx * 1.1f, center = Offset(c.x, c.y))
            }
        }
    }
}

/** Legend whose swatches use the same stroke patterns as the curves. */
@Composable
fun CurveLegend(modifier: Modifier = Modifier) {
    Row(
        // An ink pill, so the three curve colours read the same here as on the dark chart.
        modifier = modifier
            .background(LabColors.Background, androidx.compose.foundation.shape.RoundedCornerShape(50))
            .padding(horizontal = 12.dp, vertical = 8.dp)
            .semantics(mergeDescendants = true) {},
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        LegendItem("Your prediction", CurveStyle.DASHED, LabColors.Prediction)
        LegendItem("Measured", CurveStyle.SOLID, LabColors.Measured)
        LegendItem("Ideal", CurveStyle.DOTTED, LabColors.Ideal)
    }
}

@Composable
private fun LegendItem(label: String, style: CurveStyle, color: androidx.compose.ui.graphics.Color) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(5.dp)) {
        Canvas(Modifier.size(width = 24.dp, height = 14.dp).clearAndSetSemantics {}) {
            val f = PlotFrame(0f, 0f, size.width, size.height, ExperimentType.BALL_BOUNCE)
            drawCurve(listOf(Point2D(0f, 0.5f), Point2D(1f, 0.5f)), f, color, style, 3.dp.toPx())
        }
        Text(label, style = MaterialTheme.typography.bodyMedium, color = color, maxLines = 1, softWrap = false)
    }
}
