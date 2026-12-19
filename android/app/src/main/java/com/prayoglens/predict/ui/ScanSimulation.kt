package com.prayoglens.predict.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.textbook.Fmt
import com.prayoglens.textbook.TextbookSolution
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.sin

/**
 * Animated, labelled diagram of a scanned problem. The motion comes straight from the solution's
 * kinematics (the same numbers as the answer), so the picture can never disagree with the maths.
 *
 * Bounce: the ball's path across time, each apex labelled h₀, h₁, h₂ … with its height, the impact
 * speed at the first impact, and a dotted no-loss line at the drop height.
 * Pendulum: pivot, string (L), release angle (θ₀), rise height (h) and mass, with the bob swinging.
 */
@Composable
fun ScanSimulation(solution: TextbookSolution, modifier: Modifier = Modifier, autoplay: Boolean = true) {
    var playing by remember(solution) { mutableStateOf(autoplay) }
    var t by remember(solution) { mutableDoubleStateOf(0.0) }
    val window = solution.windowSec
    LaunchedEffect(solution, playing) {
        if (!playing) return@LaunchedEffect
        var last = withFrameNanos { it }
        while (true) {
            val now = withFrameNanos { it }
            t = (t + (now - last) / 1e9) % (window + 0.8)
            last = now
        }
    }
    val measurer = rememberTextMeasurer()
    val description = diagramDescription(solution)
    Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(280.dp)
                .clipPanel()
                .semantics { contentDescription = description },
        ) {
            val shown = t.coerceAtMost(window)
            when (solution.experiment) {
                ExperimentType.BALL_BOUNCE -> drawBounce(solution, shown, measurer)
                ExperimentType.DAMPED_PENDULUM -> drawPendulum(solution, shown, measurer)
            }
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(
                onClick = { playing = !playing },
                modifier = Modifier.heightIn(min = 48.dp).semantics { stateDescription = if (playing) "Playing" else "Paused" },
            ) { Text(if (playing) "Pause" else "Play") }
            OutlinedButton(onClick = { t = 0.0; playing = true }, modifier = Modifier.heightIn(min = 48.dp)) { Text("Replay") }
            Text(
                "t = ${Fmt.num(t.coerceAtMost(window))} s",
                style = LabType.telemetry.copy(color = LabColors.Ink),
                modifier = Modifier.padding(top = 12.dp).clearAndSetSemantics {},
            )
        }
    }
}

/** What a screen reader says about the diagram (every number is one the answer shows). */
internal fun diagramDescription(s: TextbookSolution): String = when (s.experiment) {
    ExperimentType.BALL_BOUNCE -> {
        val hs = s.apexHeights.take(4).mapIndexed { i, h -> "h$i ${Fmt.withUnit(h, "m")}" }.joinToString(", ")
        "Animated diagram of the bounce: the ball is dropped and each bounce peaks lower: $hs."
    }
    ExperimentType.DAMPED_PENDULUM -> {
        val p = s.pendulum!!
        "Animated diagram of the pendulum: string length ${Fmt.withUnit(p.lengthM, "m")}, released from ${Fmt.withUnit(p.theta0Deg, "°")}" +
            if (p.gamma > 0) ", swing shrinking with damping." else "."
    }
}

private val LabelStyle = TextStyle(color = LabColors.Text, fontSize = 13.sp, fontWeight = FontWeight.Bold)
private val MutedStyle = TextStyle(color = LabColors.TextMuted, fontSize = 12.sp)

private fun DrawScope.label(m: TextMeasurer, text: String, at: Offset, style: TextStyle = LabelStyle, centered: Boolean = false) {
    val layout = m.measure(text, style)
    val x = if (centered) at.x - layout.size.width / 2f else at.x
    val clampedX = x.coerceIn(4f, max(4f, size.width - layout.size.width - 4f))
    val clampedY = at.y.coerceIn(2f, max(2f, size.height - layout.size.height - 2f))
    drawText(layout, topLeft = Offset(clampedX, clampedY))
}

