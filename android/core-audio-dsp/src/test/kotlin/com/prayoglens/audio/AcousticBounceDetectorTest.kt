package com.prayoglens.audio

import com.prayoglens.audio.AudioTestSupport.Scene
import com.prayoglens.physics.BounceInput
import com.prayoglens.physics.BouncePhysicsSolver
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.params.ParameterizedTest
import org.junit.jupiter.params.provider.ValueSource
import java.util.Random
import kotlin.math.abs

class AcousticBounceDetectorTest {

    private val wav = AudioTestSupport.wav
    private val truth = AudioTestSupport.truthImpacts
    private val events by lazy { AcousticBounceDetector.detectAll(wav.samples) }

    @Test
    fun detectsAllFiveImpactsWithNoFalsePositives() {
        assertEquals(5, events.size, "detected ${events.map { it.timestampSec }}")
    }

    @Test
    fun everyImpactIsMatchedWithinTwoMilliseconds() {
        events.zip(truth).forEach { (e, t) ->
            assertTrue(abs(e.timestampSec - t) < 0.002, "detected ${e.timestampSec} vs truth $t")
        }
    }

    @Test
    fun everyIntervalIsWithinEightMilliseconds() {
        val measured = AcousticBounceDetector.intervals(events)
        val expected = truth.zipWithNext { a, b -> b - a }
        assertEquals(expected.size, measured.size)
        measured.zip(expected).forEach { (m, e) -> assertTrue(abs(m - e) < 0.008, "interval $m vs $e") }
        // The spec is 8 ms; sample-accurate onsets should do far better.
        assertTrue(measured.zip(expected).maxOf { (m, e) -> abs(m - e) } < 0.001)
    }

    @Test
    fun loudnessAndSnrTrackImpactEnergy() {
        assertTrue(events.first().peakAmplitudeDb > events.last().peakAmplitudeDb)
        events.forEach { assertTrue(it.snrDb > 20f, "SNR ${it.snrDb}") }
        events.forEach { assertTrue(it.peakAmplitudeDb in -20f..0f, "peak ${it.peakAmplitudeDb}") }
    }

    @ParameterizedTest
    @ValueSource(ints = [1, 64, 480, 4096, 1_000_000])
    fun resultIsIndependentOfChunkSize(chunk: Int) {
        assertEquals(events, AcousticBounceDetector.detectAll(wav.samples, chunkSize = chunk))
    }

    @Test
    fun constantCaptureLatencyCancelsInIntervals() {
        val pad = FloatArray((0.037 * wav.sampleRate).toInt()) { 0f }
        val delayed = AcousticBounceDetector.detectAll(pad + wav.samples)
        assertEquals(events.size, delayed.size)
        AcousticBounceDetector.intervals(delayed).zip(AcousticBounceDetector.intervals(events))
            .forEach { (a, b) -> assertEquals(b, a, 1e-4) }
    }

    @Test
    fun feedsTheSolverEndToEnd() {
        val r = BouncePhysicsSolver().solve(BounceInput(impactTimesSec = events.map { it.timestampSec }))
        assertEquals(0.78, r.restitutionE!!, 0.02)
        assertTrue(r.confidenceScore >= 0.9)
    }

    @Test
    fun echoesInsideRefractoryWindowDoNotDoubleTrigger() {
        val s = Scene(1.5).noise(-50.0, 1)
        for (t in listOf(0.3, 0.8)) {
            s.click(t, 0.5).click(t + 0.025, 0.2).click(t + 0.060, 0.12)
        }
        val ev = AcousticBounceDetector.detectAll(s.samples)
        assertEquals(2, ev.size, ev.map { it.timestampSec }.toString())
    }

    @Test
    fun fastLegitimateBouncesBeyondRefractoryAreKept() {
        val s = Scene(1.0).noise(-50.0, 2).click(0.3, 0.4).click(0.42, 0.3).click(0.52, 0.25)
        assertEquals(3, AcousticBounceDetector.detectAll(s.samples).size)
    }

    @Test
    fun loudVoiceIsRejectedByTheHighPass() {
        val s = Scene(2.0).noise(-50.0, 3)
            .voiceBurst(140.0, 0.5, 0.2, 0.7)
            .voiceBurst(220.0, 0.6, 0.9, 1.3)
            .voiceBurst(110.0, 0.7, 1.4, 1.9)
        assertEquals(0, AcousticBounceDetector.detectAll(s.samples).size)
    }

    @Test
    fun mainsHumIsRejected() {
        val s = Scene(2.0).noise(-50.0, 4).tone(50.0, 0.4).tone(100.0, 0.2).tone(60.0, 0.3, 1.0, 2.0)
        assertEquals(0, AcousticBounceDetector.detectAll(s.samples).size)
    }

    @Test
    fun clickStillFoundOverLoudHum() {
        val s = Scene(1.0).noise(-50.0, 5).tone(50.0, 0.4).click(0.5, 0.3)
        val ev = AcousticBounceDetector.detectAll(s.samples)
        assertEquals(1, ev.size)
        assertEquals(0.5, ev.single().timestampSec, 0.002)
    }

    @Test
    fun silenceEmptyAndGarbageInputAreSafe() {
        assertTrue(AcousticBounceDetector.detectAll(FloatArray(0)).isEmpty())
        assertTrue(AcousticBounceDetector.detectAll(FloatArray(48_000)).isEmpty())
        val garbage = FloatArray(48_000) { if (it % 3 == 0) Float.NaN else 0f }
        assertTrue(AcousticBounceDetector.detectAll(garbage).isEmpty())
    }

    @Test
    fun clippedInputIsClampedNotRejected() {
        val s = Scene(1.0).noise(-50.0, 6)
        s.click(0.5, 3.0) // overdriven far beyond full scale
        val ev = AcousticBounceDetector.detectAll(s.samples)
        assertEquals(1, ev.size)
        assertTrue(ev.single().peakAmplitudeDb <= 0.0f)
    }

    @Test
    fun resetStartsAFreshStream() {
        val d = AcousticBounceDetector()
        val first = d.process(wav.samples) + d.flush()
        d.reset()
        val second = d.process(wav.samples) + d.flush()
        assertEquals(first, second)
        assertEquals(wav.samples.size.toLong(), d.samplesConsumed)
    }

    @Test
    fun randomBounceTrains_property() {
        val rng = Random(11)
        repeat(12) { case ->
            // Ranges keep every interval > 0.15 s, clear of the 90 ms refractory window.
            val e = 0.7 + rng.nextDouble() * 0.2
            val drop = 0.5 + rng.nextDouble() * 0.7
            val times = AudioTestSupport.bounceTrain(e, drop, n = 5)
            val s = Scene(times.last() + 0.3).noise(-40.0 - rng.nextDouble() * 10, case.toLong()).tone(50.0, 0.05)
            times.forEachIndexed { k, t -> s.click(t, 0.5 * Math.pow(e, k.toDouble())).click(t + 0.02, 0.1) }
            val ev = AcousticBounceDetector.detectAll(s.samples)
            val tag = "case=$case e=$e drop=$drop"
            assertEquals(5, ev.size, tag)
            val dt = AcousticBounceDetector.intervals(ev)
            val dtTrue = times.zipWithNext { a, b -> b - a }
            dt.zip(dtTrue).forEach { (m, x) -> assertTrue(abs(m - x) < 0.008, "$tag $m vs $x") }
        }
    }
}
