package com.prayoglens.audio

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack

/**
 * Plays [CurveSonifier] output through a static stereo float [AudioTrack].
 * One player holds at most one track; [release] must be called when the screen goes away.
 */
class CurveSonifierPlayer {

    private var track: AudioTrack? = null

    val isPlaying: Boolean get() = track?.playState == AudioTrack.PLAYSTATE_PLAYING

    /** Replaces any current playback with [interleavedStereo] at [sampleRate]. */
    fun play(interleavedStereo: FloatArray, sampleRate: Int) {
        require(interleavedStereo.isNotEmpty() && interleavedStereo.size % 2 == 0) { "Expected interleaved stereo frames" }
        release()
        val bytes = interleavedStereo.size * Float.SIZE_BYTES
        val t = AudioTrack.Builder()
            .setAudioAttributes(
                AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                    .build(),
            )
            .setAudioFormat(
                AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                    .build(),
            )
            .setTransferMode(AudioTrack.MODE_STATIC)
            .setBufferSizeInBytes(bytes)
            .build()
        check(t.state != AudioTrack.STATE_UNINITIALIZED) { "AudioTrack could not be created" }
        val written = t.write(interleavedStereo, 0, interleavedStereo.size, AudioTrack.WRITE_BLOCKING)
        check(written == interleavedStereo.size) { "AudioTrack accepted $written of ${interleavedStereo.size} samples" }
        t.play()
        track = t
    }

    fun stop() {
        val t = track ?: return
        if (t.playState == AudioTrack.PLAYSTATE_PLAYING) t.stop()
    }

    fun release() {
        stop()
        track?.release()
        track = null
    }
}
