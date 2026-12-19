package com.prayoglens.ncert

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NcertBridgeTest {
    private val telemetry = InMemoryBridgeTelemetry()
    private val bridge = NcertSolverBridge(telemetry = telemetry)

    @Test
    fun abstainsBelowHalfConfidenceWithARetakePromptAndNeverSolves() {
        val r = bridge.solve(NcertCorpus.case("proj_45").spec(confidence = 0.49))
        assertTrue(r is BridgeResult.Abstain)
        val msg = (r as BridgeResult.Abstain).message
        assertTrue("retake the photo" in msg && "crop" in msg)
        assertFalse("wrong" in msg.lowercase())
        assertEquals(listOf(0.49 to "vlm"), telemetry.abstains)
        assertTrue(telemetry.solved.isEmpty())
    }

    @Test
    fun exactlyHalfConfidenceIsAllowedThrough() {
        assertTrue(bridge.solve(NcertCorpus.case("proj_45").spec(confidence = 0.5)) is BridgeResult.Solved)
    }

    @Test
    fun vlmNumbersThatDisagreeWithTheSolverAreFlaggedAndRecomputed() {
        val c = NcertCorpus.case("proj_30")
        val truthR = c.answers.getValue("R")
        val spec = c.spec().copy(unknowns = listOf("R", "T"), claimedAnswers = mapOf("R" to truthR * 1.30, "T" to c.answers.getValue("T")))
        val r = bridge.solve(spec) as BridgeResult.Solved
        assertEquals(1, r.solution.disagreements.size)
        val d = r.solution.disagreements.single()
        assertEquals("R", d.key)
        assertEquals(truthR * 1.30, d.vlmValue, 1e-9)
        assertEquals(truthR, d.solverValue, truthR * 0.005)
        assertEquals(truthR, r.solution.answer("R")!!, truthR * 0.005, "the student sees the solver's number")
        assertEquals(1, telemetry.disagreements.size)
        assertEquals(NcertTopic.PROJECTILE, telemetry.disagreements.single().first)
    }

    @Test
    fun claimsInsideTwoPercentAreNotFlagged() {
        val c = NcertCorpus.case("shm_period")
        val r = bridge.solve(c.spec().copy(claimedAnswers = mapOf("T" to c.answers.getValue("T") * 1.015))) as BridgeResult.Solved
        assertTrue(r.solution.disagreements.isEmpty())
        assertTrue(telemetry.disagreements.isEmpty())
    }

    @Test
    fun missingValuesGiveAShameFreeHelpMessage() {
        val r = bridge.solve(ExtractedProblemSpec(NcertTopic.OPTICS_LENS, listOf(Given("f", 10.0)), listOf("v"), DiagramType.RAY_DIAGRAM, 0.9))
        assertTrue(r is BridgeResult.Unsolvable)
        val m = (r as BridgeResult.Unsolvable).message.lowercase()
        assertTrue("retake" in m || "crop" in m)
        assertFalse("you failed" in m || "wrong" in m)
    }
}
