package com.prayoglens.predict

import com.prayoglens.ncert.NcertSolveOutcome
import com.prayoglens.ncert.NcertSolver
import com.prayoglens.ncert.ExtractedProblemSpec
import com.prayoglens.ncert.Given
import com.prayoglens.ncert.NcertTopic
import com.prayoglens.ncert.DiagramType
import com.prayoglens.predict.metrics.FramePacingMeter
import com.prayoglens.predict.metrics.ScanMetrics
import com.prayoglens.predict.metrics.ScanMetricsRecorder
import com.prayoglens.predict.ui.anim.AnimationPlayerState
import com.prayoglens.predict.ui.hudRows
import com.prayoglens.predict.metrics.HackMetrics
import com.prayoglens.slm.ReaderTier
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AnimationPlayerStateTest {
    private val scene = (NcertSolver().solve(
        ExtractedProblemSpec(NcertTopic.PROJECTILE, listOf(Given("u", 30.0), Given("theta", 60.0)), listOf("R"), DiagramType.PROJECTILE_ARC, 0.9),
    ) as NcertSolveOutcome.Solved).scene

    private val frame = 16_666_667L

    private fun assertNear(expected: Long, actual: Long, tol: Long = 3L) =
        assertTrue(kotlin.math.abs(expected - actual) <= tol, "expected $expected ± $tol but was $actual")

    private fun AnimationPlayerState.run(frames: Int, from: Long = 1_000_000_000L, busy: Boolean = false): Long {
        var t = from
        repeat(frames) { advance(t, busy); t += frame }
        return t
    }

    @Test
    fun theClockMovesWithFrameTimeAtTheChosenSpeed() {
        val s = AnimationPlayerState(scene)
        s.run(61) // first frame only sets the baseline, so 60 steps of 16.67 ms = 1 s
        assertNear(1000L, s.positionMs)
        val half = AnimationPlayerState(scene).also { it.toggleSpeed() }
        assertEquals(0.5f, half.speed)
        half.run(61)
        assertNear(500L, half.positionMs)
        half.toggleSpeed()
        assertEquals(1f, half.speed)
    }

    @Test
    fun pauseFreezesTimeAndResumeDoesNotJump() {
        val s = AnimationPlayerState(scene)
        s.run(31)
        val at = s.positionMs
        s.pause()
        s.advance(5_000_000_000L)
        assertEquals(at, s.positionMs)
        s.play()
        s.advance(60_000_000_000L) // baseline after a long idle gap
        s.advance(60_000_000_000L + frame)
        assertNear(at + 17, s.positionMs)
    }

    @Test
    fun aHitchedFrameSlowsTheAnimationInsteadOfSkippingAhead() {
        val s = AnimationPlayerState(scene)
        s.advance(1_000_000_000L)
        s.advance(1_000_000_000L + 900_000_000L) // a 900 ms stall
        assertEquals(AnimationPlayerState.MAX_STEP_MS.toLong(), s.positionMs)
    }

    @Test
    fun scrubbingJumpsTheClockAndTheCaption() {
        val s = AnimationPlayerState(scene, autoplay = false)
        assertFalse(s.playing)
        s.seekToFraction(0.5f)
        assertEquals(scene.timingMs / 2, s.positionMs)
        assertEquals(scene.captionAt(s.positionMs)!!.stepIndex, s.caption!!.stepIndex)
        s.seekToFraction(5f)
        assertEquals(scene.timingMs, s.positionMs)
        assertEquals(scene.captions.lastIndex, s.captionIndex)
        s.seekTo(-10)
        assertEquals(0L, s.positionMs)
        assertEquals(0, s.captionIndex)
    }

    @Test
    fun reachingTheEndStopsAndReplayStartsOver() {
        val s = AnimationPlayerState(scene)
        s.seekTo(scene.timingMs - 10)
        s.play()
        s.run(5)
        assertTrue(s.finished)
        assertFalse(s.playing)
        s.play()
        assertEquals(0L, s.positionMs)
        assertTrue(s.playing)
    }

    @Test
    fun advanceReportsEachCaptionChangeOnceSoNarrationStartsOnce() {
        val s = AnimationPlayerState(scene)
        var changes = 0
        var t = 1_000_000_000L
        repeat(((scene.timingMs / 16) + 400).toInt()) { if (s.advance(t)) changes++; t += frame }
        assertEquals(scene.captions.size - 1, changes)
    }

    @Test
    fun theClockHoldsAtTheEndOfACaptionWhileTheVoiceIsStillSpeaking() {
        val s = AnimationPlayerState(scene)
        val end = s.caption!!.toMs
        s.seekTo(end - 40)
        s.play()
        s.run(30, busy = true)
        assertTrue(s.positionMs < end, "held at ${s.positionMs}, caption ends at $end")
        assertEquals(0, s.captionIndex)
        s.run(10, from = 9_000_000_000L, busy = false)
        assertTrue(s.captionIndex >= 1)
    }

    @Test
    fun framePacingMeterCountsOnlyLateFramesAndIgnoresPauses() {
        val m = FramePacingMeter(refreshHz = 60.0)
        var t = 0L
        repeat(100) { m.onFrame(t); t += frame }
        assertEquals(0, m.missed)
        assertNull(FramePacingMeter().missPct, "fewer than 10 frames is not a measurement")
        repeat(10) { m.onFrame(t); t += 50_000_000L } // 50 ms gaps = late at 60 Hz
        assertEquals(9, m.missed)
        m.reset(); t += 5_000_000_000L; m.onFrame(t) // a pause is not a miss
        assertEquals(9, m.missed)
        assertEquals(9 * 100.0 / m.frames, m.missPct!!, 1e-9)
        val fast = FramePacingMeter(refreshHz = 120.0)
        t = 0L
        repeat(50) { fast.onFrame(t); t += frame } // 16.7 ms is late on a 120 Hz panel
        assertEquals(49, fast.missed)
    }

    @Test
    fun scanRowsAppearOnTheHudOnlyAfterAQuestionWasScanned() {
        val before = hudRows(HackMetrics())
        val rec = ScanMetricsRecorder()
        rec.onRead(ReaderTier.VLM, 4200)
        rec.onAbstain(0.3, "vlm")
        val meter = FramePacingMeter().also { var t = 0L; repeat(40) { _ -> it.onFrame(t); t += frame } }
        rec.onAnimationPacing(meter)
        val after = hudRows(HackMetrics(scan = rec.metrics.value))
        assertEquals(before.size + 3, after.size)
        assertTrue(after.any { it.first == "Scan reader" && "4200 ms" in it.second })
        assertTrue(after.any { it.first == "Reader vs solver" && "1 retake" in it.second })
        assertTrue(after.any { it.first == "Animation pacing" && "0.0% of 39" in it.second }, after.toString())
        assertEquals(ScanMetrics(), HackMetrics().scan)
    }
}
