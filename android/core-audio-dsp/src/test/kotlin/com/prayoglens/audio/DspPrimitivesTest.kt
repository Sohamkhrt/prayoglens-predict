package com.prayoglens.audio

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.sin
import kotlin.math.sqrt

class DspPrimitivesTest {

    @Test
    fun wavFixtureDecodes() {
        val wav = AudioTestSupport.wav
        assertEquals(48_000, wav.sampleRate)
        assertEquals(2.9, wav.durationSec, 1e-9)
        assertTrue(wav.samples.all { it in -1f..1f })
    }

    @Test
    fun stereoWavIsDownmixedAndBadFilesRejected() {
        val frames = 4
        val bb = ByteBuffer.allocate(44 + frames * 4).order(ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()).putInt(36 + frames * 4).put("WAVE".toByteArray())
        bb.put("fmt ".toByteArray()).putInt(16).putShort(1).putShort(2).putInt(8000).putInt(8000 * 4).putShort(4).putShort(16)
        bb.put("data".toByteArray()).putInt(frames * 4)
        repeat(frames) { bb.putShort(16384).putShort(0) }
        val pcm = WavReader.read(bb.array())
        assertEquals(8000, pcm.sampleRate)
        assertEquals(frames, pcm.samples.size)
        pcm.samples.forEach { assertEquals(0.25f, it, 1e-6f) }
        assertThrows(IllegalArgumentException::class.java) { WavReader.read(ByteArray(20)) }
    }

    @Test
    fun highPassKeepsClicksAndKillsHum() {
        fun gainDb(hz: Double): Double {
            val a = Biquad.highPass(600.0, 48_000)
            val b = Biquad.highPass(600.0, 48_000)
            var inE = 0.0
            var outE = 0.0
            for (i in 0 until 48_000) {
                val x = sin(2 * PI * hz * i / 48_000)
                val y = b.process(a.process(x))
                if (i > 4800) { inE += x * x; outE += y * y }
            }
            return 10 * log10(outE / inE)
        }
        assertTrue(gainDb(50.0) < -60.0, "50 Hz ${gainDb(50.0)} dB")
        assertTrue(gainDb(200.0) < -30.0, "200 Hz ${gainDb(200.0)} dB")
        assertTrue(abs(gainDb(3000.0)) < 0.5, "3 kHz ${gainDb(3000.0)} dB")
    }

    @Test
    fun fftFindsAPureToneInItsBin() {
        val fft = Fft(256)
        val bin = 20
        val frame = DoubleArray(256) { sin(2 * PI * bin * it / 256) }
        val mags = DoubleArray(129)
        fft.magnitudes(frame, mags)
        assertEquals(bin, mags.indices.maxBy { mags[it] })
        // Hann-windowed unit sine: peak magnitude N/4.
        assertEquals(64.0, mags[bin], 1e-6)
        assertTrue(sqrt(mags.filterIndexed { i, _ -> abs(i - bin) > 2 }.sumOf { it * it }) < 1e-6)
    }
}
