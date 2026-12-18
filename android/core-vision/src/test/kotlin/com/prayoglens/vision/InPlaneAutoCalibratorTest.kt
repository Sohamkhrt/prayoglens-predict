package com.prayoglens.vision

import com.prayoglens.vision.InPlaneAutoCalibrator.Progress
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import kotlin.math.abs
import kotlin.math.cos
import kotlin.random.Random

class InPlaneAutoCalibratorTest {

    private fun ballBox(pxPerMeter: Double, rnd: Random, sigmaPx: Double = 0.5) = Detection(
        centerX = 300 + rnd.nextDouble(-1.0, 1.0),
        centerY = 240 + rnd.nextDouble(-1.0, 1.0),
        widthPx = 0.040 * pxPerMeter + rnd.gaussian() * sigmaPx,
        heightPx = 0.040 * pxPerMeter + rnd.gaussian() * sigmaPx,
        score = 0.9f,
        kind = TargetKind.BALL,
    )

    private fun badgeBox(pxPerMeter: Double, rnd: Random, cx: Double = 360.0, cy: Double = 815.0, sigmaPx: Double = 0.5) = Detection(
        centerX = cx + rnd.gaussian() * 0.4,
        centerY = cy + rnd.gaussian() * 0.4,
        widthPx = 0.0856 * pxPerMeter + rnd.gaussian() * sigmaPx,
        heightPx = 0.054 * pxPerMeter + rnd.gaussian() * sigmaPx,
        score = 0.9f,
        kind = TargetKind.BADGE,
    )

    private fun Random.gaussian(): Double {
        // Box–Muller; deterministic for a seeded Random.
        val u1 = nextDouble(1e-12, 1.0); val u2 = nextDouble()
        return kotlin.math.sqrt(-2 * kotlin.math.ln(u1)) * cos(2 * Math.PI * u2)
    }

    @ParameterizedTest
    @ValueSource(doubles = [600.0, 900.0, 1500.0])
    fun ballLocksAfterFifteenStableFramesWithinTwoPercent(pxPerMeter: Double) {
        val cal = InPlaneAutoCalibrator(TargetKind.BALL)
        val rnd = Random(7)
        var p: Progress = Progress.Collecting(0f, "")
        for (i in 0 until 15) {
            assertFalse(p is Progress.Locked, "locked early at frame $i")
            p = cal.offer(ballBox(pxPerMeter, rnd), i / 30.0, 1000L + i)
        }
        val locked = p as Progress.Locked
        val err = abs(locked.lock.pxPerMeter / pxPerMeter - 1)
        assertTrue(err < 0.02, "scale error ${"%.3f".format(err * 100)}%")
        assertEquals(40.0, locked.lock.referenceObjectMm)
        assertEquals(1014L, locked.lock.timestampMs)
        assertTrue(locked.lock.planeConfidence > 0.5f)
        assertEquals(null, locked.pendulum)
    }

    @Test
    fun ballStreakRestartsOnASizeJumpAndIgnoresElongatedBlobs() {
        val cal = InPlaneAutoCalibrator(TargetKind.BALL)
        val rnd = Random(3)
        repeat(10) { cal.offer(ballBox(900.0, rnd), it / 30.0, it.toLong()) }
        // The hand moves the ball 30 % closer: a different plane. The streak restarts.
        val near = ballBox(900.0 * 1.3, rnd)
        val p = cal.offer(near, 0.4, 10)
        assertTrue(p is Progress.Collecting && p.fraction < 0.1f, "streak should restart, got $p")
        // A motion-blurred (stretched) ball never counts.
        val blurred = ballBox(900.0, rnd).copy(heightPx = 60.0)
        val p2 = cal.offer(blurred, 0.5, 11)
        assertTrue(p2 is Progress.Collecting && p2.hint.contains("still"))
        // 15 more good frames at the new distance lock to the new plane.
        var last: Progress = p2
        repeat(15) { last = cal.offer(ballBox(1170.0, rnd), 0.6 + it / 30.0, 20L + it) }
        val lock = (last as Progress.Locked).lock
        assertTrue(abs(lock.pxPerMeter / 1170.0 - 1) < 0.02)
    }

    @Test
    fun badgeNeedsOneSecondStaticLockThenGivesScaleAndLength() {
        val ppm = 900.0
        val cal = InPlaneAutoCalibrator(TargetKind.BADGE)
        cal.setPivot(360.0, 140.0)
        val rnd = Random(11)
        var p: Progress = Progress.Collecting(0f, "")
        var frames = 0
        while (p !is Progress.Locked) {
            p = cal.offer(badgeBox(ppm, rnd), frames / 60.0, 5000L + frames)
            frames++
            assertTrue(frames < 200, "never locked: $p")
        }
        assertTrue(frames >= 61, "locked after only $frames frames (< 1 s at 60 fps)")
        val err = abs(p.lock.pxPerMeter / ppm - 1)
        assertTrue(err < 0.02, "scale error ${"%.3f".format(err * 100)}%")
        assertEquals(85.6, p.lock.referenceObjectMm)
        val pend = checkNotNull(p.pendulum)
        // Pivot (360,140) to badge centre (360,815) = 675 px = 0.75 m at 900 px/m.
        assertEquals(0.75, pend.lengthM, 0.75 * 0.02)
    }

