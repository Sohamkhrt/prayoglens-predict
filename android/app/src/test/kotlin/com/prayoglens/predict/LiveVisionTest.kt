package com.prayoglens.predict

import com.prayoglens.predict.sensors.HorizonMath
import com.prayoglens.predict.vision.FrameGeometry
import com.prayoglens.predict.vision.LiveVision
import com.prayoglens.predict.vision.TrackerFactory
import com.prayoglens.vision.ActiveDelegate
import com.prayoglens.vision.HybridObjectTracker
import com.prayoglens.vision.TargetKind
import com.prayoglens.vision.YuvFrame
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.roundToInt

/** Anti-aliased synthetic camera frames (4×4 supersampling), BT.601 full-range I420. */
private object Frames {
    data class Rgb(val r: Double, val g: Double, val b: Double)
    val GREY = Rgb(70.0, 74.0, 80.0)
    val ORANGE = Rgb(255.0, 140.0, 0.0)
    val WHITE = Rgb(245.0, 245.0, 242.0)

    fun render(w: Int, h: Int, color: Rgb, inside: (Double, Double) -> Boolean): YuvFrame {
        val r = DoubleArray(w * h) { GREY.r }; val g = DoubleArray(w * h) { GREY.g }; val b = DoubleArray(w * h) { GREY.b }
        for (py in 0 until h) for (px in 0 until w) {
            var hits = 0
            for (sy in 0 until 4) for (sx in 0 until 4) if (inside(px + (sx + 0.5) / 4, py + (sy + 0.5) / 4)) hits++
            if (hits == 0) continue
            val a = hits / 16.0; val i = py * w + px
            r[i] = r[i] * (1 - a) + color.r * a; g[i] = g[i] * (1 - a) + color.g * a; b[i] = b[i] * (1 - a) + color.b * a
        }
        val cw = (w + 1) / 2; val ch = (h + 1) / 2
        val f = YuvFrame(w, h, ByteArray(w * h), ByteArray(cw * ch), ByteArray(cw * ch))
        for (i in 0 until w * h) f.y[i] = c(0.299 * r[i] + 0.587 * g[i] + 0.114 * b[i])
        for (cy in 0 until ch) for (cx in 0 until cw) {
            var u = 0.0; var v = 0.0
            for (dy in 0..1) for (dx in 0..1) {
                val i = (2 * cy + dy) * w + (2 * cx + dx)
                u += -0.168736 * r[i] - 0.331264 * g[i] + 0.5 * b[i] + 128
                v += 0.5 * r[i] - 0.418688 * g[i] - 0.081312 * b[i] + 128
            }
            f.u[cy * cw + cx] = c(u / 4); f.v[cy * cw + cx] = c(v / 4)
        }
        return f
    }

    fun ball(w: Int, h: Int, cx: Double, cy: Double, radius: Double) =
        render(w, h, ORANGE) { x, y -> (x - cx) * (x - cx) + (y - cy) * (y - cy) <= radius * radius }

    fun badge(w: Int, h: Int, cx: Double, cy: Double, long: Double, short: Double) =
        render(w, h, WHITE) { x, y -> abs(x - cx) <= long / 2 && abs(y - cy) <= short / 2 }

    private fun c(v: Double) = v.roundToInt().coerceIn(0, 255).toByte()
}

class LiveVisionTest {
    private var now = 0L
    private val cvOnly = TrackerFactory { kind -> TrackerFactory.Created(HybridObjectTracker(kind, null), "CV_FALLBACK (NPU: model asset missing)") }
    private fun vision() = LiveVision(cvOnly, clockNs = { now })

    @Test
    fun frameGeometryRotatesBufferPointsUprightAndMapsThePreview() {
        assertEquals(480 to 640, FrameGeometry.uprightSize(640, 480, 90))
        assertEquals(640 to 480, FrameGeometry.uprightSize(640, 480, 180))
        assertEquals(279.75 to 300.5, FrameGeometry.toUpright(300.5, 200.25, 640, 480, 90))
        assertEquals(339.5 to 279.75, FrameGeometry.toUpright(300.5, 200.25, 640, 480, 180))
        assertEquals(200.25 to 339.5, FrameGeometry.toUpright(300.5, 200.25, 640, 480, 270))
        // FILL_CENTER: a 480×640 image on a 1080×2400 view is scaled by 3.75 and cropped left/right.
        val map = FrameGeometry.PreviewMapping(1080f, 2400f, 480, 640)
        assertEquals(3.75f, map.scale)
        val (vx, vy) = map.toView(240.0, 320.0)
        assertEquals(540f, vx, 1e-3f); assertEquals(1200f, vy, 1e-3f)
        val (ix, iy) = map.toImage(vx, vy)
        assertEquals(240.0, ix, 1e-3); assertEquals(320.0, iy, 1e-3)
    }

