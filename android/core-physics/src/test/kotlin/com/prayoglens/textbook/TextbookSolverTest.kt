package com.prayoglens.textbook

import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.MisconceptionCode
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import kotlin.math.abs

class TextbookSolverTest {

    private val solver = TextbookSolver()

    private fun solve(id: String) = solver.solve(QuestionParser.parse(TextbookCorpus.case(id).text))!!

    @TestFactory
    fun everyReadyQuestionHasTheExactAnswerAndPassesTheLabSolverCheck(): List<DynamicTest> =
        TextbookCorpus.cases.filter { it.status == "READY" }.map { c ->
            DynamicTest.dynamicTest(c.id) {
                val s = solver.solve(QuestionParser.parse(c.text))
                assertNotNull(s, c.id)
                s!!
                assertEquals(SolutionMode.MATCHED, s.mode, c.id)
                val got = s.answers.associate { it.key to it.value }
                for ((k, v) in c.answers) {
                    val a = got[k]
                    assertNotNull(a, "${c.id}: answer $k missing from ${got.keys}")
                    assertTrue(abs(a!! - v) <= 0.005 * abs(v), "${c.id} $k: expected $v, got $a")
                }
                assertTrue(s.steps.isNotEmpty(), "${c.id}: a worked solution is shown")
                assertTrue(s.check.passed, "${c.id}: lab solver check ${s.check.lines}")
                assertTrue(s.check.lines.isNotEmpty())
            }
        }

    @Test
    fun coachPayloadOnlyQuotesNumbersFromTheSolution() {
        for (c in TextbookCorpus.cases.filter { it.status == "READY" }) {
            val p = solve(c.id).payload
            val factValues = p.facts.map { it.value }
            for (a in solve(c.id).answers) {
                assertTrue(factValues.any { it == a.value }, "${c.id}: answer ${a.key} is a grounded fact")
            }
            val text = (listOf(p.observation, p.nextStep) + p.socraticQuestions).joinToString(" ")
            val lower = text.lowercase()
            listOf("wrong", "failed", "incorrect", "mistake").forEach { assertFalse(lower.contains(it), "${c.id}: shame-free: $text") }
            assertTrue(p.observation.startsWith("Intuition says"), "${c.id}: framed as Intuition vs. Nature")
        }
    }

    @Test
    fun bounceHeightsShrinkByAFixedFractionInTheCurveAndDiagram() {
        val s = solve("bounce_height_third")
        assertEquals(MisconceptionCode.LINEAR_BOUNCE_DECAY, s.trap)
        assertEquals(2.0, s.apexHeights[0], 1e-12)
        for (i in 1 until s.apexHeights.size) assertEquals(0.64, s.apexHeights[i] / s.apexHeights[i - 1], 1e-9)
        assertEquals(1f, s.curve.first().y, 1e-6f)
        assertTrue(s.curve.all { it.y in 0f..1f && it.x in 0f..1f })
        assertEquals(6, s.impactXs.size)
        assertTrue(s.impactXs.zipWithNext().all { (a, b) -> b > a })
        // The textbook ghost (e = 1) climbs back to the drop height after each impact.
        val k = s.bounce!!
        val ideal = BounceKinematics(2.0, 1.0, 9.8)
        assertEquals(2.0, ideal.heightAt(ideal.impactTimes[0] + (ideal.impactTimes[1] - ideal.impactTimes[0]) / 2), 1e-9)
        assertEquals(0.0, k.heightAt(k.impactTimes[2]), 1e-9)
        assertEquals(k.apexHeight(1), k.heightAt((k.impactTimes[0] + k.impactTimes[1]) / 2), 1e-9)
    }

    @Test
    fun pendulumCurveSwingsBetweenPlusAndMinusOneAndDecaysWithDamping() {
        val s = solve("pendulum_damping")
        assertEquals(MisconceptionCode.UNDAMPED_IDEAL_EXPECTATION, s.trap)
        assertEquals(1f, s.curve.first().y, 1e-4f)
        assertTrue(s.curve.minOf { it.y } < -0.8f)
        val p = PendulumKinematics(1.2, 10.0, 9.8, s.pendulum!!.gamma, 25.0)
        val t = 20.0
        // θ(t) ≈ θ₀ e^(−γt) at a turning point near t: the envelope halves by 20 s.
        val peak = (0 until 4000).map { p.angleAt(t - 1.0 + it * 0.0005) }.maxOf { abs(it) }
        assertEquals(Math.toRadians(5.0), peak, Math.toRadians(0.25))
    }

