package com.prayoglens.predict.ui.anim

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.prayoglens.ncert.AnimationSceneSpec
import com.prayoglens.ncert.StepCaption

/**
 * Clock and transport for [QuestionAnimationPlayer]. It holds no Android objects, so the scrub,
 * speed, pause and caption logic is unit-tested on the JVM.
 *
 * Time only moves in [advance], which the player calls from `withFrameNanos`. A frame that arrives
 * late (a hitch, a dropped frame) is clamped to [MAX_STEP_MS], so the animation slows for a moment
 * instead of jumping, and a long pause never skips ahead.
 *
 * Narration sync: when a voice is speaking the current caption, the clock holds at the end of that
 * caption until the voice is done, so the picture never runs ahead of the words.
 */
class AnimationPlayerState(val scene: AnimationSceneSpec, autoplay: Boolean = true) {
    var positionMs by mutableLongStateOf(0L)
        private set
    var playing by mutableStateOf(autoplay)
        private set
    var speed by mutableFloatStateOf(1f)
        private set
    var captionIndex by mutableIntStateOf(0)
        private set

    private var lastFrameNanos = -1L
    private var fractionMs = 0.0

    val finished: Boolean get() = positionMs >= scene.timingMs
    val caption: StepCaption? get() = scene.captions.getOrNull(captionIndex)
    val progress: Float get() = positionMs.toFloat() / scene.timingMs

    fun play() {
        if (finished) seekTo(0)
        playing = true
        lastFrameNanos = -1L
    }

    fun pause() { playing = false; lastFrameNanos = -1L }

    fun toggle() = if (playing) pause() else play()

    fun changeSpeed(value: Float) { speed = value.coerceIn(0.25f, 2f) }

    /** Half speed and normal speed are the two the UI offers. */
    fun toggleSpeed() = changeSpeed(if (speed < 1f) 1f else 0.5f)

    fun restart() { seekTo(0); play() }

    fun seekTo(ms: Long) {
        positionMs = ms.coerceIn(0L, scene.timingMs)
        fractionMs = 0.0
        lastFrameNanos = -1L
        updateCaption()
    }

    fun seekToFraction(f: Float) = seekTo((f.coerceIn(0f, 1f) * scene.timingMs).toLong())

    /**
     * Moves the clock to [frameTimeNanos] (from `withFrameNanos`). Returns true when the caption
     * changed, so the host can start narrating it.
     */
    fun advance(frameTimeNanos: Long, narrationBusy: Boolean = false): Boolean {
        if (!playing) { lastFrameNanos = -1L; return false }
        val prev = lastFrameNanos
        lastFrameNanos = frameTimeNanos
        if (prev < 0) return false
        val dtMs = ((frameTimeNanos - prev) / 1_000_000.0).coerceIn(0.0, MAX_STEP_MS)
        var target = positionMs + fractionMs + dtMs * speed
        val cap = caption
        if (narrationBusy && cap != null && target >= cap.toMs && cap.stepIndex < scene.captions.lastIndex) {
            target = (cap.toMs - 1).toDouble().coerceAtLeast(positionMs.toDouble()) // hold until the voice finishes
        }
        if (target >= scene.timingMs) {
            positionMs = scene.timingMs; fractionMs = 0.0; playing = false; lastFrameNanos = -1L
        } else {
            positionMs = target.toLong(); fractionMs = target - positionMs
        }
        return updateCaption()
    }

    private fun updateCaption(): Boolean {
        val idx = scene.captions.indexOfLast { positionMs >= it.fromMs }.coerceAtLeast(0)
        val changed = idx != captionIndex
        captionIndex = idx
        return changed
    }

    companion object { const val MAX_STEP_MS = 64.0 }
}