    @Test
    fun calibratesFromTheBallInRotatedCameraFramesAndReportsTheDelegate() {
        val v = vision()
        v.prepare(TargetKind.BALL)
        assertEquals(LiveVision.Mode.CALIBRATING, v.status.value.mode)
        // Sensor-oriented 640×480 buffer, rotate 90° to be upright. 40 mm ball = 36 px → 900 px/m.
        val frame = Frames.ball(640, 480, 300.5, 200.25, 18.0)
        for (i in 0 until 15) {
            assertNull(v.status.value.lock, "locked early at frame $i")
            v.onFrame(frame, 90, i * 33_333_333L)
        }
        val s = v.status.value
        val lock = checkNotNull(s.lock) { "ball never locked" }
        assertTrue(abs(lock.pxPerMeter / 900.0 - 1) < 0.02, "scale ${lock.pxPerMeter}")
        assertEquals(LiveVision.Mode.TRACKING, s.mode)
        assertEquals(ActiveDelegate.CV_FALLBACK, s.delegate)
        assertTrue(s.hudLine.startsWith("CV_FALLBACK"))
        assertEquals(480, s.imageWidthPx); assertEquals(640, s.imageHeightPx)
        assertEquals(279.75, s.point!!.x.toDouble(), 0.5)
        assertEquals(300.5, s.point!!.y.toDouble(), 0.5)
        assertEquals(15, s.frames)
    }

    @Test
    fun recordsALevelledTrackOnTheCaptureTimeline() {
        val v = vision()
        v.prepare(TargetKind.BALL)
        var ts = 0L
        val still = Frames.ball(640, 480, 300.0, 200.0, 18.0)
        repeat(15) { v.onFrame(still, 0, ts); ts += 33_333_333L }
        assertNotNull(v.status.value.lock)

        v.rollDeg = 10f
        now = 5_000_000_000L
        v.startRecording()
        assertEquals(LiveVision.Mode.RECORDING, v.status.value.mode)
        now += 40_000_000L // first frame arrives 40 ms after the capture started
        val ys = (0 until 20).map { 150.0 + it * 12.0 }
        for (y in ys) {
            v.onFrame(Frames.ball(640, 480, 300.0, y, 18.0), 0, ts)
            ts += 33_333_333L
        }
        assertEquals(20, v.recordedCount())
        val rec = v.stopRecording()
        assertEquals(LiveVision.Mode.TRACKING, v.status.value.mode)
        assertEquals(20, rec.samples.size)
        assertEquals(0.04, rec.samples.first().tSec, 1e-6)
        assertEquals(0.04 + 19 / 30.0, rec.samples.last().tSec, 1e-6)
        assertEquals(30.0, rec.fps, 0.01)
        assertNotNull(rec.calibration)
        assertEquals(640, rec.imageWidthPx)
        // Each sample is the detected point rotated about the frame centre by the IMU roll.
        val m = HorizonMath.levelingMatrix(10f, 320f, 240f)
        rec.samples.forEachIndexed { i, s ->
            val (ex, ey) = HorizonMath.apply(m, 300f, ys[i].toFloat())
            assertEquals(ex.toDouble(), s.xPx!!, 0.6, "x at $i")
            assertEquals(ey.toDouble(), s.yPx!!, 0.6, "y at $i")
        }
    }

    @Test
    fun badgeLockGivesPendulumLengthFromThePivotTap() {
        val v = vision()
        v.prepare(TargetKind.BADGE)
        // 85.6 × 54 mm at 900 px/m; badge centre 360 px below the pivot → L = 0.40 m.
        val frame = Frames.badge(480, 640, 240.0, 500.0, 77.04, 48.6)
        var ts = 0L
        repeat(10) { v.onFrame(frame, 0, ts); ts += 33_333_333L }
        assertTrue((v.status.value.progress as com.prayoglens.vision.InPlaneAutoCalibrator.Progress.Collecting).fraction > 0f)
        v.setPivot(240.0, 140.0)
        assertEquals(240f, v.status.value.pivot!!.x)
        var frames = 10
        while (v.status.value.lock == null && frames < 80) { v.onFrame(frame, 0, ts); ts += 33_333_333L; frames++ }
        val lock = checkNotNull(v.status.value.lock) { "badge never locked" }
        assertTrue(frames >= 31, "locked after $frames frames (< 1 s at 30 fps)")
        assertTrue(abs(lock.pxPerMeter / 900.0 - 1) < 0.02, "scale ${lock.pxPerMeter}")
        v.startRecording(); repeat(3) { v.onFrame(frame, 0, ts); ts += 33_333_333L }
        val rec = v.stopRecording()
        assertEquals(0.40, rec.lengthM!!, 0.008)
        assertEquals(240.0, rec.pivotPx!!.x.toDouble(), 1e-3) // roll 0: pivot unchanged
    }

    @Test
    fun closeAndReleaseFreesTheTrackerAndIgnoresLateFrames() {
        val v = vision()
        v.prepare(TargetKind.BALL)
        val frame = Frames.ball(640, 480, 300.0, 200.0, 18.0)
        repeat(3) { v.onFrame(frame, 0, it * 33_333_333L) }
        assertTrue(v.retainedBytes > 640L * 480, "tracker buffers held: ${v.retainedBytes}")
        v.closeAndRelease()
        assertEquals(0L, v.retainedBytes)
        assertEquals(LiveVision.Mode.OFF, v.status.value.mode)
        v.onFrame(frame, 0, 999_000_000L) // a frame already in flight when the camera unbound
        assertEquals(0, v.status.value.frames)
        assertEquals(0L, v.retainedBytes)
        v.closeAndRelease() // idempotent
        // Retest: a fresh run builds a fresh tracker.
        v.prepare(TargetKind.BALL)
        v.onFrame(frame, 0, 0L)
        assertEquals(1, v.status.value.frames)
        assertNotNull(v.status.value.point)
    }

    @Test
    fun pivotTapsAreIgnoredOutsideARun() {
        val v = vision()
        v.setPivot(10.0, 10.0)
        assertNull(v.status.value.pivot)
    }
}