private fun DrawScope.drawBounce(s: TextbookSolution, t: Double, m: TextMeasurer) {
    val k = s.bounce ?: return
    val padL = 16.dp.toPx(); val padR = 16.dp.toPx(); val padT = 34.dp.toPx(); val padB = 26.dp.toPx()
    val w = size.width - padL - padR
    val h = size.height - padT - padB
    val floorY = padT + h
    fun x(time: Double) = padL + (time / s.windowSec).toFloat() * w
    fun y(height: Double) = floorY - (height / k.h0).toFloat() * h
    val ballR = 7.dp.toPx()

    // Floor and the no-loss line at the drop height.
    drawLine(LabColors.Text, Offset(padL - 8f, floorY + ballR), Offset(size.width - padR + 8f, floorY + ballR), strokeWidth = 3.dp.toPx())
    drawLine(
        LabColors.Ideal, Offset(padL, y(k.h0)), Offset(size.width - padR, y(k.h0)),
        strokeWidth = 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(4f, 10f)), cap = StrokeCap.Round,
    )
    label(m, "no energy lost", Offset(size.width - padR - 4f, y(k.h0) - 18.dp.toPx()), MutedStyle.copy(color = LabColors.Ideal))

    // The whole path, faint; the travelled part, bright.
    val n = 300
    val full = Path(); val done = Path()
    for (i in 0..n) {
        val time = s.windowSec * i / n
        val p = Offset(x(time), y(k.heightAt(time)))
        if (i == 0) full.moveTo(p.x, p.y) else full.lineTo(p.x, p.y)
        if (time <= t) { if (i == 0) done.moveTo(p.x, p.y) else done.lineTo(p.x, p.y) }
    }
    drawPath(full, LabColors.Measured.copy(alpha = 0.25f), style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))))
    drawPath(done, LabColors.Measured, style = Stroke(3.dp.toPx(), cap = StrokeCap.Round))

    // Apex labels with height arrows: h₀ at the release, then the top of each bounce.
    val impacts = k.impactTimes
    val apexTimes = listOf(0.0) + impacts.zipWithNext().map { (a, b) -> (a + b) / 2 }
    s.apexHeights.forEachIndexed { i, hn ->
        if (i >= apexTimes.size || i > 4) return@forEachIndexed
        val ax = x(apexTimes[i]) + if (i == 0) 6.dp.toPx() else 0f
        if (ax > size.width - padR) return@forEachIndexed
        drawLine(LabColors.Prediction, Offset(ax, floorY + ballR), Offset(ax, y(hn)), strokeWidth = 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
        label(m, "h$i = ${Fmt.withUnit(hn, "m")}", Offset(ax + 4f, y(hn) - 20.dp.toPx()), LabelStyle.copy(color = LabColors.Prediction))
    }
    // Impact speed at the first impact.
    val v0 = s.answers.firstOrNull { it.key == "impactSpeed" } ?: s.extras.firstOrNull { it.key == "impactSpeed" }
    if (v0 != null && impacts.isNotEmpty()) {
        val ix = x(impacts.first())
        drawLine(LabColors.Tomato, Offset(ix - 14.dp.toPx(), floorY - 46.dp.toPx()), Offset(ix - 14.dp.toPx(), floorY - 10.dp.toPx()), strokeWidth = 3.dp.toPx(), cap = StrokeCap.Round)
        val head = Path().apply {
            moveTo(ix - 14.dp.toPx(), floorY - 4.dp.toPx())
            lineTo(ix - 20.dp.toPx(), floorY - 14.dp.toPx())
            lineTo(ix - 8.dp.toPx(), floorY - 14.dp.toPx())
            close()
        }
        drawPath(head, LabColors.Tomato)
        label(m, "v = ${v0.display}", Offset(ix - 12.dp.toPx(), floorY - 70.dp.toPx()), LabelStyle.copy(color = LabColors.Tomato), centered = true)
    }
    // Impact ticks.
    s.impactXs.forEach { fx -> drawCircle(LabColors.Measured.copy(alpha = 0.7f), 3.dp.toPx(), Offset(padL + fx * w, floorY + ballR)) }

    // The ball itself.
    val bx = x(t); val by = y(k.heightAt(t))
    drawCircle(LabColors.Orange, ballR, Offset(bx, by))
    drawCircle(LabColors.Ink, ballR, Offset(bx, by), style = Stroke(2.dp.toPx()))
}

