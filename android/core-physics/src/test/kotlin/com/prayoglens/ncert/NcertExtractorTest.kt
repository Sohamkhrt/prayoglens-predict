package com.prayoglens.ncert

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import kotlin.math.abs
import kotlin.math.max

class NcertExtractorTest {
    private val solver = NcertSolver()

    @TestFactory
    fun theRuleReaderTurnsCorpusTextIntoTheSameAnswersAsTheClosedForm(): List<DynamicTest> =
        NcertCorpus.cases.filter { it.extractable }.map { c ->
            DynamicTest.dynamicTest(c.id) {
                val spec = NcertTextExtractor.extract(c.text)
                assertNotNull(spec, "${c.id}: nothing extracted")
                spec!!
                assertEquals(c.topic, spec.topic, c.id)
                val out = solver.solve(spec)
                assertTrue(out is NcertSolveOutcome.Solved, "${c.id}: $out (givens ${spec.givens}, unknowns ${spec.unknowns})")
                out as NcertSolveOutcome.Solved
                for ((k, want) in c.answers) {
                    val got = out.solution.answer(k)
                    if (got == null && k !in spec.unknowns) continue // extractor chose a narrower target
                    assertTrue(got != null && abs(got - want) <= 0.005 * max(abs(want), 1e-9), "${c.id}: $k = $got, expected $want (givens ${spec.givens})")
                }
            }
        }

    @Test
    fun ocrConfidenceScalesTheReadConfidence() {
        val text = NcertCorpus.case("kin_car_accel").text
        val sharp = NcertTextExtractor.extract(text, 1.0)!!
        val blurry = NcertTextExtractor.extract(text, 0.4)!!
        assertTrue(sharp.confidence >= 0.8, "sharp ${sharp.confidence}")
        assertEquals(sharp.confidence * 0.4, blurry.confidence, 1e-9)
        assertTrue(blurry.confidence < NcertSolverBridge.ABSTAIN_BELOW, "a blurry photo must lead to the retake prompt")
    }

    @Test
    fun unrelatedOrTooShortTextReadsAsNothing() {
        assertNull(NcertTextExtractor.extract("hello"))
        assertNull(NcertTextExtractor.extract("Write an essay about the French Revolution in 500 words."))
    }
}
