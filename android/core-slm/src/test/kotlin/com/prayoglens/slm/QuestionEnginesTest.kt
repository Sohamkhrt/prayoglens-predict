package com.prayoglens.slm

import com.prayoglens.ncert.NcertTopic
import com.prayoglens.ncert.QuestionSolveRequest
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class QuestionEnginesTest {
    private val goodJson = """```json
{"topic":"PROJECTILE","givens":[{"name":"u","value":20},{"name":"theta","value":45}],"unknowns":["R"],"diagramType":"PROJECTILE_ARC","confidence":0.9,"claimedAnswers":{"R":40.8}}
```"""
    private val req = QuestionSolveRequest(ocrText = "A ball is thrown with a speed of 20 m/s at an angle of 45° above the horizontal. Find the range.")

    @Test
    fun compactLlmParsesItsJsonIntoASpec() = runBlocking {
        val fake = ScriptedEngine(goodJson)
        val r = CompactLlmQuestionEngine(fake).extract(req, null)
        assertEquals(NcertTopic.PROJECTILE, r.spec!!.topic)
        assertEquals("compact-llm", r.spec!!.source)
        assertEquals(40.8, r.spec!!.claimedAnswers["R"])
        assertTrue("NCERT" in fake.prompts.single().system && "Do NOT solve" in fake.prompts.single().system)
        assertTrue("20 m/s" in fake.prompts.single().user)
    }

    @Test
    fun compactLlmGarbageIsAFailureNotACrash() = runBlocking {
        val r = CompactLlmQuestionEngine(ScriptedEngine("I think the answer is 40.8 metres")).extract(req, null)
        assertNull(r.spec)
        assertTrue(r.failure!!.contains("no JSON"))
        assertEquals("I think the answer is 40.8 metres", r.rawText)
    }

    @Test
    fun vlmThrowingFallsThroughToCompactThenRules() = runBlocking {
        val vlm = object : VisionQuestionEngine {
            var closed = false
            override val tier = ReaderTier.VLM
            override val isLoaded = false
            override suspend fun load(): SlmLoadReport = throw IllegalStateException("out of memory while mapping weights")
            override suspend fun extract(request: QuestionSolveRequest, imageBytes: ByteArray?) = error("never reached")
            override fun close() { closed = true }
        }
        val compactFake = ScriptedEngine("not json at all")
        val telemetry = InMemoryCoachTelemetry()
        val chain = QuestionReaderChain(listOf({ vlm }, { CompactLlmQuestionEngine(compactFake) }, { RulesQuestionEngine() }), telemetry)
        val out = chain.read(req, byteArrayOf(1, 2, 3))
        assertEquals(ReaderTier.OCR_RULES, out.result.tier)
        assertEquals(NcertTopic.PROJECTILE, out.result.spec!!.topic)
        assertEquals(listOf(ReaderTier.VLM, ReaderTier.OCR_COMPACT_LLM, ReaderTier.OCR_RULES), out.attempts.map { it.tier })
        assertTrue(vlm.closed, "a reader is closed as soon as it is done")
        assertEquals(1, compactFake.closed)
        assertEquals(2, telemetry.fallbacks.size)
    }

    @Test
    fun chainStopsAtTheFirstUsableReader() = runBlocking {
        val compactFake = ScriptedEngine(goodJson)
        var rulesBuilt = false
        val chain = QuestionReaderChain(listOf({ CompactLlmQuestionEngine(compactFake) }, { rulesBuilt = true; RulesQuestionEngine() }))
        val out = chain.read(req, null)
        assertEquals(ReaderTier.OCR_COMPACT_LLM, out.result.tier)
        assertEquals(false, rulesBuilt)
        assertEquals(1, compactFake.loads)
    }

    @Test
    fun rulesReaderReportsHonestlyWhenItCannotRead() = runBlocking {
        val r = RulesQuestionEngine().extract(QuestionSolveRequest(ocrText = "blurry smudge"), null)
        assertNull(r.spec)
        assertNotNull(r.failure)
    }

    @Test
    fun vlmEngineHasNoModelUntilLoadedAndSafeToClose() = runBlocking {
        val e = LiteRtVlmEngine(File("/nonexistent/ncert-vlm.litertlm"), null)
        assertEquals(false, e.isLoaded)
        e.close()
        val err = runCatching { e.load() }.exceptionOrNull()
        assertTrue(err is IllegalArgumentException, err.toString())
    }
}
