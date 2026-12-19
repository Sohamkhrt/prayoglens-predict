package com.prayoglens.predict.ui.anim

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.prayoglens.ncert.AnimationSceneSpec
import com.prayoglens.ncert.ShapeKind
import com.prayoglens.ncert.VectorKind
import com.prayoglens.predict.metrics.FramePacingMeter
import com.prayoglens.predict.ui.LabColors
import com.prayoglens.predict.ui.clipCard
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min

/** Speaks captions for the player. The app wraps `OfflineVoiceController`; tests use a fake. */
interface CaptionNarrator {
    val speaking: Boolean
    fun speak(text: String)
    fun stop()
}

/**
 * Draws an [AnimationSceneSpec] on one Compose `Canvas`, paced by `withFrameNanos`.
 *
 * Why it is cheap: the clock lives in [AnimationPlayerState] and is read only inside the draw
 * scope, so a frame invalidates the draw phase and never recomposes the screen. Trail geometry is
 * built once per scene, the only per-frame allocations are two reused [Path]s and the interpolated
 * keyframe, and nothing runs while paused. Frame pacing is measured with [FramePacingMeter] and
 * reported through [onPacing], so the HUD shows the real late-frame rate.
 */
@Composable
fun QuestionAnimationPlayer(
    scene: AnimationSceneSpec,
    modifier: Modifier = Modifier,
    narrator: CaptionNarrator? = null,
    autoplay: Boolean = true,
    onPacing: (FramePacingMeter) -> Unit = {},
) {
    val state = remember(scene) { AnimationPlayerState(scene, autoplay) }
    val view = LocalView.current
    // The display's real refresh rate (60/90/120 Hz): a late frame is judged against it.
    val refresh = view.display?.refreshRate ?: 60f
    val meter = remember(scene, refresh) { FramePacingMeter(refresh.toDouble()) }
    val currentNarrator by rememberUpdatedState(narrator)
    val reportPacing by rememberUpdatedState(onPacing)
    var voiceOn by remember(scene) { androidx.compose.runtime.mutableStateOf(narrator != null) }

    LaunchedEffect(state, state.playing) {
        if (!state.playing) { meter.reset(); reportPacing(meter); return@LaunchedEffect }
        val narr = currentNarrator
        if (voiceOn && narr != null) state.caption?.let { narr.speak(it.text) }
        while (state.playing) {
            androidx.compose.runtime.withFrameNanos { now ->
                meter.onFrame(now)
                val changed = state.advance(now, narrationBusy = voiceOn && (currentNarrator?.speaking == true))
                if (changed && voiceOn) state.caption?.let { currentNarrator?.speak(it.text) }
            }
        }
        meter.reset(); reportPacing(meter)
    }
    LaunchedEffect(voiceOn) { if (!voiceOn) currentNarrator?.stop() }

    val geometry = remember(scene) { PlayerGeometry(scene) }
    val measurer = rememberTextMeasurer()
    val percent by remember(state) { derivedStateOf { (state.progress * 100).toInt() } }
    val captionText = state.caption?.text.orEmpty()

    Column(modifier.fillMaxWidth().clipCard(highlight = true).padding(12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Canvas(
            Modifier.fillMaxWidth().aspectRatio(16f / 10f).semantics {
                contentDescription = "Animation of the solved question: ${scene.diagram.name.lowercase().replace('_', ' ')}. " +
                    "Step captions below describe each stage."
            },
        ) {
            drawScene(scene, geometry, state.positionMs, measurer)
        }
        Text(
            captionText,
            style = MaterialTheme.typography.bodyLarge,
            color = LabColors.Ink,
            modifier = Modifier.fillMaxWidth().heightIn(min = 52.dp).semantics { liveRegion = LiveRegionMode.Polite },
        )
        Slider(
            value = percent / 100f,
            onValueChange = { state.seekToFraction(it) },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics {
                contentDescription = "Scrub the animation"
                stateDescription = "$percent percent"
            },
            colors = SliderDefaults.colors(thumbColor = LabColors.Ink, activeTrackColor = LabColors.Ink),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                onClick = { state.toggle() },
                modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 96.dp).semantics { contentDescription = if (state.playing) "Pause animation" else "Play animation" },
            ) { Text(if (state.playing) "Pause" else if (state.finished) "Replay" else "Play") }
            OutlinedButton(
                onClick = { state.toggleSpeed() },
                modifier = Modifier.heightIn(min = 48.dp).widthIn(min = 72.dp).semantics { contentDescription = "Playback speed, currently ${if (state.speed < 1f) "half" else "normal"}. Tap to change." },
            ) { Text(if (state.speed < 1f) "0.5×" else "1×") }
            if (narrator != null) {
                OutlinedButton(
                    onClick = { voiceOn = !voiceOn },
                    modifier = Modifier.heightIn(min = 48.dp).semantics { contentDescription = if (voiceOn) "Turn narration off" else "Turn narration on" },
                ) { Text(if (voiceOn) "Voice on" else "Voice off") }
            }
        }
    }
}

