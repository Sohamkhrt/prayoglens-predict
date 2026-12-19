package com.prayoglens.slm

import com.prayoglens.contracts.GroundedFact
import com.prayoglens.ncert.AnimationSceneSpec
import com.prayoglens.ncert.NcertTopic
import com.prayoglens.ncert.VerifiedSolution
import kotlinx.coroutines.CancellationException

/** Facts and sentences the guardrail may let through for one solved question. */
object NcertGrounding {
    fun facts(s: VerifiedSolution): List<GroundedFact> =
        (s.givens + s.answers).distinctBy { it.key }.map { GroundedFact(it.key, it.value, it.unit, it.display) }

    /** The solver's own worked lines: any number the solver wrote is allowed, nothing else is. */
    fun groundedText(s: VerifiedSolution): List<String> =
        s.steps.map { it.working } + s.finalAnswer + s.givens.map { it.display }

    /** One line of plain-language intuition per topic. It contains no numbers on purpose. */
    fun idea(topic: NcertTopic): String = when (topic) {
        NcertTopic.KINEMATICS_1D -> "With steady acceleration, speed changes by the same amount every second, so distance grows faster and faster."
        NcertTopic.FREE_FALL -> "Gravity pulls everything down at the same rate, so the falling object speeds up by the same amount every second."
        NcertTopic.PROJECTILE -> "Sideways motion never speeds up or slows down, while gravity bends the up-and-down motion into a curve."
        NcertTopic.SHM_PENDULUM -> "For small swings the time of one swing depends on the length and on gravity, not on how far it swings."
        NcertTopic.WORK_ENERGY -> "Work moves energy from one form to another, so height, speed and force are linked through energy."
        NcertTopic.CIRCULAR_MOTION -> "The speed may stay the same, but the direction keeps changing, so something must keep pulling the object toward the centre."
        NcertTopic.OPTICS_MIRROR -> "A mirror sends parallel rays through its focus, and where rays meet is where the image forms."
        NcertTopic.OPTICS_LENS -> "A lens bends parallel rays to its focus, and where bent rays meet is where the image forms."
        NcertTopic.VECTORS -> "Vectors add tip to tail, so the angle between them decides how much of each one helps the other."
    }
}

data class NcertExplanation(val text: String, val mode: CoachMode, val reason: FallbackReason, val language: CoachLanguage) {
    val badge: String get() = if (reason == FallbackReason.NONE) mode.badge else "${mode.badge} — ${reason.note}"
}

/**
 * Explains a [VerifiedSolution] in words. The grounded template is always available; an installed
 * model may paraphrase it, but every number it writes must match the solver's numbers within ±2%
 * ([NumericHallucinationGuardrail], CLAUDE.md rule 2) or the template is used instead.
 */
class NcertExplainer(
    private val model: SlmEngine?,
    private val guardrail: NumericHallucinationGuardrail = NumericHallucinationGuardrail(),
    private val thermal: ThermalGate = ThermalGate { false },
    private val telemetry: CoachTelemetry = InMemoryCoachTelemetry(),
) {
    fun template(s: VerifiedSolution): String = buildString {
        append(NcertGrounding.idea(s.topic)).append(' ')
        append("Nature gives ").append(s.finalAnswer).append(". ")
        if (s.disagreements.isNotEmpty()) append("My first reading of the numbers differed a little, so I worked it out again carefully. ")
        append("Intuition vs. Nature: try changing one number in the question and predict what happens to the answer before you check.")
    }

    suspend fun explain(s: VerifiedSolution, language: CoachLanguage = CoachLanguage.ENGLISH): NcertExplanation {
        val base = template(s)
        fun fallback(reason: FallbackReason, detail: String): NcertExplanation {
            telemetry.onFallback(reason, detail)
            return NcertExplanation(base, CoachMode.GROUNDED_TEMPLATE, reason, language)
        }
        val engine = model ?: return fallback(FallbackReason.MODEL_NOT_INSTALLED, "no model file")
        if (thermal.isCritical()) { engine.close(); return fallback(FallbackReason.THERMAL_CRITICAL, "thermal status critical") }
        val text = try {
            if (!engine.isLoaded) engine.load()
            engine.generate(prompt(s, base, language)).text.trim()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            return fallback(FallbackReason.MODEL_ERROR, "${e::class.simpleName}: ${e.message}")
        }
        if (text.isEmpty()) return fallback(FallbackReason.MODEL_ERROR, "empty output")
        val verdict = guardrail.check(text, NcertGrounding.facts(s), NcertGrounding.groundedText(s) + base)
        if (!verdict.passed) {
            telemetry.onGuardrailCatch(GuardrailCatch(verdict.reason, verdict.violations, text))
            return fallback(verdict.reason, "blocked: ${verdict.violations.joinToString()}")
        }
        return NcertExplanation(text, CoachMode.ON_DEVICE_MODEL, FallbackReason.NONE, language)
    }

    private fun prompt(s: VerifiedSolution, base: String, language: CoachLanguage): SlmPrompt {
        val lang = if (language == CoachLanguage.HINDI) "Hindi (Devanagari script, numbers as digits 0-9 exactly as given)" else "English"
        val system = "You are a warm physics coach. Reply in $lang. Never say the student failed or was wrong. " +
            "Use ONLY the numbers under FACTS, copied exactly. Never calculate or add other numbers. At most 80 words."
        val user = buildString {
            appendLine("FACTS:")
            NcertGrounding.facts(s).forEach { appendLine("- ${it.key}: ${it.display}") }
            appendLine("ANSWER: ${s.finalAnswer}")
            appendLine("IDEA: ${NcertGrounding.idea(s.topic)}")
            append("Rewrite this in your own friendly words: $base")
        }
        return SlmPrompt(system, user, language)
    }
}

/** Runs the guardrail over everything the animation will show or speak. */
object NcertSceneAudit {
    data class Finding(val where: String, val text: String, val offending: List<String>)

    fun audit(scene: AnimationSceneSpec, s: VerifiedSolution, guardrail: NumericHallucinationGuardrail = NumericHallucinationGuardrail()): List<Finding> {
        val facts = NcertGrounding.facts(s)
        val grounded = NcertGrounding.groundedText(s)
        val out = mutableListOf<Finding>()
        scene.captions.forEach { c ->
            val v = guardrail.check(c.text, facts, grounded)
            if (!v.passed) out += Finding("caption ${c.stepIndex}", c.text, v.violations)
        }
        scene.labels.forEach { l ->
            val v = guardrail.check(l.text, facts, grounded)
            if (!v.passed) out += Finding("label", l.text, v.violations)
        }
        return out
    }
}
