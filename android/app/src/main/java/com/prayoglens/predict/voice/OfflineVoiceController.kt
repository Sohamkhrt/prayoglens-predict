package com.prayoglens.predict.voice

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import androidx.core.content.ContextCompat
import com.prayoglens.slm.CoachLanguage
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import java.util.Locale

/** Which voices to try for each coach language, in order. English prefers India, then US. */
object VoicePlanner {
    fun ttsCandidates(language: CoachLanguage): List<Locale> = when (language) {
        CoachLanguage.ENGLISH -> listOf(Locale.forLanguageTag("en-IN"), Locale.forLanguageTag("en-US"))
        CoachLanguage.HINDI -> listOf(Locale.forLanguageTag("hi-IN"))
    }

    fun recognizerTag(language: CoachLanguage): String = if (language == CoachLanguage.HINDI) "hi-IN" else "en-IN"

    fun pick(language: CoachLanguage, hasOfflineVoice: (Locale) -> Boolean): Locale? =
        ttsCandidates(language).firstOrNull(hasOfflineVoice)

    /** `SpeechRecognizer` errors that mean "no offline pack for this language": fall back to typing. */
    fun isMissingPack(error: Int): Boolean = error in setOf(
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT, SpeechRecognizer.ERROR_SERVER,
        ERROR_LANGUAGE_NOT_SUPPORTED, ERROR_LANGUAGE_UNAVAILABLE, SpeechRecognizer.ERROR_CLIENT,
    )

    const val ERROR_LANGUAGE_NOT_SUPPORTED = 12
    const val ERROR_LANGUAGE_UNAVAILABLE = 13
}

/** Result of a speak request. */
sealed interface SpeakResult {
    data object Started : SpeakResult
    /** No offline voice for the language: show the text instead. */
    data class Unavailable(val reason: String) : SpeakResult
}

/**
 * Offline-first voice for the coach. Text-to-speech only uses voices that do not need the network;
 * speech recognition asks for offline mode (`EXTRA_PREFER_OFFLINE`, and the on-device recognizer
 * on Android 13+). When a pack is missing the caller gets [SpeakResult.Unavailable] or
 * `onUnavailable` and shows its text input instead; nothing here ever blocks the lesson.
 *
 * Only speak text that came out of the guardrail (a `CoachReply`).
 */
class OfflineVoiceController(private val context: Context) {

    private val _speaking = MutableStateFlow(false)
    val speaking: StateFlow<Boolean> = _speaking.asStateFlow()

    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingSpeak: (() -> Unit)? = null
    private var recognizer: SpeechRecognizer? = null

    // -------- speaking

    fun speak(text: String, language: CoachLanguage, onResult: (SpeakResult) -> Unit) {
        val run = {
            val engine = tts!!
            val locale = VoicePlanner.pick(language) { hasOfflineVoice(engine, it) }
            if (locale == null) {
                onResult(SpeakResult.Unavailable("No offline ${if (language == CoachLanguage.HINDI) "Hindi" else "English"} voice is installed. You can read the coaching text instead."))
            } else {
                engine.language = locale
                engine.voices.firstOrNull { it.locale == locale && !it.isNetworkConnectionRequired }?.let { engine.voice = it }
                engine.speak(text, TextToSpeech.QUEUE_FLUSH, null, "coach")
                onResult(SpeakResult.Started)
            }
        }
        if (ttsReady) run() else {
            pendingSpeak = run
            if (tts == null) tts = TextToSpeech(context) { status ->
                ttsReady = status == TextToSpeech.SUCCESS
                if (ttsReady) {
                    tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                        override fun onStart(utteranceId: String?) { _speaking.value = true }
                        override fun onDone(utteranceId: String?) { _speaking.value = false }
                        @Deprecated("Deprecated in Java") override fun onError(utteranceId: String?) { _speaking.value = false }
                    })
                    pendingSpeak?.invoke()
                } else {
                    onResult(SpeakResult.Unavailable("Text-to-speech isn't available on this device. You can read the coaching text instead."))
                }
                pendingSpeak = null
            }
        }
    }

    private fun hasOfflineVoice(engine: TextToSpeech, locale: Locale): Boolean {
        val avail = engine.isLanguageAvailable(locale)
        if (avail < TextToSpeech.LANG_AVAILABLE) return false
        val voices = runCatching { engine.voices }.getOrNull().orEmpty()
        return voices.any { it.locale == locale && !it.isNetworkConnectionRequired }
    }

    fun stopSpeaking() {
        tts?.stop()
        _speaking.value = false
    }

    // -------- listening

    /** Call on the main thread. [onUnavailable] gets a student-friendly reason; show the text box then. */
    fun listen(
        language: CoachLanguage,
        onPartial: (String) -> Unit,
        onResult: (String) -> Unit,
        onUnavailable: (String) -> Unit,
    ) {
        if (ContextCompat.checkSelfPermission(context, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            onUnavailable("Voice answers need microphone access. You can type your answer instead.")
            return
        }
        stopListening()
        val onDevice = Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(context)
        if (!onDevice && !SpeechRecognizer.isRecognitionAvailable(context)) {
            onUnavailable("Speech recognition isn't available on this phone. You can type your answer instead.")
            return
        }
        val r = if (onDevice) SpeechRecognizer.createOnDeviceSpeechRecognizer(context) else SpeechRecognizer.createSpeechRecognizer(context)
        recognizer = r
        r.setRecognitionListener(object : RecognitionListener {
            override fun onResults(results: Bundle) {
                val text = results.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull().orEmpty()
                stopListening()
                if (text.isBlank()) onUnavailable("I didn't catch that. You can try again or type your answer.") else onResult(text)
            }
            override fun onPartialResults(partialResults: Bundle) {
                partialResults.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull()?.let(onPartial)
            }
            override fun onError(error: Int) {
                stopListening()
                onUnavailable(
                    if (VoicePlanner.isMissingPack(error)) "The offline ${if (language == CoachLanguage.HINDI) "Hindi" else "English"} speech pack isn't installed. You can type your answer instead."
                    else "I didn't catch that. You can try again or type your answer.",
                )
            }
            override fun onReadyForSpeech(params: Bundle?) = Unit
            override fun onBeginningOfSpeech() = Unit
            override fun onRmsChanged(rmsdB: Float) = Unit
            override fun onBufferReceived(buffer: ByteArray?) = Unit
            override fun onEndOfSpeech() = Unit
            override fun onEvent(eventType: Int, params: Bundle?) = Unit
        })
        r.startListening(
            Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
                putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
                putExtra(RecognizerIntent.EXTRA_LANGUAGE, VoicePlanner.recognizerTag(language))
                putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
                putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            },
        )
    }

    fun stopListening() {
        recognizer?.run { runCatching { stopListening() }; destroy() }
        recognizer = null
    }

    fun shutdown() {
        stopListening()
        tts?.run { stop(); shutdown() }
        tts = null
        ttsReady = false
        _speaking.value = false
    }
}
