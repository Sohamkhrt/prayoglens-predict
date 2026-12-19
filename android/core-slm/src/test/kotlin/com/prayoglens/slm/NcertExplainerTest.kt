package com.prayoglens.slm

import com.prayoglens.ncert.AnimationSceneSpec
import com.prayoglens.ncert.StepCaption
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory

class NcertExplainerTest {
    private val solved = NcertFixtures.solved("proj_30") // R = 141 m, T = 4.08 s, H = 20.4 m

    @Test
    fun withoutAModelTheGroundedTemplateAnswersAndPassesItsOwnGuardrail() = runBlocking {
        val t = InMemoryCoachTelemetry()
        val e = NcertExplainer(null, telemetry = t).explain(solved.solution)
        assertEquals(CoachMode.GROUNDED_TEMPLATE, e.mode)
        assertEquals(FallbackReason.MODEL_NOT_INSTALLED, e.reason)
        assertTrue(solved.solution.finalAnswer in e.text)
        assertTrue(NumericHallucinationGuardrail().check(e.text, NcertGrounding.facts(solved.solution), NcertGrounding.groundedText(solved.solution)).passed)
        assertFalse(NumericHallucinationGuardrail.bannedPhrases(e.text).isNotEmpty())
    }

    @Test
    fun aModelParaphraseWithTheSolversNumbersIsAccepted() = runBlocking {
        val r = solved.solution.answer("R")!!
        val text = "Nature says the ball lands about ${"%.1f".format(r)} m away; the sideways speed never changes. What would a steeper angle do?"
        val e = NcertExplainer(ScriptedEngine(text)).explain(solved.solution)
        assertEquals(CoachMode.ON_DEVICE_MODEL, e.mode)
        assertEquals(FallbackReason.NONE, e.reason)
    }

    @Test
    fun aModelThatInventsANumberIsCaughtAndTheTemplateIsUsed() = runBlocking {
        val t = InMemoryCoachTelemetry()
        val e = NcertExplainer(ScriptedEngine("The ball travels 95 m before landing."), telemetry = t).explain(solved.solution)
        assertEquals(CoachMode.GROUNDED_TEMPLATE, e.mode)
        assertEquals(FallbackReason.NUMBER_CHECK_FAILED, e.reason)
        assertEquals(listOf("95"), t.catches.single().offending)
        assertTrue(solved.solution.finalAnswer in e.text)
    }

    @Test
    fun aSlightlyOffNumberOutsideTwoPercentIsStillCaught() = runBlocking {
        val r = solved.solution.answer("R")!!
        val e = NcertExplainer(ScriptedEngine("It lands ${"%.1f".format(r * 1.05)} m away.")).explain(solved.solution)
        assertEquals(FallbackReason.NUMBER_CHECK_FAILED, e.reason)
    }

    @Test
    fun shameFulWordsAreCaught() = runBlocking {
        val e = NcertExplainer(ScriptedEngine("You failed to see that gravity matters.")).explain(solved.solution)
        assertEquals(FallbackReason.TONE_CHECK_FAILED, e.reason)
    }

    @Test
    fun hotPhoneAndModelErrorsFallBackWithoutThrowing() = runBlocking {
        val hot = ScriptedEngine("fine")
        assertEquals(FallbackReason.THERMAL_CRITICAL, NcertExplainer(hot, thermal = ThermalGate { true }).explain(solved.solution).reason)
        assertEquals(1, hot.closed)
        assertEquals(FallbackReason.MODEL_ERROR, NcertExplainer(ScriptedEngine(error = IllegalStateException("boom"))).explain(solved.solution).reason)
    }

    @TestFactory
    fun everyCaptionAndLabelOfEveryCorpusSceneSurvivesTheGuardrail(): List<DynamicTest> =
        NcertFixtures.all.map { q ->
            DynamicTest.dynamicTest(q.id) {
                val s = NcertFixtures.solved(q.id)
                assertEquals(emptyList<NcertSceneAudit.Finding>(), NcertSceneAudit.audit(s.scene, s.solution), q.id)
            }
        }

    @Test
    fun aTamperedCaptionIsRejectedByTheSceneAudit() {
        val bad = solved.scene.copy(captions = solved.scene.captions + StepCaption(0, 10, "Answer: R = 999 m", 99))
        val findings = NcertSceneAudit.audit(bad, solved.solution)
        assertEquals(1, findings.size)
        assertEquals(listOf("999"), findings.single().offending)
        assertTrue(AnimationSceneSpec::class.simpleName != null)
    }
}
