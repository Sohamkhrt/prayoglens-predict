package com.prayoglens.vision

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

class CvBlobDetectorTest {
    private val canvas = FrameCanvas(720, 1280)

    @Test
    fun findsAnOrangeBallWithSubPixelCentreAndTrueDiameter() {
        canvas.clear()
        canvas.disc(312.4, 527.8, 18.0, FrameCanvas.ORANGE)
        val d = checkNotNull(CvBlobDetector().detect(canvas.toYuv(), TargetKind.BALL))
        assertEquals(312.4, d.centerX, 0.3)
        assertEquals(527.8, d.centerY, 0.3)
        assertEquals(36.0, d.diameterPx, 36.0 * 0.02)
        assertTrue(d.aspect < 1.05)
    }

    @Test
    fun findsAWhiteBallToo() {
        canvas.clear()
        canvas.disc(150.0, 900.0, 15.0, FrameCanvas.WHITE)
        val d = CvBlobDetector().detect(canvas.toYuv(), TargetKind.BALL)
        assertNotNull(d)
        assertEquals(150.0, d!!.centerX, 0.4)
        assertEquals(30.0, d.diameterPx, 30.0 * 0.03)
    }

    @Test
    fun rejectsOrangeSquaresAndStreaksThatAreNotBalls() {
        canvas.clear()
        canvas.fillRect(100, 100, 140, 140, FrameCanvas.ORANGE) // a square box
        canvas.fillRect(400, 600, 520, 612, FrameCanvas.ORANGE) // a long thin streak
        assertNull(CvBlobDetector().detect(canvas.toYuv(), TargetKind.BALL))
        canvas.disc(600.0, 300.0, 16.0, FrameCanvas.ORANGE)
        val d = CvBlobDetector().detect(canvas.toYuv(), TargetKind.BALL)
        assertEquals(600.0, d!!.centerX, 0.4)
    }

    @Test
    fun measuresARotatedBadgeByItsOrientedSides() {
        for (angle in listOf(0.0, 17.0, 28.0, 90.0)) {
            canvas.clear()
            canvas.rotatedRect(360.0, 700.0, 77.04, 48.6, angle, FrameCanvas.WHITE)
            val d = CvBlobDetector().detect(canvas.toYuv(), TargetKind.BADGE)
            assertNotNull(d, "angle $angle")
            assertEquals(77.04, d!!.longSidePx, 77.04 * 0.02, "long side at $angle°")
            assertEquals(48.6, d.shortSidePx, 48.6 * 0.02, "short side at $angle°")
            assertEquals(360.0, d.centerX, 0.3)
            val a = ((d.angleDeg % 180) + 180) % 180
            val diff = minOf(abs(a - angle % 180), 180 - abs(a - angle % 180))
            assertTrue(diff < 2.0, "angle $angle° measured ${d.angleDeg}°")
        }
    }

    @Test
    fun prefersTheBlobNearTheTrackerHint() {
        canvas.clear()
        canvas.disc(150.0, 300.0, 18.0, FrameCanvas.ORANGE)
        canvas.disc(550.0, 900.0, 18.0, FrameCanvas.ORANGE)
        val d = CvBlobDetector().detect(canvas.toYuv(), TargetKind.BALL, hintX = 540.0, hintY = 880.0, hintRadiusPx = 120.0)
        assertEquals(550.0, d!!.centerX, 0.5)
    }

    @Test
    fun releaseDropsEveryScratchBuffer() {
        canvas.clear()
        canvas.disc(300.0, 300.0, 18.0, FrameCanvas.ORANGE)
        val det = CvBlobDetector()
        det.detect(canvas.toYuv(), TargetKind.BALL)
        assertTrue(det.retainedBytes > 720L * 1280, "luma history + grid buffers held: ${det.retainedBytes}")
        det.release()
        assertEquals(0L, det.retainedBytes)
        // Still usable afterwards (lazy re-allocation).
        assertNotNull(det.detect(canvas.toYuv(), TargetKind.BALL))
    }
}
