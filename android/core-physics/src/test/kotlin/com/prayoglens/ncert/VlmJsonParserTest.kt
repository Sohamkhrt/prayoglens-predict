package com.prayoglens.ncert

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class VlmJsonParserTest {
    private fun ok(raw: String) = VlmJsonParser.parse(raw) as VlmParseResult.Ok
    private fun failed(raw: String) = (VlmJsonParser.parse(raw) as VlmParseResult.Failed).reason

    @Test
    fun parsesCleanJson() {
        val r = ok("""{"topic":"PROJECTILE","givens":[{"name":"u","value":20,"unit":"m/s"},{"name":"theta","value":30}],"unknowns":["R"],"diagramType":"PROJECTILE_ARC","confidence":0.92,"claimedAnswers":{"R":35.3}}""")
        assertEquals(NcertTopic.PROJECTILE, r.spec.topic)
        assertEquals(20.0, r.spec.given("u"))
        assertEquals(30.0, r.spec.given("theta"))
        assertEquals(listOf("R"), r.spec.unknowns)
        assertEquals(0.92, r.spec.confidence, 1e-9)
        assertEquals(35.3, r.spec.claimedAnswers["R"])
        assertEquals("vlm", r.spec.source)
    }

    @Test
    fun toleratesCodeFencesProseAndTrailingText() {
        val raw = "Sure! Here is the JSON:\n```json\n{\"topic\": \"free fall\", \"givens\": {\"h\": \"19.6\"}, \"unknowns\": [\"t\"], \"confidence\": 0.8}\n```\nHope that helps {not json}"
        val r = ok(raw)
        assertEquals(NcertTopic.FREE_FALL, r.spec.topic)
        assertEquals(19.6, r.spec.given("h"))
        assertTrue(r.warnings.any { "diagramType" in it })
        assertEquals(DiagramType.FREE_FALL, r.spec.diagramType)
    }

    @Test
    fun bracesInsideStringsDoNotBreakExtraction() {
        val r = ok("""noise {"topic":"VECTORS","question":"find {R} of A and B","givens":{"A":3,"B":4,"angle":90},"unknowns":["R"],"confidence":1}""")
        assertEquals("find {R} of A and B", r.spec.questionText)
    }

    @Test
    fun usesTopicAliasesDropsUnknownSymbolsAndClampsConfidence() {
        val r = ok("""{"topic":"shm","givens":[{"name":"L","value":1},{"name":"banana","value":3}],"unknowns":["T","zzz"],"confidence":7}""")
        assertEquals(NcertTopic.SHM_PENDULUM, r.spec.topic)
        assertEquals(1.0, r.spec.confidence, 0.0)
        assertEquals(1, r.spec.givens.size)
        assertEquals(listOf("T"), r.spec.unknowns)
        assertEquals(2, r.warnings.count { "dropped" in it })
    }

    @Test
    fun rejectsOutputsItCannotTrust() {
        assertTrue("no JSON" in failed("I cannot read this image."))
        assertTrue("invalid JSON" in failed("{\"topic\": }"))
        assertTrue("unknown topic" in failed("""{"topic":"astrology","givens":[],"confidence":1}"""))
        assertTrue("missing topic" in failed("""{"givens":[]}"""))
        assertTrue("missing givens" in failed("""{"topic":"PROJECTILE"}"""))
        assertTrue("no numeric value" in failed("""{"topic":"PROJECTILE","givens":[{"name":"u","value":"fast"}]}"""))
    }

    @Test
    fun missingConfidenceDefaultsToUncertain() {
        assertEquals(0.5, ok("""{"topic":"VECTORS","givens":{"A":1,"B":1}}""").spec.confidence, 0.0)
    }
}
