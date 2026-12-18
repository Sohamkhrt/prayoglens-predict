package com.prayoglens.predict.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.Point2D
import com.prayoglens.contracts.SketchPrediction
import com.prayoglens.predict.sketch.PlotFrame
import com.prayoglens.predict.sketch.SketchMath
import kotlin.math.roundToInt

enum class PredictMode { DRAW_CURVE, TAP_PEAKS }

private const val MAX_PEAKS = 6

/**
 * Transparent canvas laid over the live camera feed where the student draws a dashed amber
 * prediction (height vs. time) or taps peak-height markers for each bounce/swing. Finger input is
 * Catmull-Rom smoothed and stored as a normalized [SketchPrediction] via [onSketch].
 */
@Composable
fun PredictCanvasOverlay(
    type: ExperimentType,
    mode: PredictMode,
    sketch: SketchPrediction?,
    onSketch: (SketchPrediction?) -> Unit,
    modifier: Modifier = Modifier,
) {
    val density = LocalDensity.current
    val marginPx = with(density) { 20.dp.toPx() }
    val strokePx = with(density) { 4.dp.toPx() }
    val gridPx = with(density) { 1.dp.toPx() }
    val markerPx = with(density) { 11.dp.toPx() }

    val live = remember { mutableStateListOf<Offset>() }
    var frame by remember { mutableStateOf<PlotFrame?>(null) }

    val description = describePrediction(type, mode, sketch)

    Canvas(
        modifier = modifier
            .semantics { contentDescription = description }
            .pointerInput(type, mode) {
                if (mode == PredictMode.DRAW_CURVE) {
                    detectDragGestures(
                        onDragStart = { live.clear(); live += it },
                        onDrag = { change, _ -> live += change.position },
                        onDragEnd = {
                            val f = frame
                            if (f != null) {
                                onSketch(SketchMath.fromStroke(live.map { f.toNormalized(it.x, it.y) }, type))
                            }
                            live.clear()
                        },
                        onDragCancel = { live.clear() },
                    )
                }
            }
            .pointerInput(type, mode, sketch) {
                if (mode == PredictMode.TAP_PEAKS) {
                    detectTapGestures { pos ->
                        val f = frame ?: return@detectTapGestures
                        val existing = sketch?.takeIf { it.normalizedPoints.isEmpty() }?.predictedPeaks.orEmpty()
                        if (existing.size >= MAX_PEAKS) return@detectTapGestures
                        // Each tap adds the next bounce/swing; only its height matters.
                        val height = f.toNormalized(pos.x, pos.y).y
                        val taps = (existing + height).mapIndexed { i, y -> Point2D(i.toFloat(), y) }
                        onSketch(SketchMath.fromPeakTaps(taps, type))
                    }
                }
            },
    ) {
        val f = PlotFrame.inset(size.width, size.height, type, marginPx)
        frame = f
        drawPlotGrid(f, LabColors.Grid, gridPx)

        // Release point: every prediction starts at full height / full angle.
        val start = f.toScreen(Point2D(0f, 1f))
        drawCircle(LabColors.Prediction, radius = markerPx * 0.6f, center = Offset(start.x, start.y))

        val curve = SketchMath.displayCurve(sketch)
        drawCurve(curve, f, LabColors.Prediction, CurveStyle.DASHED, strokePx)

        if (sketch != null && sketch.normalizedPoints.isEmpty()) {
            val n = sketch.predictedPeaks.size
            sketch.predictedPeaks.forEachIndexed { i, peak ->
                val p = f.toScreen(Point2D((i + 1f) / (n + 1), peak))
                val diamond = Path().apply {
                    moveTo(p.x, p.y - markerPx); lineTo(p.x + markerPx, p.y)
                    lineTo(p.x, p.y + markerPx); lineTo(p.x - markerPx, p.y); close()
                }
                drawPath(diamond, LabColors.Prediction)
                drawPath(diamond, LabColors.Background, style = Stroke(width = gridPx * 2))
            }
        }

        if (live.size >= 2) {
            val path = Path()
            live.forEachIndexed { i, o -> if (i == 0) path.moveTo(o.x, o.y) else path.lineTo(o.x, o.y) }
            drawPath(path, LabColors.Prediction.copy(alpha = 0.75f), style = Stroke(width = strokePx))
        }
    }
}

private fun describePrediction(type: ExperimentType, mode: PredictMode, sketch: SketchPrediction?): String {
    val what = if (type == ExperimentType.BALL_BOUNCE) "bounce height" else "swing size"
    val how = when (mode) {
        PredictMode.DRAW_CURVE -> "Drag a finger left to right to draw how the $what changes over time."
        PredictMode.TAP_PEAKS -> "Tap once for each bounce or swing, higher for a bigger one."
    }
    val now = when {
        sketch == null -> "No prediction yet."
        sketch.normalizedPoints.isNotEmpty() -> "Prediction curve drawn."
        else -> "Predicted peaks: " + sketch.predictedPeaks.joinToString { "${(it * 100).roundToInt()} percent" } + "."
    }
    return "Prediction canvas. $how $now"
}
