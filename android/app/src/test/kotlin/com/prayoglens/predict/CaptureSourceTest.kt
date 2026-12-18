package com.prayoglens.predict

import com.prayoglens.contracts.AcousticImpactEvent
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.predict.capture.CaptureSnapshot
import com.prayoglens.predict.capture.LiveAudioBounceCaptureSource
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import kotlin.math.abs

@OptIn(ExperimentalCoroutinesApi::class)
class CaptureSourceTest {

    @Test
    fun demoBounceReplaysInRealTimeThroughTheRealDetector() = runTest {
        val src = AppTestSupport.demoSource(ExperimentType.BALL_BOUNCE)
        val snaps = src.capture().toList()
        val last = snaps.last()
        val rec = checkNotNull(last.recording)
        assertEquals(1, snaps.count { it.finished })

        // ~2.9 s at 33 ms ticks; time advanced on the virtual clock, not instantly.
        assertTrue(snaps.size in 85..95, "snapshots ${snaps.size}")
        assertEquals(src.durationSec, last.elapsedSec, 1e-9)
        assertTrue(abs(testScheduler.currentTime - 2900L) <= 60L, "virtual time ${testScheduler.currentTime}")

        val truth = AppTestSupport.fixtures.trajectory(ExperimentType.BALL_BOUNCE).groundTruth.impactTimesSec
        assertEquals(5, rec.impacts.size)
        rec.impacts.zip(truth).forEach { (e, t) -> assertTrue(abs(e.timestampSec - t) < 0.002) }

        // Samples and impacts are revealed progressively and never ahead of the clock.
        assertTrue(snaps.zipWithNext().all { (a, b) -> b.samples.size >= a.samples.size && b.impacts.size >= a.impacts.size })
        snaps.forEach { s ->
            assertTrue(s.samples.all { it.tSec <= s.elapsedSec + 1e-9 })
            assertTrue(s.impacts.all { it.timestampSec <= s.elapsedSec })
        }
        assertEquals(rec.samples.size, last.samples.size)
        assertEquals(900.0, rec.pxPerMeter!!, 1e-9)
    }

    @Test
    fun demoSkipFinishesWithTheFullRecording() = runTest {
        val src = AppTestSupport.demoSource(ExperimentType.BALL_BOUNCE)
        val snaps = mutableListOf<CaptureSnapshot>()
        val job = launch { src.capture().collect { snaps += it } }
        advanceTimeBy(500)
        src.finishEarly()
        job.join()
        val rec = snaps.last().recording!!
        assertTrue(testScheduler.currentTime < 700)
        assertEquals(5, rec.impacts.size) // the rest of the WAV is still analysed
    }

    @Test
    fun demoPendulumHasNoAudio() = runTest {
        val rec = AppTestSupport.demoSource(ExperimentType.DAMPED_PENDULUM).capture().toList().last().recording!!
        assertTrue(rec.impacts.isEmpty())
        assertEquals(600, rec.samples.size)
        assertNotNull(rec.pivotPx)
    }

    private fun impactsAt(vararg t: Double) = flow {
        var now = 0.0
        for (x in t) {
            delay(((x - now) * 1000).toLong())
            now = x
            emit(AcousticImpactEvent(x, -10f, 25f))
        }
        awaitCancellation()
    }

    @Test
    fun liveBounceStopsOnceTheBallGoesQuiet() = runTest {
        var cancelled = false
        val src = LiveAudioBounceCaptureSource(impacts = {
            flow {
                try {
                    impactsAt(0.7, 1.4, 1.95, 2.38).collect { emit(it) }
                } finally {
                    cancelled = true
                }
            }
        })
        val rec = src.capture().toList().last().recording!!
        assertEquals(4, rec.impacts.size)
        assertEquals(2.38 + 1.2, rec.durationSec, 0.06)
        assertTrue(cancelled, "microphone flow must be cancelled when capture ends")
        assertTrue(rec.samples.isEmpty())
    }

    @Test
    fun liveBounceHonoursStopAndTimeout() = runTest {
        val stopped = LiveAudioBounceCaptureSource(impacts = { impactsAt(0.5) })
        val snaps = mutableListOf<CaptureSnapshot>()
        val job = launch { stopped.capture().collect { snaps += it } }
        advanceTimeBy(1000)
        stopped.finishEarly()
        job.join()
        assertEquals(1, snaps.last().recording!!.impacts.size)

        val timeout = LiveAudioBounceCaptureSource(impacts = { impactsAt() }, maxSec = 3.0)
        val rec = timeout.capture().toList().last().recording!!
        assertTrue(rec.impacts.isEmpty())
        assertEquals(3.0, rec.durationSec, 0.06)
        assertFalse(rec.impacts.isNotEmpty())
    }

    @Test
    fun microphoneErrorsReachTheCaller() = runTest {
        val src = LiveAudioBounceCaptureSource(impacts = { flow { throw SecurityException("no mic") } })
        assertThrows(SecurityException::class.java) { kotlinx.coroutines.runBlocking { src.capture().toList() } }
    }
}
