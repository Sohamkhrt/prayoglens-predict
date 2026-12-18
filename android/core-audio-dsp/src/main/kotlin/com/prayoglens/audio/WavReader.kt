package com.prayoglens.audio

import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Decoded PCM audio, samples in −1..1, mono (multi-channel input is averaged). */
class PcmAudio(val sampleRate: Int, val samples: FloatArray) {
    val durationSec: Double get() = samples.size.toDouble() / sampleRate
}

/**
 * Minimal RIFF/WAVE reader for 16-bit PCM. Used by tests and by Demo Replay Mode to feed the
 * bundled fixture through the exact same detector as the live microphone.
 */
object WavReader {

    fun read(file: File): PcmAudio = read(file.readBytes())

    fun read(bytes: ByteArray): PcmAudio {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.LITTLE_ENDIAN)
        require(bytes.size >= 12 && tag(bytes, 0) == "RIFF" && tag(bytes, 8) == "WAVE") { "Not a RIFF/WAVE file" }
        var pos = 12
        var channels = 0
        var sampleRate = 0
        var bits = 0
        var format = 0
        var dataStart = -1
        var dataLen = 0
        while (pos + 8 <= bytes.size) {
            val id = tag(bytes, pos)
            val len = buf.getInt(pos + 4)
            require(len >= 0) { "Corrupt chunk length" }
            val body = pos + 8
            when (id) {
                "fmt " -> {
                    format = buf.getShort(body).toInt() and 0xFFFF
                    channels = buf.getShort(body + 2).toInt() and 0xFFFF
                    sampleRate = buf.getInt(body + 4)
                    bits = buf.getShort(body + 14).toInt() and 0xFFFF
                }
                "data" -> {
                    dataStart = body
                    dataLen = minOf(len, bytes.size - body)
                }
            }
            pos = body + len + (len and 1)
        }
        require(format == 1 && bits == 16) { "Only 16-bit PCM WAV is supported (format=$format, bits=$bits)" }
        require(channels >= 1 && sampleRate > 0 && dataStart >= 0) { "Missing fmt or data chunk" }
        val frames = dataLen / (2 * channels)
        val out = FloatArray(frames)
        for (f in 0 until frames) {
            var acc = 0.0
            for (c in 0 until channels) acc += buf.getShort(dataStart + 2 * (f * channels + c)) / 32768.0
            out[f] = (acc / channels).toFloat()
        }
        return PcmAudio(sampleRate, out)
    }

    private fun tag(b: ByteArray, at: Int) = String(b, at, 4, Charsets.US_ASCII)
}
