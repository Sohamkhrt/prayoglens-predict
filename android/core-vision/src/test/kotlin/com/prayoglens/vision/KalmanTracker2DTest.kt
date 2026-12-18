package com.prayoglens.vision

import com.prayoglens.vision.KalmanTracker2D.Status
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import kotlin.math.sqrt

class KalmanTracker2DTest {
    private val fixture = Fixtures.bounce

    /** Runs the filter over the fixture (null samples = dropped frames) and returns every estimate. */
    private fun runFixture(
        kf: KalmanTracker2D = KalmanTracker2D.forBall(),
        extraDrops: Set<Int> = emptySet(),
    ): List<KalmanTracker2D.Estimate?> = fixture.samples.map { s ->
        if (s.frameIndex in extraDrops) kf.step(s.tSec, null, null) else kf.step(s.tSec, s.xPx, s.yPx)
    }

    /** x truth: the drift is linear, so the mean of the measured neighbours is unbiased. */
    private fun trueX(i: Int): Double {
        val s = fixture.samples
        var lo = i - 1; while (s[lo].xPx == null) lo--
        var hi = i + 1; while (s[hi].xPx == null) hi++
        val a = checkNotNull(s[lo].xPx); val b = checkNotNull(s[hi].xPx)
        return a + (b - a) * (i - lo) / (hi - lo)
    }

    @Test
    fun bridgesTheThreeDroppedFixtureFramesOnTheTrueTrajectory() {
        assertEquals(listOf(40, 84, 117), fixture.droppedFrameIndices)
        val est = runFixture()
        for (i in fixture.droppedFrameIndices) {
            val e = checkNotNull(est[i]) { "no estimate at dropped frame $i" }
            assertEquals(Status.BRIDGED, e.status, "frame $i")
            assertEquals(1, e.bridgedFrames)
            val t = fixture.samples[i].tSec
            val ey = abs(e.y - Fixtures.bounceTrueY(t))
            val ex = abs(e.x - trueX(i))
            assertTrue(ey < 3.0, "frame $i: bridged y off by %.2f px".format(ey))
            assertTrue(ex < 2.0, "frame $i: bridged x off by %.2f px".format(ex))
            // The very next frame is measured again and the streak resets.
            assertEquals(Status.MEASURED, est[i + 1]?.status)
            assertEquals(0, est[i + 1]?.bridgedFrames)
        }
    }

    @Test
    fun filteredTrackIsCloserToTruthThanRawMeasurementsAwayFromImpacts() {
        val est = runFixture()
        val impacts = checkNotNull(fixture.groundTruth.impactTimesSec)
        val release = checkNotNull(fixture.groundTruth.releaseTimeSec)
        var rawSq = 0.0; var filtSq = 0.0; var n = 0
        fixture.samples.forEachIndexed { i, s ->
            val y = s.yPx ?: return@forEachIndexed
            // Skip the first frames and 4 frames after each manoeuvre while the filter re-converges.
            if (i < 10) return@forEachIndexed
            if ((listOf(release) + impacts).any { s.tSec - it in -0.02..0.07 }) return@forEachIndexed
            val truth = Fixtures.bounceTrueY(s.tSec)
            rawSq += (y - truth) * (y - truth)
            val e = checkNotNull(est[i])
            filtSq += (e.y - truth) * (e.y - truth)
            n++
        }
        val raw = sqrt(rawSq / n); val filt = sqrt(filtSq / n)
        assertTrue(n > 100, "compared $n frames")
        assertTrue(filt < raw, "filtered RMS %.3f px should beat raw %.3f px".format(filt, raw))
    }

    @Test
    fun learnsGravityFromTheTrackAlone() {
        val kf = KalmanTracker2D.forBall() // no prior: ay starts at 0
        val est = runFixture(kf)
        // Mid-way through the long first fall (release 0.25 s, impact 0.70 s).
        val i = fixture.samples.indexOfFirst { it.tSec >= 0.62 }
        val ay = checkNotNull(est[i]).ay
        val g = ay / fixture.pxPerMeter
        assertTrue(abs(g - 9.81) < 0.8, "learned g = %.2f m/s²".format(g))
    }