/** Per-scene data computed once: the camera fit is per size, but trails are fixed. */
internal class PlayerGeometry(scene: AnimationSceneSpec) {
    /** For each body id, its keyframe positions in world units, flat (x0,y0,x1,y1,…). */
    val trails: Map<String, FloatArray> = scene.bodies.filter { it.trail }.associate { b ->
        b.id to FloatArray(scene.keyframes.size * 2).also { arr ->
            scene.keyframes.forEachIndexed { i, k ->
                val s = k.bodies.firstOrNull { it.id == b.id }
                arr[i * 2] = (s?.x ?: 0.0).toFloat(); arr[i * 2 + 1] = (s?.y ?: 0.0).toFloat()
            }
        }
    }
    val times: LongArray = LongArray(scene.keyframes.size) { scene.keyframes[it].tMs }
    val trailPath = Path()
    val arrowPath = Path()

    /** Number of keyframes whose time is at or before [t]. */
    fun countUntil(t: Long): Int {
        var lo = 0; var hi = times.size
        while (lo < hi) { val mid = (lo + hi) ushr 1; if (times[mid] <= t) lo = mid + 1 else hi = mid }
        return lo
    }
}

private val VelocityColor = Color(0xFF1B6EF3)
private val AccelColor = Color(0xFFD7263D)
private val ForceColor = Color(0xFFE07A00)
private val DisplacementColor = Color(0xFF1E9E4A)
private val RayColor = Color(0xFF7A3FD1)

private fun kindColor(k: VectorKind) = when (k) {
    VectorKind.VELOCITY -> VelocityColor
    VectorKind.ACCELERATION -> AccelColor
    VectorKind.FORCE -> ForceColor
    VectorKind.DISPLACEMENT, VectorKind.COMPONENT -> DisplacementColor
    VectorKind.RAY -> RayColor
}