private fun DrawScope.drawPendulum(s: TextbookSolution, t: Double, m: TextMeasurer) {
    val p = s.pendulum ?: return
    val pivot = Offset(size.width / 2f, 26.dp.toPx())
    val maxRad = Math.toRadians(p.theta0Deg.coerceAtMost(90.0))
    // Fit the string so the widest swing stays inside the panel.
    val byHeight = (size.height - pivot.y - 44.dp.toPx())
    val byWidth = (size.width / 2f - 30.dp.toPx()) / sin(maxRad).toFloat().coerceAtLeast(0.2f)
    val r = minOf(byHeight, byWidth)
    fun bob(theta: Double) = Offset(pivot.x + r * sin(theta).toFloat(), pivot.y + r * cos(theta).toFloat())
    val th0 = Math.toRadians(p.theta0Deg)

    // Ceiling, vertical reference and the arc of the swing.
    drawLine(LabColors.Text, Offset(pivot.x - 60.dp.toPx(), pivot.y), Offset(pivot.x + 60.dp.toPx(), pivot.y), strokeWidth = 4.dp.toPx())
    drawLine(LabColors.TextMuted, pivot, Offset(pivot.x, pivot.y + r + 14.dp.toPx()), strokeWidth = 1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(8f, 8f)))
    val sweep = Math.toDegrees(th0).toFloat()
    drawArc(
        LabColors.Measured.copy(alpha = 0.35f), startAngle = 90f - sweep, sweepAngle = 2 * sweep, useCenter = false,
        topLeft = Offset(pivot.x - r, pivot.y - r), size = Size(2 * r, 2 * r), style = Stroke(2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f))),
    )

    // Release position (ghost) with θ₀, L and the rise height h.
    val start = bob(th0)
    drawLine(LabColors.Prediction.copy(alpha = 0.7f), pivot, start, strokeWidth = 2.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 6f)))
    drawCircle(LabColors.Prediction.copy(alpha = 0.35f), 11.dp.toPx(), start)
    val arcR = 46.dp.toPx()
    drawArc(LabColors.Prediction, 90f - sweep, sweep, false, Offset(pivot.x - arcR, pivot.y - arcR), Size(2 * arcR, 2 * arcR), style = Stroke(2.dp.toPx()))
    label(m, "θ₀ = ${Fmt.withUnit(p.theta0Deg, "°")}", Offset(pivot.x + 10.dp.toPx(), pivot.y + arcR + 2.dp.toPx()), LabelStyle.copy(color = LabColors.Prediction))
    val mid = Offset((pivot.x + start.x) / 2f, (pivot.y + start.y) / 2f)
    label(m, "L = ${Fmt.withUnit(p.lengthM, "m")}", Offset(mid.x + 10.dp.toPx(), mid.y - 8.dp.toPx()))
    val bottom = bob(0.0)
    if (p.theta0Deg >= 5.0) {
        // Rise height h, drawn on the left of the vertical so it never collides with the bob or its labels.
        val hx = pivot.x - 22.dp.toPx()
        drawLine(LabColors.Tomato, Offset(hx, start.y), Offset(hx, bottom.y), strokeWidth = 2.dp.toPx())
        drawLine(LabColors.Tomato, Offset(hx - 8.dp.toPx(), start.y), Offset(start.x, start.y), strokeWidth = 1.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(5f, 6f)))
        drawLine(LabColors.Tomato, Offset(hx - 8.dp.toPx(), bottom.y), Offset(hx + 8.dp.toPx(), bottom.y), strokeWidth = 1.5.dp.toPx())
        val rise = s.answers.firstOrNull { it.key == "riseHeight" } ?: s.extras.firstOrNull { it.key == "riseHeight" }
        rise?.let {
            val w = m.measure("h = ${it.display}", LabelStyle).size.width
            label(m, "h = ${it.display}", Offset(hx - w - 8.dp.toPx(), (start.y + bottom.y) / 2f - 8.dp.toPx()), LabelStyle.copy(color = LabColors.Tomato))
        }
    }

    // The swinging bob.
    val now = bob(p.angleAt(t))
    drawLine(LabColors.Text, pivot, now, strokeWidth = 2.5.dp.toPx())
    drawCircle(LabColors.Teal, 13.dp.toPx(), now)
    drawCircle(LabColors.Ink, 13.dp.toPx(), now, style = Stroke(2.dp.toPx()))
    drawCircle(LabColors.Text, 4.dp.toPx(), pivot)
    val mass = s.givens.firstOrNull { it.key == "given_MASS" }
    mass?.let { label(m, "m = ${it.display}", Offset(now.x - 16.dp.toPx(), now.y + 16.dp.toPx()), MutedStyle.copy(color = LabColors.Text)) }

    val period = s.extras.firstOrNull { it.key == "periodLargeAngleSec" } ?: s.answers.firstOrNull { it.key == "periodLargeAngleSec" }
        ?: s.answers.firstOrNull { it.key == "periodIdealSec" } ?: s.extras.firstOrNull { it.key == "periodIdealSec" }
    period?.let { label(m, "T = ${it.display}", Offset(12.dp.toPx(), size.height - 24.dp.toPx()), MutedStyle.copy(color = Color(0xFFFFF4E2))) }
}