    @Test
    fun largeAngleSolutionsShowTheCorrectionAndFlagTheTrap() {
        val s = solve("pendulum_large_angle")
        assertEquals(MisconceptionCode.LARGE_ANGLE_SHM_BREAKDOWN, s.trap)
        assertTrue(s.steps.any { it.title == "Wide-swing correction" })
        assertTrue(s.payload.observation.contains("28.0°"), s.payload.observation)
    }

    @Test
    fun missingRestitutionGivesAnHonestTutorAnswerForTheDropOnly() {
        val s = solver.solve(QuestionParser.parse(TextbookCorpus.case("bounce_missing_e").text))!!
        assertEquals(SolutionMode.TUTOR, s.mode)
        assertTrue(s.answers.isEmpty(), "the asked-for height is not invented")
        assertEquals(kotlin.math.sqrt(2 * 9.8 * 4.0), s.extras.first { it.key == "impactSpeed" }.value, 1e-9)
        assertTrue(s.payload.nextStep.contains("coefficient of restitution"))
    }

    @Test
    fun noGoalFallsBackToTheTutorPathWithEveryDerivableQuantity() {
        val p = QuestionParser.parse("A simple pendulum has a string of length 80 cm and swings from 12°.")
        val s = solver.solve(p)!!
        assertEquals(SolutionMode.TUTOR, s.mode)
        val keys = s.extras.map { it.key }.toSet()
        assertTrue(keys.containsAll(setOf("periodIdealSec", "frequency", "riseHeight", "maxSpeed")), keys.toString())
        assertTrue(s.check.passed, s.check.lines.toString())
    }

    @Test
    fun unsupportedAndUnreadableQuestionsAreNeverSolved() {
        assertNull(solver.solve(QuestionParser.parse(TextbookCorpus.case("unsupported_projectile").text)))
        assertNull(solver.solve(QuestionParser.parse(TextbookCorpus.case("unreadable").text)))
    }

    @Test
    fun labSolverCheckReportsTheMeasuredRestitution() {
        val claimed = QuestionParser.edit(
            QuestionParser.parse(TextbookCorpus.case("bounce_height_third").text),
            ExperimentType.BALL_BOUNCE,
            mapOf(Quantity.DROP_HEIGHT to 2.0, Quantity.RESTITUTION to 0.8, Quantity.BOUNCE_COUNT to 3.0),
            listOf(Goal.HEIGHT_AFTER_BOUNCES),
        )
        val good = solver.solve(claimed)!!
        assertTrue(good.check.passed)
        assertTrue(good.check.lines.any { it.contains("e = 0.800") }, good.check.lines.toString())
    }

    @Test
    fun randomTextbookBouncesAndPendulumsAllAgreeWithTheLabSolvers() {
        val rng = java.util.Random(20261219)
        repeat(12) {
            val h = 0.3 + rng.nextDouble() * 4.0
            val e = 0.2 + rng.nextDouble() * 0.75
            val q = QuestionParser.parse(String.format(java.util.Locale.US, "A ball is dropped from a height of %.2f m. The coefficient of restitution is %.2f. Find the height after the third bounce.", h, e))
            val s = solver.solve(q)!!
            assertTrue(s.check.passed, "bounce h=$h e=$e: ${s.check.lines}")
        }
        repeat(12) {
            val l = 0.2 + rng.nextDouble() * 2.5
            val a = 4.0 + rng.nextDouble() * 40.0
            val q = QuestionParser.parse(String.format(java.util.Locale.US, "A pendulum of length %.2f m is released from %.1f°. Find its period.", l, a))
            val s = solver.solve(q)!!
            assertTrue(s.check.passed, "pendulum L=$l a=$a: ${s.check.lines}")
        }
    }
}