private fun DrawScope.drawScene(scene: AnimationSceneSpec, g: PlayerGeometry, tMs: Long, measurer: TextMeasurer) {
    val b = scene.cameraBounds
    val scale = min(size.width / b.width.toFloat(), size.height / b.height.toFloat())
    val offX = (size.width - b.width.toFloat() * scale) / 2f
    val offY = (size.height - b.height.toFloat() * scale) / 2f
    fun px(x: Double) = offX + (x - b.minX).toFloat() * scale
    fun py(y: Double) = size.height - offY - (y - b.minY).toFloat() * scale
    val ink = LabColors.Ink
    val stroke = max(2f, size.minDimension * 0.006f)
    val label = TextStyle(color = ink, fontSize = 12.sp)

    // static scenery
    scene.shapes.filter { tMs >= it.appearAtMs }.forEach { s ->
        when (s.kind) {
            ShapeKind.LINE -> drawLine(ink.copy(alpha = 0.65f), Offset(px(s.x), py(s.y)), Offset(px(s.x2), py(s.y2)), strokeWidth = stroke)
            ShapeKind.CIRCLE -> drawCircle(ink.copy(alpha = 0.35f), radius = s.r.toFloat() * scale, center = Offset(px(s.x), py(s.y)), style = Stroke(stroke))
            ShapeKind.POINT -> drawCircle(ink, radius = stroke * 1.6f, center = Offset(px(s.x), py(s.y)))
        }
        if (s.label.isNotEmpty() && s.kind == ShapeKind.POINT) {
            drawText(measurer, s.label, Offset(px(s.x) + 6f, py(s.y) + 4f), style = label)
        }
    }

    val frame = scene.frameAt(tMs)

    // trails: keyframes already passed, then the interpolated head
    val n = g.countUntil(tMs)
    scene.bodies.filter { it.trail }.forEach { body ->
        val pts = g.trails[body.id] ?: return@forEach
        val path = g.trailPath
        path.reset()
        if (n > 0) {
            path.moveTo(px(pts[0].toDouble()), py(pts[1].toDouble()))
            for (i in 1 until n) path.lineTo(px(pts[i * 2].toDouble()), py(pts[i * 2 + 1].toDouble()))
            frame.bodies.firstOrNull { it.id == body.id }?.let { path.lineTo(px(it.x), py(it.y)) }
            drawPath(path, LabColors.Tomato, style = Stroke(stroke * 1.4f, cap = StrokeCap.Round))
        }
    }

    // links (pendulum string)
    scene.links.forEach { (a, c) ->
        val pa = frame.bodies.firstOrNull { it.id == a } ?: return@forEach
        val pc = frame.bodies.firstOrNull { it.id == c } ?: return@forEach
        drawLine(ink, Offset(px(pa.x), py(pa.y)), Offset(px(pc.x), py(pc.y)), strokeWidth = stroke * 1.2f)
    }

    // vectors
    frame.vectors.forEach { v ->
        val len = hypot(v.dx, v.dy)
        if (len < 1e-9) return@forEach
        arrow(Offset(px(v.ox), py(v.oy)), Offset(px(v.ox + v.dx), py(v.oy + v.dy)), kindColor(v.kind), stroke * 1.5f, g.arrowPath)
        drawText(measurer, v.label, Offset(px(v.ox + v.dx) + 4f, py(v.oy + v.dy) - 14f), style = label.copy(color = kindColor(v.kind)))
    }

    // bodies
    scene.bodies.forEach { body ->
        if (tMs < body.appearAtMs) return@forEach
        val p = frame.bodies.firstOrNull { it.id == body.id } ?: return@forEach
        val rad = max(body.radius.toFloat() * scale, stroke * 2.5f)
        drawCircle(LabColors.Yellow, rad, Offset(px(p.x), py(p.y)))
        drawCircle(ink, rad, Offset(px(p.x), py(p.y)), style = Stroke(stroke))
    }

    // labels carrying solved numbers
    scene.labels.filter { tMs >= it.fromMs && tMs <= it.toMs }.forEach { l ->
        drawText(measurer, l.text, Offset(px(l.x) + 8f, py(l.y) - 22f), style = label.copy(fontSize = 13.sp))
    }
}

private fun DrawScope.arrow(from: Offset, to: Offset, color: Color, width: Float, scratch: Path) {
    drawLine(color, from, to, strokeWidth = width, cap = StrokeCap.Round)
    val dx = to.x - from.x; val dy = to.y - from.y
    val len = hypot(dx, dy)
    if (len < 4f) return
    val ux = dx / len; val uy = dy / len
    val head = min(len * 0.35f, width * 6f)
    scratch.reset()
    scratch.moveTo(to.x, to.y)
    scratch.lineTo(to.x - ux * head - uy * head * 0.5f, to.y - uy * head + ux * head * 0.5f)
    scratch.lineTo(to.x - ux * head + uy * head * 0.5f, to.y - uy * head - ux * head * 0.5f)
    scratch.close()
    drawPath(scratch, color)
}