/**
 * Graph of the problem over time: solid cyan is this problem's motion, dotted violet the textbook
 * ideal (a bounce that loses nothing, or a small swing without air drag). Same strokes as the lab.
 */
@Composable
fun ScanGraph(solution: TextbookSolution, modifier: Modifier = Modifier) {
    val bounce = solution.experiment == ExperimentType.BALL_BOUNCE
    val idealName = if (bounce) "a bounce that loses no energy" else "a small swing with no air drag"
    val description = "Graph of ${if (bounce) "height" else "angle"} against time over ${Fmt.withUnit(solution.windowSec, "s")}. " +
        "Solid cyan: this problem. Dotted violet: $idealName."
    Column(modifier, verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Canvas(
            Modifier
                .fillMaxWidth()
                .height(190.dp)
                .clipPanel()
                .semantics { contentDescription = description },
        ) {
            val f = com.prayoglens.predict.sketch.PlotFrame.inset(size.width, size.height, solution.experiment, 18.dp.toPx())
            drawPlotGrid(f, LabColors.Grid, 1.dp.toPx())
            drawCurve(solution.idealCurve, f, LabColors.Ideal, CurveStyle.DOTTED, 3.5.dp.toPx())
            drawCurve(solution.curve, f, LabColors.Measured, CurveStyle.SOLID, 4.dp.toPx())
            for (x in solution.impactXs) {
                val c = f.toScreen(com.prayoglens.contracts.Point2D(x, 0f))
                drawCircle(LabColors.Measured, 4.dp.toPx(), Offset(c.x, c.y))
            }
        }
        Text(
            "Solid: this problem.  Dotted: $idealName.  Time runs left to right over ${Fmt.withUnit(solution.windowSec, "s")}.",
            style = MaterialTheme.typography.bodyMedium,
            color = LabColors.InkMuted,
        )
    }
}
