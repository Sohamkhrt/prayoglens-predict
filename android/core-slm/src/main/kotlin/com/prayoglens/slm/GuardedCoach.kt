package com.prayoglens.slm

import com.prayoglens.contracts.SocraticPromptPayload
import kotlinx.coroutines.CancellationException

/**
 * Chooses and verifies the coach for one session.
 *
 * Order of checks: low confidence → template; no model file → template; phone too hot → template
 * (and the model is released); otherwise the model answers and [NumericHallucinationGuardrail]
 * inspects every number and phrase before anything is shown or spoken. Any failure substitutes the
 * grounded template, labelled honestly in [CoachReply.badge].
 *
 * @param model the on-device engine, or null when no model file is installed.
 */
class GuardedCoach(
    private val model: SlmEngine?,
    private val template: GroundedDeterministicCoach = GroundedDeterministicCoach(),
    private val thermal: ThermalGate = ThermalGate { false },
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
        val engine = model ?: return fallback(FallbackReason.MODEL_NOT_INSTALLED, "no model file")
        if (thermal.isCritical()) {
            engine.close()
            return fallback(FallbackReason.THERMAL_CRITICAL, "thermal status critical")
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
