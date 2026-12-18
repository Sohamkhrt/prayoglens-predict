package com.prayoglens.slm

import com.prayoglens.contracts.SocraticPromptPayload

/**
 * Builds the model's instructions from the grounded payload. The model gets the exact numbers it
 * may speak and a skeleton to paraphrase; it never receives raw measurements to compute with.
 */
object SlmPromptBuilder {
    const val MAX_WORDS = 90

    fun build(payload: SocraticPromptPayload, language: CoachLanguage): SlmPrompt {
        val lang = when (language) {
            CoachLanguage.ENGLISH -> "English"
            CoachLanguage.HINDI -> "Hindi (Devanagari script, but write numbers with digits 0-9 exactly as given)"
        }
        val system = buildString {
            appendLine("You are a warm, curious physics coach for a school student. Reply in $lang.")
            appendLine("Rules:")
            payload.toneRules.forEach { appendLine("- $it") }
            appendLine("- Never say the student failed or was wrong. Call the gap \"Intuition vs. Nature\".")
            appendLine("- Use ONLY the numbers listed under FACTS, copied exactly as written. Never calculate, estimate or add other numbers.")
            appendLine("- At most $MAX_WORDS words. Explain what nature did, then ask the two questions, then give the next step.")
        }
        val user = buildString {
            appendLine("FACTS (the only numbers you may say):")
            if (payload.facts.isEmpty()) appendLine("- none: do not say any numbers") else payload.facts.forEach { appendLine("- ${it.key}: ${it.display}") }
            appendLine()
            appendLine("WHAT HAPPENED: ${payload.observation}")
            payload.socraticQuestions.forEachIndexed { i, q -> appendLine("QUESTION ${i + 1}: $q") }
            appendLine("NEXT STEP: ${payload.nextStep}")
            appendLine()
            append("Write the coaching message now.")
        }
        return SlmPrompt(system, user, language)
    }
}
