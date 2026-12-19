package com.prayoglens.ncert

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.double
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/** `fixtures/ncert_questions.json`: the NCERT Class 9-12 corpus shared with the web sandbox tests. */
object NcertCorpus {
    data class Case(
        val id: String,
        val classLevel: Int,
        val topic: NcertTopic,
        val text: String,
        val givens: Map<String, Double>,
        val unknowns: List<String>,
        val answers: Map<String, Double>,
        val extractable: Boolean,
    ) {
        fun spec(confidence: Double = 0.9) = ExtractedProblemSpec(
            topic, givens.map { Given(it.key, it.value) }, unknowns, NcertSolver.defaultDiagram(topic), confidence, text, source = "vlm",
        )
    }

    val cases: List<Case> by lazy {
        val dir = File(requireNotNull(System.getProperty("prayog.fixtures")) { "prayog.fixtures not set" })
        val root = Json.parseToJsonElement(File(dir, "ncert_questions.json").readText()).jsonObject
        root.getValue("questions").jsonArray.map { el ->
            val o = el.jsonObject
            fun map(key: String) = (o.getValue(key) as JsonObject).mapValues { it.value.jsonPrimitive.double }
            Case(
                id = o.getValue("id").jsonPrimitive.content,
                classLevel = o.getValue("classLevel").jsonPrimitive.int,
                topic = NcertTopic.valueOf(o.getValue("topic").jsonPrimitive.content),
                text = o.getValue("text").jsonPrimitive.content,
                givens = map("givens"),
                unknowns = o.getValue("unknowns").jsonArray.map { it.jsonPrimitive.content },
                answers = map("answers"),
                extractable = o.getValue("extractable").jsonPrimitive.boolean,
            )
        }
    }

    fun case(id: String) = cases.first { it.id == id }
}
