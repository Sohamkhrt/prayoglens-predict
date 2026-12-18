package com.prayoglens.contracts

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File

class ContractsTest {

    private val fixturesDir = File(System.getProperty("prayog.fixtures"))

    @Test
    fun physicsResultRoundTripsThroughJson() {
        val original = PhysicsResult(
            experimentType = ExperimentType.BALL_BOUNCE,
            gMeasured = 9.79,
            restitutionE = 0.78,
            energyLossPct = 39.16,
            dampingGamma = null,
            releaseAngleDeg = null,
            periodMeasuredSec = null,
            periodIdealSec = null,
            rSquared = 0.997,
            sketchRmse = 0.21,
            idealCurvePoints = listOf(Point2D(0f, 1f), Point2D(1f, 1f)),
            measuredCurvePoints = listOf(Point2D(0f, 1f), Point2D(1f, 0.6f)),
            misconceptionCode = MisconceptionCode.LINEAR_BOUNCE_DECAY,
            confidenceScore = 0.93,
            measurementWarnings = listOf("soft surface"),
        )
        val json = ContractJson.encodeToString(PhysicsResult.serializer(), original)
        assertTrue(json.contains("\"misconceptionCode\":\"LINEAR_BOUNCE_DECAY\""))
        assertTrue(json.contains("\"dampingGamma\":null"))
        assertEquals(original, ContractJson.decodeFromString(PhysicsResult.serializer(), json))
    }

    @Test
    fun sessionPhaseEnforcesForwardOnlyHandoff() {
        assertTrue(SessionPhase.CAPTURING.canTransitionTo(SessionPhase.RELEASING_VISION))
        // Vision must be released before the SLM phase: no shortcut from CAPTURING.
        assertFalse(SessionPhase.CAPTURING.canTransitionTo(SessionPhase.REASONING_SLM))
        assertTrue(SessionPhase.COACHING.canTransitionTo(SessionPhase.CALIBRATING))
        SessionPhase.entries.forEach { assertTrue(it == SessionPhase.IDLE || it.canTransitionTo(SessionPhase.IDLE)) }
    }

    @Test
    fun allJsonFixturesDecodeAgainstTheFrozenSchema() {
        val names = listOf(
            "bounce_pingpong_trajectory.json",
            "pendulum_large_angle.json",
            "pendulum_small_angle.json",
        )
        for (name in names) {
            val fixture = ContractJson.decodeFromString(
                TrajectoryFixture.serializer(),
                File(fixturesDir, name).readText(),
            )
            assertEquals(CONTRACT_SCHEMA_VERSION, fixture.schemaVersion, name)
            assertEquals(60.0, fixture.fps, name)
            fixture.droppedFrameIndices.forEach { i ->
                assertNull(fixture.samples[i].xPx, "$name frame $i should be dropped")
            }
        }
        val bounce = ContractJson.decodeFromString(
            TrajectoryFixture.serializer(),
            File(fixturesDir, "bounce_pingpong_trajectory.json").readText(),
        )
        assertEquals(3, bounce.droppedFrameIndices.size)
        assertEquals(5, bounce.groundTruth.impactTimesSec.size)
    }
}
