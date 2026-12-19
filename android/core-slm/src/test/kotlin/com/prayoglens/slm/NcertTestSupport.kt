package com.prayoglens.slm

import com.prayoglens.ncert.DiagramType
import com.prayoglens.ncert.ExtractedProblemSpec
import com.prayoglens.ncert.Given
import com.prayoglens.ncert.NcertSolveOutcome
import com.prayoglens.ncert.NcertSolver
import com.prayoglens.ncert.NcertTopic
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/** Scripted [SlmEngine] for tests: returns [reply] (or throws [error]). */
class ScriptedEngine(var reply: String = "", var error: Exception? = null, override var isLoaded: Boolean = false) : SlmEngine {
    override val kind = CoachMode.ON_DEVICE_MODEL
    var closed = 0
    var loads = 0
    var prompts = mutableListOf<SlmPrompt>()
    override suspend fun load(): SlmLoadReport { loads++; isLoaded = true; return SlmLoadReport(5) }
    override suspend fun generate(prompt: SlmPrompt, onChunk: (String) -> Unit): SlmGeneration {
        prompts += prompt
        error?.let { throw it }
        onChunk(reply)
        return SlmGeneration(reply, 10, null, null, false)
    }
    override fun resetConversation() = Unit
    override fun close() { closed++; isLoaded = false }
}

/** Reads fixtures/ncert_questions.json (shared with :core-physics and the web tests). */
object NcertFixtures {
    data class Q(val id: String, val topic: NcertTopic, val text: String, val givens: Map<String, Double>, val unknowns: List<String>, val extractable: Boolean) {
        fun spec(confidence: Double = 0.9) = ExtractedProblemSpec(topic, givens.map { Given(it.key, it.value) }, unknowns, NcertSolver.defaultDiagram(topic), confidence, text, source = "vlm")
    }

    val all: List<Q> by lazy {
        val dir = File(requireNotNull(System.getProperty("prayog.fixtures")))
        Json.parseToJsonElement(File(dir, "ncert_questions.json").readText()).jsonObject.getValue("questions").jsonArray.map { e ->
            val o = e.jsonObject
            Q(
                o.getValue("id").jsonPrimitive.content, NcertTopic.valueOf(o.getValue("topic").jsonPrimitive.content), o.getValue("text").jsonPrimitive.content,
                o.getValue("givens").jsonObject.mapValues { it.value.jsonPrimitive.double }, o.getValue("unknowns").jsonArray.map { it.jsonPrimitive.content },
                o.getValue("extractable").jsonPrimitive.content.toBoolean(),
            )
        }
    }

    fun solved(id: String) = NcertSolver().solve(all.first { it.id == id }.spec()) as NcertSolveOutcome.Solved
}
