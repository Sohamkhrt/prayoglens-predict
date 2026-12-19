package com.prayoglens.slm

/** Language the coach speaks and writes. Voice packs follow this (en-IN / en-US, hi-IN). */
enum class CoachLanguage(val tag: String) { ENGLISH("en"), HINDI("hi") }

/** Which coach produced the words on screen. Shown to the student as an honest badge. */
enum class CoachMode(val badge: String) {
    ON_DEVICE_MODEL("On-device AI coach"),
    GROUNDED_TEMPLATE("Grounded template coach"),
}

/** Why the grounded template coach answered instead of the model. */
enum class FallbackReason(val note: String) {
    NONE(""),
    MODEL_NOT_INSTALLED("model file not installed yet"),
    THERMAL_CRITICAL("phone is too hot for the model"),
    LOW_MEMORY("this phone's memory is kept for the measurements"),
    MODEL_ERROR("model could not answer"),
    NUMBER_CHECK_FAILED("a number did not match the measurements"),
    TONE_CHECK_FAILED("wording did not meet the shame-free rules"),
    LOW_CONFIDENCE("measurement too uncertain to quote numbers"),
}

/** What a coach engine is asked to say. [system] sets the rules, [user] carries the grounded facts. */
data class SlmPrompt(val system: String, val user: String, val language: CoachLanguage)

data class SlmLoadReport(val loadTimeMs: Long)

/**
 * One finished generation. [tokensPerSecond] is the engine's own decode rate when it reports one
 * ([tokensExact] true), otherwise null: the app never invents a speed.
 */
data class SlmGeneration(
    val text: String,
    val elapsedMs: Long,
    val tokenCount: Int?,
    val tokensPerSecond: Double?,
    val tokensExact: Boolean,
)

/** What the session shows and speaks. */
data class CoachReply(
    val text: String,
    val mode: CoachMode,
    val reason: FallbackReason,
    val language: CoachLanguage,
    val generationMs: Long,
    val loadTimeMs: Long?,
    val tokensPerSecond: Double?,
) {
    /** "On-device AI coach" or "Grounded template coach — model file not installed yet". */
    val badge: String get() = if (reason == FallbackReason.NONE) mode.badge else "${mode.badge} — ${reason.note}"
}
