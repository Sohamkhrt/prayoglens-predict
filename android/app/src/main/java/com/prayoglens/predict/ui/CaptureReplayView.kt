package com.prayoglens.predict.ui

import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.predict.capture.CaptureSnapshot
import kotlin.math.min

/**
 * Demo Replay view of the recorded run in camera-pixel space: the tracked ball/bob with a fading
 * trail, the floor or pivot, and a ripple at each impact the audio detector has heard.
 */
@Composable
fun CaptureReplayView(type: ExperimentType, snapshot: CaptureSnapshot, modifier: Modifier = Modifier) {
    val density = LocalDensity.current
    val stroke = with(density) { 2.dp.toPx() }
    val rippleMax = with(density) { 34.dp.toPx() }
    val heard = snapshot.impacts.size
    val description = when (type) {
        ExperimentType.BALL_BOUNCE -> "Replay of the ball drop. $heard ${if (heard == 1) "bounce" else "bounces"} heard so far."
        ExperimentType.DAMPED_PENDULUM -> "Replay of the pendulum swinging."
    }

    Canvas(
        modifier = modifier.semantics {
            contentDescription = description
            liveRegion = LiveRegionMode.Polite
        },
    ) {
        if (snapshot.imageWidthPx <= 0 || snapshot.imageHeightPx <= 0) return@Canvas
        val scale = min(size.width / snapshot.imageWidthPx, size.height / snapshot.imageHeightPx)
        val ox = (size.width - snapshot.imageWidthPx * scale) / 2f
        val oy = (size.height - snapshot.imageHeightPx * scale) / 2f
        fun map(x: Double, y: Double) = Offset(ox + (x * scale).toFloat(), oy + (y * scale).toFloat())

        snapshot.floorYPx?.let { fy ->
            drawLine(LabColors.Grid, map(0.0, fy), map(snapshot.imageWidthPx.toDouble(), fy), strokeWidth = stroke * 2)
        }
        val pivot = snapshot.pivotPx?.let { map(it.x.toDouble(), it.y.toDouble()) }
        pivot?.let { drawCircle(LabColors.TextMuted, radius = stroke * 3, center = it) }

        val tracked = snapshot.samples.filter { it.xPx != null && it.yPx != null }
        val trail = tracked.takeLast(45)
        trail.forEachIndexed { i, s ->
            val alpha = (i + 1f) / trail.size * 0.6f
            drawCircle(LabColors.Measured.copy(alpha = alpha), radius = stroke * 1.5f, center = map(s.xPx!!, s.yPx!!))
        }
        tracked.lastOrNull()?.let { s ->
            val c = map(s.xPx!!, s.yPx!!)
            if (pivot != null) drawLine(LabColors.TextMuted, pivot, c, strokeWidth = stroke)
            drawCircle(LabColors.Text, radius = stroke * 6, center = c)
            drawCircle(LabColors.Measured, radius = stroke * 6, center = c, style = Stroke(stroke))
        }

        // Impact ripples on the floor, fading over 0.5 s after each detected impact.
        val floor = snapshot.floorYPx
        if (floor != null) {
            for (impact in snapshot.impacts) {
                val age = snapshot.elapsedSec - impact.timestampSec
                if (age < 0 || age > 0.5) continue
                val near = tracked.minByOrNull { kotlin.math.abs(it.tSec - impact.timestampSec) } ?: continue
                val t = (age / 0.5).toFloat()
                drawCircle(
                    LabColors.Measured.copy(alpha = 1f - t),
                    radius = rippleMax * t,
                    center = map(near.xPx!!, floor),
                    style = Stroke(stroke * 1.5f),
                )
            }
        }
    }
}
