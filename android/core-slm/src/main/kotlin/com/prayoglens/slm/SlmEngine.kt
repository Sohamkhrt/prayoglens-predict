package com.prayoglens.slm

/**
 * Anything that can turn a [SlmPrompt] into coaching words (CLAUDE.md rule 4: the SLM always sits
 * behind this interface with an instant deterministic fallback).
 *
 * Memory contract (rule 3): [load] runs only after vision is released; [resetConversation] drops
 * the kv-cache while keeping weights (Retest); [close] unloads everything.
 */
interface SlmEngine : AutoCloseable {
    val kind: CoachMode
    val isLoaded: Boolean

    /** Idempotent. Throws on a model that cannot be opened. */
    suspend fun load(): SlmLoadReport

    /** Streams chunk text to [onChunk] as it is produced, returns the full text with speed stats. */
    suspend fun generate(prompt: SlmPrompt, onChunk: (String) -> Unit = {}): SlmGeneration

    /** Releases the conversation / kv-cache; the next [generate] starts fresh. */
    fun resetConversation()

    override fun close()
}

/** Reports whether the phone is too hot to run the model. */
fun interface ThermalGate {
    fun isCritical(): Boolean
}

/** Where guardrail catches and fallbacks are recorded (Logcat in the app, memory in tests). */
interface CoachTelemetry {
    fun onGuardrailCatch(catch: GuardrailCatch)
    fun onFallback(reason: FallbackReason, detail: String)
}

data class GuardrailCatch(
    val reason: FallbackReason,
    /** The offending number literals or phrases, as the model wrote them. */
    val offending: List<String>,
    val modelText: String,
)

class InMemoryCoachTelemetry : CoachTelemetry {
    val catches = mutableListOf<GuardrailCatch>()
    val fallbacks = mutableListOf<Pair<FallbackReason, String>>()
    override fun onGuardrailCatch(catch: GuardrailCatch) { catches += catch }
    override fun onFallback(reason: FallbackReason, detail: String) { fallbacks += reason to detail }
}