    @Test
    fun bridgesFiveConsecutiveFramesThenDeclaresTheTrackLost() {
        // Frames 50..54 are mid-fall (smooth flight): drop all five.
        val drops = (50..54).toSet()
        val est = runFixture(extraDrops = drops)
        for (i in drops) {
            val e = checkNotNull(est[i])
            assertEquals(Status.BRIDGED, e.status)
            val err = abs(e.y - Fixtures.bounceTrueY(fixture.samples[i].tSec))
            assertTrue(err < 5.0, "frame $i bridged ${"%.2f".format(err)} px off after ${e.bridgedFrames} missing")
        }
        assertEquals(5, est[54]?.bridgedFrames)

        val kf = KalmanTracker2D.forBall()
        val s = fixture.samples
        for (i in 0 until 50) kf.step(s[i].tSec, s[i].xPx, s[i].yPx)
        for (i in 50..54) assertEquals(Status.BRIDGED, kf.step(s[i].tSec, null, null)?.status)
        assertEquals(Status.LOST, kf.step(s[55].tSec, null, null)?.status, "6th missing frame")
        assertNull(kf.peek(s[56].tSec))
        // The next measurement starts a fresh track.
        val re = kf.step(s[56].tSec, s[56].xPx, s[56].yPx)
        assertEquals(Status.MEASURED, re?.status)
        assertEquals(checkNotNull(s[56].yPx), checkNotNull(re).y, 1e-9)
    }

    @Test
    fun reconvergesWithinThreeFramesAfterEachBounce() {
        val est = runFixture()
        val impacts = checkNotNull(fixture.groundTruth.impactTimesSec)
        for (tImpact in impacts.take(4)) {
            val first = fixture.samples.indexOfFirst { it.tSec > tImpact }
            for (i in first + 2..first + 5) {
                val e = checkNotNull(est[i])
                if (fixture.samples[i].yPx == null) continue
                val err = abs(e.y - Fixtures.bounceTrueY(fixture.samples[i].tSec))
                assertTrue(err < 3.0, "impact at %.3f s: frame $i off by %.2f px".format(tImpact, err))
            }
        }
    }

    @Test
    fun peekPredictsWithoutChangingTheFilter() {
        val kf = KalmanTracker2D.forBall()
        val s = fixture.samples
        for (i in 0 until 60) kf.step(s[i].tSec, s[i].xPx, s[i].yPx)
        val p1 = checkNotNull(kf.peek(s[61].tSec))
        val p2 = checkNotNull(kf.peek(s[61].tSec))
        assertEquals(p1, p2)
        val e = checkNotNull(kf.step(s[61].tSec, null, null))
        assertEquals(p1.first, e.x, 1e-9)
        assertEquals(p1.second, e.y, 1e-9)
    }

    @Test
    fun pendulumPresetBridgesDroppedFramesAtPeakSwingSpeed() {
        val f = Fixtures.pendulum
        val pivot = checkNotNull(f.pivotPx)
        val kf = KalmanTracker2D.forPendulum()
        // Drop 3 frames around the first bottom crossing after release (fastest point of the swing).
        val release = checkNotNull(f.groundTruth.releaseTimeSec)
        val bottom = f.samples.indexOfFirst { it.tSec > release + 0.2 && abs(checkNotNull(it.xPx) - pivot.x) < 6 }
        val drops = (bottom - 1..bottom + 1).toSet()
        var worst = 0.0
        f.samples.forEach { s ->
            val e = if (s.frameIndex in drops) kf.step(s.tSec, null, null) else kf.step(s.tSec, s.xPx, s.yPx)
            if (s.frameIndex in drops) {
                assertNotNull(e); assertEquals(Status.BRIDGED, e!!.status)
                // Truth: neighbours lie on the circle; compare to the measured value we withheld.
                worst = maxOf(worst, kotlin.math.hypot(e.x - checkNotNull(s.xPx), e.y - checkNotNull(s.yPx)))
            }
        }
        assertTrue(worst < 4.0, "worst bridged error at peak speed %.2f px".format(worst))
    }

    @Test
    fun handlesPureCircularMotionWithoutLosingTrack() {
        // 1 Hz circle, r = 200 px, 60 fps, a dropped frame every 7th frame.
        val kf = KalmanTracker2D.forPendulum()
        var maxErr = 0.0
        for (k in 0 until 240) {
            val t = k / 60.0
            val x = 400 + 200 * cos(2 * Math.PI * t)
            val y = 400 + 200 * sin(2 * Math.PI * t)
            val e = if (k % 7 == 3 && k > 10) kf.step(t, null, null) else kf.step(t, x, y)
            if (k > 20) maxErr = maxOf(maxErr, kotlin.math.hypot(e!!.x - x, e.y - y))
            assertTrue(e!!.status != Status.LOST)
        }
        assertTrue(maxErr < 4.0, "max error %.2f px".format(maxErr))
    }
}
