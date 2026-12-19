package com.prayoglens.textbook

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import java.io.File

/** `fixtures/textbook_questions.json`: the question corpus shared with the web sandbox tests. */
object TextbookCorpus {
    data class Case(
        val id: String,
        val text: String,
        val experiment: String?,
        val status: String,
        val knowns: Map<String, Double>,
        val goals: List<String>,
        val answers: Map<String, Double>,
    )

    val cases: List<Case> by lazy {
        val dir = File(requireNotNull(System.getProperty("prayog.fixtures")) { "prayog.fixtures not set" })
        val root = Json.parseToJsonElement(File(dir, "textbook_questions.json").readText()).jsonObject
        root.getValue("questions").jsonArray.map { el ->
            val o = el.jsonObject
            fun map(key: String) = (o.getValue(key) as JsonObject).mapValues { it.value.jsonPrimitive.double }
            Case(
                id = o.getValue("id").jsonPrimitive.content,
                text = o.getValue("text").jsonPrimitive.content,
                experiment = o.getValue("experiment").let { if (it is JsonNull) null else it.jsonPrimitive.content },
                status = o.getValue("status").jsonPrimitive.content,
                knowns = map("knowns"),
                goals = o.getValue("goals").jsonArray.map { it.jsonPrimitive.content },
                answers = map("answers"),
            )
        }
    }

    fun case(id: String) = cases.first { it.id == id }
}
