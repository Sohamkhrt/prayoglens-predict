package com.prayoglens.physics

import com.prayoglens.contracts.ContractJson
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.MisconceptionCode
import com.prayoglens.contracts.PhysicsResult
import com.prayoglens.contracts.SocraticPromptPayload
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SocraticPayloadTest {

    private val bounce: PhysicsResult by lazy { BouncePhysicsSolver().solve(TestSupport.bounceVisionInput()) }
    private val pendulum: PhysicsResult by lazy { PendulumPhysicsSolver().solve(TestSupport.pendulumInput(TestSupport.pendulumLarge)) }

    /** Every code on its natural experiment, so each template is rendered at least once. */
    private fun allPayloads(): List<SocraticPromptPayload> = MisconceptionCode.entries.map { code ->
        val base = when (code) {
            MisconceptionCode.LARGE_ANGLE_SHM_BREAKDOWN, MisconceptionCode.UNDAMPED_IDEAL_EXPECTATION -> pendulum
            else -> bounce
        }
        SocraticPayloadBuilder.build(base.copy(misconceptionCode = code))
    } + SocraticPayloadBuilder.build(pendulum.copy(misconceptionCode = MisconceptionCode.ACCURATE_INTUITION))

    private fun text(p: SocraticPromptPayload) = (listOf(p.headline, p.observation, p.nextStep) + p.socraticQuestions).joinToString(" ")

    @Test
    fun everyTemplateIsShameFree() {
        val banned = Regex("\\b(wrong|fail(ed|ure)?|incorrect|mistake|bad|stupid|silly)\\b", RegexOption.IGNORE_CASE)
        for (p in allPayloads()) {
            assertEquals("Your Intuition vs. Nature", p.headline)
            assertTrue(banned.find(text(p)) == null, "${p.misconceptionCode}: ${text(p)}")
            assertTrue(p.socraticQuestions.all { it.trim().endsWith("?") })
        }
    }

    @Test
    fun everyNumberSpokenIsAGroundedFact() {
        val number = Regex("\\d+(?:\\.\\d+)?")
        for (p in allPayloads()) {
            val allowed = p.facts.flatMap { f -> number.findAll(f.display).map { it.value }.toList() }.toSet()
            val spoken = number.findAll(text(p)).map { it.value }.toList()
            assertTrue(spoken.all { it in allowed }, "${p.misconceptionCode}: spoken=$spoken allowed=$allowed")
        }
    }

    @Test
    fun factsComeStraightFromThePhysicsResult() {
        val facts = SocraticPayloadBuilder.factsOf(bounce).associateBy { it.key }
        assertEquals(bounce.restitutionE!!, facts.getValue("restitutionE").value, 0.0)
        assertEquals(bounce.energyLossPct!!, facts.getValue("energyLossPct").value, 0.0)
        assertEquals(bounce.restitutionE!! * bounce.restitutionE!! * 100, facts.getValue("heightRetainedPct").value, 1e-9)
        assertEquals(100.0, facts.getValue("heightRetainedPct").value + facts.getValue("energyLossPct").value, 1e-9)
        val pFacts = SocraticPayloadBuilder.factsOf(pendulum).map { it.key }.toSet()
        assertTrue(pFacts.containsAll(setOf("periodMeasuredSec", "periodIdealSec", "periodDeviationPct", "dampingGamma", "releaseAngleDeg", "gMeasured")))
        assertTrue("restitutionE" !in pFacts)
    }

    @Test
    fun abstainedPayloadSaysNoNumbers() {
        val p = SocraticPayloadBuilder.build(BouncePhysicsSolver().solve(BounceInput()))
        assertEquals(MisconceptionCode.INSUFFICIENT_DATA, p.misconceptionCode)
        assertTrue(p.facts.isEmpty())
        assertTrue(text(p).none { it.isDigit() }, text(p))
    }

    @Test
    fun payloadRoundTripsThroughJson() {
        val diagnosed = MisconceptionDiagnoser().diagnose(
            bounce,
            TestSupport.peaksSketch(ExperimentType.BALL_BOUNCE, listOf(0.8, 0.6, 0.4, 0.2)),
        )
        val p = MisconceptionDiagnoser().buildSocraticPayload(diagnosed)
        assertEquals(MisconceptionCode.LINEAR_BOUNCE_DECAY, p.misconceptionCode)
        val json = ContractJson.encodeToString(SocraticPromptPayload.serializer(), p)
        assertEquals(p, ContractJson.decodeFromString(SocraticPromptPayload.serializer(), json))
    }
}
