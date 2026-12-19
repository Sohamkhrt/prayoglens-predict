package com.prayoglens.ncert

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.math.BigDecimal
import java.math.MathContext

/**
 * Writes `web-sandbox/src/data/ncert_golden.json`: for every corpus question the solver's answers and
 * step text plus a digest of the animation scene (timing, bounds, captions, five sampled frames).
 * The TypeScript port must reproduce it (web-sandbox/tests/ncertParity.test.ts), so the phone and the
 * web sandbox always explain a question the same way.
 *
 * Regenerate after any solver or scene change: `./gradlew :core-physics:test -PwriteGolden`.
 * Without the flag this test fails when the committed file is stale.
 */
class NcertGoldenExportTest {
    private val outFile = File(requireNotNull(System.getProperty("prayog.golden")), "ncert_golden.json")
    private val write = System.getProperty("prayog.golden.write") == "true"
    private val solver = NcertSolver()

    /** Seven significant digits: enough to catch a wrong formula, immune to last-bit differences between runtimes. */
    private fun r(v: Double): JsonElement = JsonPrimitive(if (v == 0.0 || !v.isFinite()) v else BigDecimal(v).round(MathContext(7)).toDouble())

    private fun digest(c: NcertCorpus.Case): JsonElement {
        val out = solver.solve(c.spec()) as NcertSolveOutcome.Solved
        val s = out.solution
        val sc = out.scene
        return buildJsonObject {
            put("id", c.id)
            put("check", s.solverCheckPassed)
            put("finalAnswer", s.finalAnswer)
            put("answers", buildJsonArray { s.answers.forEach { a -> add(buildJsonObject { put("key", a.key); put("value", r(a.value)); put("display", a.display) }) } })
            put("steps", buildJsonArray { s.steps.forEach { st -> add(buildJsonObject { put("title", st.title); put("formula", st.formula); put("working", st.working) }) } })
            put("assumptions", buildJsonArray { s.assumptions.forEach { add(JsonPrimitive(it)) } })
            put("scene", buildJsonObject {
                put("timingMs", sc.timingMs)
                put("keyframes", sc.keyframes.size)
                put("bounds", buildJsonArray { listOf(sc.cameraBounds.minX, sc.cameraBounds.minY, sc.cameraBounds.maxX, sc.cameraBounds.maxY).forEach { add(r(it)) } })
                put("captions", buildJsonArray { sc.captions.forEach { add(buildJsonObject { put("fromMs", it.fromMs); put("toMs", it.toMs); put("text", it.text) }) } })
                put("labels", buildJsonArray { sc.labels.forEach { add(buildJsonObject { put("text", it.text); put("fromMs", it.fromMs); put("toMs", it.toMs) }) } })
                put("frames", buildJsonArray {
                    listOf(0, 30, 60, 90, 120).forEach { i ->
                        val k = sc.keyframes[i]
                        add(buildJsonObject {
                            put("tMs", k.tMs)
                            put("bodies", buildJsonArray { k.bodies.forEach { b -> add(buildJsonObject { put("id", b.id); put("x", r(b.x)); put("y", r(b.y)) }) } })
                            put("vectors", buildJsonArray { k.vectors.forEach { v -> add(buildJsonObject { put("id", v.id); put("dx", r(v.dx)); put("dy", r(v.dy)) }) } })
                        })
                    }
                })
            })
        }
    }

    @Test
    fun ncertGoldenFileMatchesTheKotlinSolver() {
        val doc = buildJsonObject {
            put("schemaVersion", NCERT_SCHEMA_VERSION)
            put("cases", JsonArray(NcertCorpus.cases.map { digest(it) }))
        }
        val text = Json { prettyPrint = true }.encodeToString(JsonElement.serializer(), doc) + "\n"
        if (write) {
            outFile.writeText(text)
        } else {
            assertTrue(outFile.exists(), "${outFile.path} is missing: run ./gradlew :core-physics:test -PwriteGolden")
            assertEquals(text.trim(), outFile.readText().trim(), "ncert_golden.json is stale: run ./gradlew :core-physics:test -PwriteGolden")
        }
    }
}
