package com.prayoglens.slm

import com.prayoglens.textbook.QuestionParser
import com.prayoglens.textbook.TextbookSolver
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

/**
 * Scan-a-question reuses the lab's coach: the solution's numbers become grounded facts, so the
 * template coach always passes the ±2% guardrail and a model that invents a number is replaced.
 */
class ScannedQuestionCoachTest {

    private val readyQuestions: List<Pair<String, String>> by lazy {
        val dir = File(requireNotNull(System.getProperty("prayog.fixtures")))
        Json.parseToJsonElement(File(dir, "textbook_questions.json").readText()).jsonObject.getValue("questions").jsonArray
            .map { it.jsonObject }
            .filter { it.getValue("status").jsonPrimitive.content == "READY" }
            .map { it.getValue("id").jsonPrimitive.content to it.getValue("text").jsonPrimitive.content }
    }

    private class ScriptedModel(private val reply: (String) -> String) : SlmEngine {
        override val kind = CoachMode.ON_DEVICE_MODEL
        override var isLoaded = false
        var lastPrompt: SlmPrompt? = null
        override suspend fun load(): SlmLoadReport { isLoaded = true; return SlmLoadReport(5) }
        override suspend fun generate(prompt: SlmPrompt, onChunk: (String) -> Unit): SlmGeneration {
            lastPrompt = prompt
            val text = reply(prompt.user)
            return SlmGeneration(text, 10, null, null, false)
        }
        override fun resetConversation() = Unit
        override fun close() { isLoaded = false }
    }

    @Test
    fun templateCoachTextPassesTheGuardrailForEveryScannedQuestion() {
        val guardrail = NumericHallucinationGuardrail()
        for ((id, text) in readyQuestions) {
            val payload = TextbookSolver().solve(QuestionParser.parse(text))!!.payload
            val reply = GroundedDeterministicCoach().coach(payload, CoachLanguage.ENGLISH)
            val verdict = guardrail.check(reply.text, payload)
            assertTrue(verdict.passed, "$id: ${verdict.violations} in '${reply.text}'")
        }
    }

    @Test
    fun modelThatQuotesTheSolutionIsShownAndOneThatInventsANumberIsReplaced() = runBlocking {
        val payload = TextbookSolver().solve(QuestionParser.parse(readyQuestions.first { it.first == "bounce_height_third" }.second))!!.payload
        val h3 = payload.facts.first { it.key == "heightAfterN" }.display

        val honest = ScriptedModel { "Each bounce keeps 64% of the height, so after three bounces the ball reaches $h3. Why a fraction, not a fixed step?" }
        val good = GuardedCoach(model = honest).coach(payload, CoachLanguage.ENGLISH)
        assertEquals(CoachMode.ON_DEVICE_MODEL, good.mode, good.badge)
        assertTrue(honest.lastPrompt!!.user.contains(h3), "the model is given the solver's answer, never asked to compute it")

        val inventive = ScriptedModel { "After three bounces the ball reaches 0.71 m." }
        val blocked = GuardedCoach(model = inventive).coach(payload, CoachLanguage.ENGLISH)
        assertEquals(CoachMode.GROUNDED_TEMPLATE, blocked.mode)
        assertEquals(FallbackReason.NUMBER_CHECK_FAILED, blocked.reason)
        assertTrue(blocked.text.startsWith("Intuition says"))
    }
}