    @Test
    fun badgeLockRestartsWhenItMovesOrDisappears() {
        val cal = InPlaneAutoCalibrator(TargetKind.BADGE)
        cal.setPivot(360.0, 140.0)
        val rnd = Random(5)
        repeat(50) { cal.offer(badgeBox(900.0, rnd), it / 60.0, it.toLong()) }
        val moved = cal.offer(badgeBox(900.0, rnd, cx = 380.0), 50 / 60.0, 50)
        assertTrue(moved is Progress.Collecting && moved.fraction == 0f)
        repeat(40) { cal.offer(badgeBox(900.0, rnd, cx = 380.0), (51 + it) / 60.0, 51L + it) }
        val gone = cal.offer(null, 91 / 60.0, 91)
        assertTrue(gone is Progress.Collecting && gone.fraction == 0f, "a missed frame breaks the static lock")
    }

    @Test
    fun tiltedBadgeIsRejectedForZAxisForeshortening() {
        val cal = InPlaneAutoCalibrator(TargetKind.BADGE)
        cal.setPivot(360.0, 140.0)
        val rnd = Random(9)
        var last: Progress? = null
        // Rotated 25° about its long axis: the short side shrinks by cos 25° ≈ 0.906.
        for (i in 0 until 90) {
            val b = badgeBox(900.0, rnd)
            last = cal.offer(b.copy(heightPx = b.heightPx * cos(Math.toRadians(25.0))), i / 60.0, i.toLong())
            assertFalse(last is Progress.Locked)
        }
        assertTrue((last as Progress.Collecting).hint.contains("faces the camera"))
    }

    @Test
    fun badgeAsksForThePivotBeforeLocking() {
        val cal = InPlaneAutoCalibrator(TargetKind.BADGE)
        val rnd = Random(2)
        var last: Progress? = null
        repeat(80) { last = cal.offer(badgeBox(900.0, rnd), it / 60.0, it.toLong()) }
        assertTrue((last as Progress.Collecting).hint.contains("Tap"))
        cal.setPivot(360.0, 140.0)
        val p = cal.offer(badgeBox(900.0, rnd), 80 / 60.0, 80)
        assertTrue(p is Progress.Locked)
    }

    @Test
    fun endToEndFromRenderedFramesThroughTheCvDetectorStaysWithinTwoPercent() {
        // Ball: 40 mm at 900 px/m = 36 px, rendered anti-aliased and measured by CvBlobDetector.
        val canvas = FrameCanvas(720, 1280)
        val det = CvBlobDetector()
        val cal = InPlaneAutoCalibrator(TargetKind.BALL)
        var p: Progress? = null
        for (i in 0 until 15) {
            canvas.clear()
            canvas.disc(300.3 + i * 0.37, 400.6, 18.0, FrameCanvas.ORANGE)
            p = cal.offer(det.detect(canvas.toYuv(), TargetKind.BALL), i / 30.0, i.toLong())
        }
        val ballErr = abs((p as Progress.Locked).lock.pxPerMeter / 900.0 - 1)
        assertTrue(ballErr < 0.02, "ball scale error ${"%.3f".format(ballErr * 100)}%")

        // Badge: 85.6 × 54 mm at 900 px/m, slightly rotated on the lanyard.
        val badgeCal = InPlaneAutoCalibrator(TargetKind.BADGE).apply { setPivot(360.0, 140.0) }
        val badgeDet = CvBlobDetector()
        canvas.clear()
        canvas.rotatedRect(360.0, 815.0, 77.04, 48.6, 12.0, FrameCanvas.WHITE)
        val frame = canvas.toYuv()
        var q: Progress? = null
        var i = 0
        while (q !is Progress.Locked && i < 120) {
            q = badgeCal.offer(badgeDet.detect(frame, TargetKind.BADGE), i / 60.0, i.toLong()); i++
        }
        val lock = (q as Progress.Locked).lock
        val badgeErr = abs(lock.pxPerMeter / 900.0 - 1)
        assertTrue(badgeErr < 0.02, "badge scale error ${"%.3f".format(badgeErr * 100)}%")
        assertEquals(0.75, checkNotNull(q.pendulum).lengthM, 0.015)
    }
}
