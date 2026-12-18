package com.prayoglens.audio

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.MediaRecorder
import com.prayoglens.contracts.AcousticImpactEvent
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn

/**
 * Live microphone → [AcousticBounceDetector] at 48 kHz mono 16-bit.
 *
 * Collecting [impacts] opens the microphone; cancelling the collector stops and releases it
 * (the `finally` block runs on cancellation). Timestamps are seconds since capture started.
 *
 * Prefers the UNPROCESSED source (no AGC/noise suppression that would smear click onsets) and
 * falls back to VOICE_RECOGNITION, then MIC.
 */
class LiveAudioCaptureEngine(
    private val context: Context,
    private val config: DetectorConfig = DetectorConfig(),
) {

    fun hasPermission(): Boolean =
        context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED

    /** Cold flow of detected impacts. Throws [SecurityException] if RECORD_AUDIO is not granted. */
    fun impacts(): Flow<AcousticImpactEvent> = flow {
        if (!hasPermission()) throw SecurityException("RECORD_AUDIO permission not granted")
        val record = openRecord()
        val detector = AcousticBounceDetector(config)
        val chunk = config.sampleRate / 100 // 10 ms reads keep detection latency low
        val shorts = ShortArray(chunk)
        val floats = FloatArray(chunk)
        try {
            record.startRecording()
            while (true) {
                currentCoroutineContext().ensureActive()
                val read = record.read(shorts, 0, shorts.size)
                if (read < 0) throw IllegalStateException("AudioRecord read failed with code $read")
                for (i in 0 until read) floats[i] = shorts[i] / 32768f
                for (event in detector.process(floats, 0, read)) emit(event)
            }
        } finally {
            if (record.recordingState == AudioRecord.RECORDSTATE_RECORDING) record.stop()
            record.release()
        }
    }.flowOn(Dispatchers.IO)

    @SuppressLint("MissingPermission") // checked in impacts() before this is called
    private fun openRecord(): AudioRecord {
        val minBuf = AudioRecord.getMinBufferSize(config.sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        require(minBuf > 0) { "48 kHz mono PCM16 capture is not supported on this device (code $minBuf)" }
        val bufferBytes = maxOf(minBuf * 2, config.sampleRate / 5 * 2) // ≥ 200 ms
        val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val unprocessed = audioManager.getProperty(AudioManager.PROPERTY_SUPPORT_AUDIO_SOURCE_UNPROCESSED) == "true"
        val sources = buildList {
            if (unprocessed) add(MediaRecorder.AudioSource.UNPROCESSED)
            add(MediaRecorder.AudioSource.VOICE_RECOGNITION)
            add(MediaRecorder.AudioSource.MIC)
        }
        for (source in sources) {
            val record = AudioRecord(source, config.sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufferBytes)
            if (record.state == AudioRecord.STATE_INITIALIZED) return record
            record.release()
        }
        throw IllegalStateException("Could not open the microphone at ${config.sampleRate} Hz")
    }
}
