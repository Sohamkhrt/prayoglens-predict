package com.prayoglens.slm

import com.prayoglens.contracts.SocraticPromptPayload
import kotlinx.coroutines.CancellationException

/**
 * Chooses and verifies the coach for one session.
 *
 * Order of checks: low confidence → template; no model (no file, or skipped at startup on a low-RAM
 * phone) → template; phone too hot → template (and the model is released); not enough free memory
 * to load it right now → template (the model is never loaded); otherwise the model answers and [NumericHallucinationGuardrail]
 * inspects every number and phrase before anything is shown or spoken. Any failure substitutes the
 * grounded template, labelled honestly in [CoachReply.badge].
 *
 * @param model the on-device engine, or null when there is none to use.
 * @param noModelReason why [model] is null: [FallbackReason.MODEL_NOT_INSTALLED] or
 *   [FallbackReason.LOW_MEMORY] (see [SlmMemoryPolicy.atStartup]).
 * @param memory checked before every load; a non-null answer keeps the model unloaded.
 */
class GuardedCoach(
    private val model: SlmEngine?,
    private val template: GroundedDeterministicCoach = GroundedDeterministicCoach(),
    private val thermal: ThermalGate = ThermalGate { false },
    private val memory: MemoryGate = MemoryGate { null },
    private val noModelReason: FallbackReason = FallbackReason.MODEL_NOT_INSTALLED,
    private val guardrail: NumericHallucinationGuardrail = NumericHallucinationGuardrail(),
    private val telemetry: CoachTelemetry = InMemoryCoachTelemetry(),
    private val clockMs: () -> Long = System::currentTimeMillis,
) {
    suspend fun coach(
        payload: SocraticPromptPayload,
        language: CoachLanguage,
        onProgress: (chunks: Int) -> Unit = {},
    ): CoachReply {
        fun fallback(reason: FallbackReason, detail: String): CoachReply {
            telemetry.onFallback(reason, detail)
            return template.coach(payload, language).copy(reason = reason)
        }

        if (payload.facts.isEmpty() && payload.confidenceScore < 0.5) {
            return fallback(FallbackReason.LOW_CONFIDENCE, "abstained payload")
        }
        val engine = model ?: return fallback(
            noModelReason,
            if (noModelReason == FallbackReason.MODEL_NOT_INSTALLED) "no model file" else "model skipped at startup",
        )
        if (thermal.isCritical()) {
            engine.close()
            return fallback(FallbackReason.THERMAL_CRITICAL, "thermal status critical")
        }
        if (!engine.isLoaded) {
            memory.blockReason()?.let { return fallback(FallbackReason.LOW_MEMORY, it) }
        }

        val start = clockMs()
        val generation: SlmGeneration
        val loadMs: Long?
        try {
            loadMs = if (engine.isLoaded) null else engine.load().loadTimeMs
            var chunks = 0
            generation = engine.generate(SlmPromptBuilder.build(payload, language)) { chunks++; onProgress(chunks) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return fallback(FallbackReason.MODEL_ERROR, "${e::class.simpleName}: ${e.message}")
        }
        val text = generation.text.trim()
        if (text.isEmpty()) return fallback(FallbackReason.MODEL_ERROR, "empty output")

        val verdict = guardrail.check(text, payload)
        if (!verdict.passed) {
            telemetry.onGuardrailCatch(GuardrailCatch(verdict.reason, verdict.violations, text))
            return fallback(verdict.reason, "blocked: ${verdict.violations.joinToString()}")
        }
        return CoachReply(
            text = text,
            mode = CoachMode.ON_DEVICE_MODEL,
            reason = FallbackReason.NONE,
            language = language,
            generationMs = clockMs() - start,
            loadTimeMs = loadMs,
            tokensPerSecond = generation.tokensPerSecond,
        )
    }

    /** Retest: drop the kv-cache but keep the weights loaded. */
    fun releaseKvCache() { model?.resetConversation() }

    /** Leaving the session: unload everything. */
    fun close() { model?.close() }
}
