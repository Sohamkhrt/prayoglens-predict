package com.prayoglens.vision

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs
import kotlin.math.hypot

class HybridObjectTrackerTest {
    private val fixture = Fixtures.bounce

    /**
     * Renders the bounce fixture as camera frames: an orange 40 mm ball on a grey wall with a
     * darker floor. Dropped frames render the ball as a long pale motion smear whose colour no
     * longer reads as the ball, so the detector finds nothing and the tracker has to bridge them.
     */
    private fun renderedRun(tracker: HybridObjectTracker): List<TrackedFrame> {
        val canvas = FrameCanvas(fixture.imageWidthPx, fixture.imageHeightPx)
        val floorY = checkNotNull(fixture.floorYPx).toInt()
        val radius = fixture.referenceObjectPx / 2
        var frame: YuvFrame? = null
        return fixture.samples.map { s ->
            canvas.clear()
            canvas.fillRect(0, floorY, fixture.imageWidthPx, fixture.imageHeightPx, FrameCanvas.Rgb(40, 38, 36))
            val x = s.xPx
            val y = s.yPx
            if (x != null && y != null) {
                canvas.disc(x, y, radius, FrameCanvas.ORANGE)
            } else {
                val truthY = Fixtures.bounceTrueY(s.tSec)
                // Motion blur: a 4 px wide, 70 px long pale smear — not a ball.
                canvas.fillRect(296, (truthY - 35).toInt(), 300 + 4, (truthY + 35).toInt(), FrameCanvas.Rgb(150, 120, 90))
            }
            frame = canvas.toYuv(frame)
            tracker.process(frame!!, s.tSec)
        }
    }

    @Test
    fun cvFallbackTracksTheRenderedFixtureAndBridgesTheDroppedFrames() {
        val tracker = HybridObjectTracker(TargetKind.BALL, neural = null)
        assertEquals(ActiveDelegate.CV_FALLBACK, tracker.activeDelegate)
        val out = renderedRun(tracker)

        var worstMeasured = 0.0
        fixture.samples.forEachIndexed { i, s ->
            val f = out[i]
            assertEquals(ActiveDelegate.CV_FALLBACK, f.delegate)
            if (s.yPx != null) {
                assertEquals(TrackSource.CV_FALLBACK, f.source, "frame $i should be a CV detection")
                val det = checkNotNull(f.detection)
                worstMeasured = maxOf(worstMeasured, hypot(det.centerX - checkNotNull(s.xPx), det.centerY - s.yPx!!))
            }
        }
        assertTrue(worstMeasured < 0.5, "worst CV centre error %.3f px".format(worstMeasured))

        for (i in fixture.droppedFrameIndices) {
            val f = out[i]
            assertEquals(TrackSource.BRIDGED, f.source, "dropped frame $i")
            val err = abs(checkNotNull(f.yPx) - Fixtures.bounceTrueY(fixture.samples[i].tSec))
            assertTrue(err < 3.0, "frame $i bridged %.2f px from truth".format(err))
        }
        assertEquals(3, tracker.bridgedFrames)
        assertEquals(0, tracker.lostFrames)
        assertEquals(fixture.samples.size - 3, tracker.cvFrames)
    }

    private fun ballRow(cx: Float, cy: Float, score: Float) = floatArrayOf(
        cx / 720f, cy / 1280f, 36f / 720f, 36f / 1280f, score, 0f,
        0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f, 0f,
    )

    private fun blankFrame(): YuvFrame = FrameCanvas(720, 1280).apply { disc(200.0, 300.0, 18.0, FrameCanvas.ORANGE) }.toYuv()

    @Test
    fun neuralDetectionsAreUsedWhileConfidentAndCvTakesOverWhenNot() {
        val runner = ScriptedRunner(ActiveDelegate.GPU) { call ->
            if (call < 3) ballRow(200f, 300f, 0.9f) else ballRow(200f, 300f, 0.2f) // confidence drops
        }
        val tracker = HybridObjectTracker(TargetKind.BALL, NeuralDetector(runner))
        assertEquals(ActiveDelegate.GPU, tracker.activeDelegate)
        val frame = blankFrame()
        val sources = (0 until 6).map { tracker.process(frame, it / 60.0).source }
        assertEquals(List(3) { TrackSource.NEURAL } + List(3) { TrackSource.CV_FALLBACK }, sources)
        assertEquals(ActiveDelegate.GPU, tracker.activeDelegate, "low confidence is per-frame, not a delegate failure")
        assertEquals(3, tracker.neuralFrames)
        assertEquals(3, tracker.cvFrames)
    }

    @Test
    fun aDelegateThatCrashesMidSessionIsClosedAndNeverRetried() {
        val runner = ScriptedRunner(ActiveDelegate.NPU) { call ->
            if (call == 2) throw IllegalStateException("HTP graph execution failed")
            ballRow(200f, 300f, 0.9f)
        }
        val tracker = HybridObjectTracker(TargetKind.BALL, NeuralDetector(runner))
        val frame = blankFrame()
        val out = (0 until 6).map { tracker.process(frame, it / 60.0) }
        assertEquals(TrackSource.NEURAL, out[1].source)
        assertEquals(TrackSource.CV_FALLBACK, out[2].source, "the crashing frame is still tracked by CV")
        assertEquals(ActiveDelegate.CV_FALLBACK, out[2].delegate)
        assertEquals(ActiveDelegate.CV_FALLBACK, tracker.activeDelegate)
        assertEquals(3, runner.calls, "no retries after the crash")
        assertEquals(1, runner.closeCount)
        assertTrue(out.all { it.xPx != null })
    }

    @Test
    fun closeAndReleaseFreesTheInterpreterDelegateAndEveryBuffer() {
        val runner = ScriptedRunner(ActiveDelegate.GPU) { ballRow(200f, 300f, 0.9f) }
        val tracker = HybridObjectTracker(TargetKind.BALL, NeuralDetector(runner))
        val frame = blankFrame()
        repeat(3) { tracker.process(frame, it / 60.0) }
        // Force the CV path once so its scratch buffers are allocated too.
        val lowRunner = ScriptedRunner(ActiveDelegate.GPU) { ballRow(200f, 300f, 0.1f) }
        val tracker2 = HybridObjectTracker(TargetKind.BALL, NeuralDetector(lowRunner))
        tracker2.process(frame, 0.0)

        for ((t, r) in listOf(tracker to runner, tracker2 to lowRunner)) {
            val before = t.retainedBytes
            assertTrue(before >= 320L * 320 * 3 * 2, "model arena + input tensor held: $before")
            t.closeAndRelease()
            assertEquals(0L, t.retainedBytes, "bytes still held after release")
            assertEquals(1, r.closeCount)
            assertEquals(0L, r.retainedBytes)
            assertTrue(t.isReleased)
            assertEquals(ActiveDelegate.CV_FALLBACK, t.activeDelegate)
            t.closeAndRelease() // idempotent
            assertEquals(1, r.closeCount, "close must not run twice")
            assertThrows(IllegalStateException::class.java) { t.process(frame, 1.0) }
        }
    }

    @Test
    fun aClosedNeuralDetectorIsIgnoredAtConstruction() {
        val nd = NeuralDetector(ScriptedRunner(ActiveDelegate.CPU_XNNPACK) { ballRow(1f, 1f, 1f) })
        nd.close()
        assertFalse(nd.isOpen)
        val tracker = HybridObjectTracker(TargetKind.BALL, nd)
        assertEquals(ActiveDelegate.CV_FALLBACK, tracker.activeDelegate)
        assertNotNull(tracker.process(blankFrame(), 0.0).detection)
    }
}
