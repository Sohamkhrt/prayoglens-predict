package com.prayoglens.ncert

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.contentOrNull

sealed interface VlmParseResult {
    data class Ok(val spec: ExtractedProblemSpec, val warnings: List<String>) : VlmParseResult
    data class Failed(val reason: String) : VlmParseResult
}

/**
 * Turns whatever a small vision-language model wrote into an [ExtractedProblemSpec]. Small models
 * wrap JSON in prose or code fences, quote numbers, and invent topic names, so the parser is tolerant
 * about shape but strict about meaning: unknown symbols are dropped (with a warning), non-finite
 * numbers fail the parse, and confidence is clamped to 0..1.
 */
object VlmJsonParser {
    private val json = Json { ignoreUnknownKeys = true; isLenient = true }

    private val TOPIC_ALIASES = mapOf(
        "kinematics" to NcertTopic.KINEMATICS_1D, "kinematics_1d" to NcertTopic.KINEMATICS_1D, "motion" to NcertTopic.KINEMATICS_1D,
        "suvat" to NcertTopic.KINEMATICS_1D, "freefall" to NcertTopic.FREE_FALL, "free_fall" to NcertTopic.FREE_FALL,
        "projectile" to NcertTopic.PROJECTILE, "projectile_motion" to NcertTopic.PROJECTILE,
        "shm" to NcertTopic.SHM_PENDULUM, "pendulum" to NcertTopic.SHM_PENDULUM, "shm_pendulum" to NcertTopic.SHM_PENDULUM,
        "work_energy" to NcertTopic.WORK_ENERGY, "work" to NcertTopic.WORK_ENERGY, "energy" to NcertTopic.WORK_ENERGY,
        "circular" to NcertTopic.CIRCULAR_MOTION, "circular_motion" to NcertTopic.CIRCULAR_MOTION,
        "mirror" to NcertTopic.OPTICS_MIRROR, "optics_mirror" to NcertTopic.OPTICS_MIRROR,
        "lens" to NcertTopic.OPTICS_LENS, "optics_lens" to NcertTopic.OPTICS_LENS,
        "vectors" to NcertTopic.VECTORS, "vector" to NcertTopic.VECTORS,
    )

    fun parse(raw: String): VlmParseResult {
        val body = extractJsonObject(raw) ?: return VlmParseResult.Failed("no JSON object in model output")
        val root = try {
            json.parseToJsonElement(body) as? JsonObject ?: return VlmParseResult.Failed("JSON root is not an object")
        } catch (e: Exception) {
            return VlmParseResult.Failed("invalid JSON: ${e.message?.take(80)}")
        }
        val warnings = mutableListOf<String>()

        val topicKey = (root["topic"] as? JsonPrimitive)?.contentOrNull?.trim()?.uppercase()?.replace(' ', '_')?.replace('-', '_')
            ?: return VlmParseResult.Failed("missing topic")
        val topic = NcertTopic.entries.firstOrNull { it.name == topicKey }
            ?: TOPIC_ALIASES[topicKey.lowercase()]
            ?: return VlmParseResult.Failed("unknown topic '$topicKey'")

        val allowed = NcertSolver.symbolsFor(topic)
        val givens = mutableListOf<Given>()
        when (val g = root["givens"]) {
            is JsonArray -> g.forEach { el ->
                val o = el as? JsonObject ?: return@forEach
                val name = (o["name"] as? JsonPrimitive)?.contentOrNull?.trim() ?: return@forEach
                val v = number(o["value"]) ?: return VlmParseResult.Failed("given '$name' has no numeric value")
                if (!v.isFinite()) return VlmParseResult.Failed("given '$name' is not finite")
                val canon = allowed.firstOrNull { it.equals(name, true) }
                if (canon == null) { warnings += "dropped unknown symbol '$name'"; return@forEach }
                givens += Given(canon, v, (o["unit"] as? JsonPrimitive)?.contentOrNull.orEmpty())
            }
            is JsonObject -> g.forEach { (name, el) ->
                val v = number(el) ?: return VlmParseResult.Failed("given '$name' has no numeric value")
                val canon = allowed.firstOrNull { it.equals(name, true) }
                if (canon == null) { warnings += "dropped unknown symbol '$name'"; return@forEach }
                givens += Given(canon, v)
            }
            else -> return VlmParseResult.Failed("missing givens")
        }

        val unknowns = (root["unknowns"] as? JsonArray)?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
            ?.mapNotNull { u -> allowed.firstOrNull { it.equals(u, true) } ?: NcertSolver.outputsFor(topic).firstOrNull { it.equals(u, true) }.also { if (it == null) warnings += "dropped unknown target '$u'" } }
            ?: emptyList()

        val diagram = (root["diagramType"] as? JsonPrimitive)?.contentOrNull?.trim()?.uppercase()
            ?.let { d -> DiagramType.entries.firstOrNull { it.name == d } }
            ?: NcertSolver.defaultDiagram(topic).also { warnings += "diagramType missing, using default" }

        val confidence = (number(root["confidence"]) ?: 0.5).coerceIn(0.0, 1.0)

        val claimed = mutableMapOf<String, Double>()
        (root["claimedAnswers"] as? JsonObject)?.forEach { (k, v) -> number(v)?.takeIf { it.isFinite() }?.let { claimed[k] = it } }

        return VlmParseResult.Ok(
            ExtractedProblemSpec(topic, givens, unknowns, diagram, confidence, (root["question"] as? JsonPrimitive)?.contentOrNull.orEmpty(), claimed, "vlm"),
            warnings,
        )
    }

    private fun number(el: JsonElement?): Double? {
        val p = el as? JsonPrimitive ?: return null
        return p.doubleOrNull ?: p.contentOrNull?.trim()?.replace(",", "")?.toDoubleOrNull()
    }

    /** First balanced `{...}` in [raw], ignoring braces inside strings. Handles ``` fences and chatty prefixes. */
    internal fun extractJsonObject(raw: String): String? {
        val start = raw.indexOf('{')
        if (start < 0) return null
        var depth = 0
        var inString = false
        var escaped = false
        for (i in start until raw.length) {
            val c = raw[i]
            if (inString) {
                if (escaped) escaped = false else if (c == '\\') escaped = true else if (c == '"') inString = false
                continue
            }
            when (c) {
                '"' -> inString = true
                '{' -> depth++
                '}' -> { depth--; if (depth == 0) return raw.substring(start, i + 1) }
            }
        }
        return null
    }
}
