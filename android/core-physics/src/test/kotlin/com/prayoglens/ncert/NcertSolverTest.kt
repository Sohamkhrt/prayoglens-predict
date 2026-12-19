package com.prayoglens.ncert

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.DynamicTest
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestFactory
import kotlin.math.abs
import kotlin.math.max

class NcertSolverTest {
    private val solver = NcertSolver()

    private fun solved(spec: ExtractedProblemSpec) = (solver.solve(spec) as NcertSolveOutcome.Solved)

    @Test
    fun corpusCoversEveryTopicAndAllFourClassLevels() {
        assertTrue(NcertCorpus.cases.size >= 35, "corpus size ${NcertCorpus.cases.size}")
        assertEquals(NcertTopic.entries.toSet(), NcertCorpus.cases.map { it.topic }.toSet())
        assertTrue(NcertCorpus.cases.map { it.classLevel }.toSet().containsAll(listOf(9, 10, 11)))
    }

    @TestFactory
    fun everyCorpusQuestionMatchesTheClosedFormAnswerAndPassesTheIndependentCheck(): List<DynamicTest> =
        NcertCorpus.cases.map { c ->
            DynamicTest.dynamicTest(c.id) {
                val s = solved(c.spec())
                assertTrue(s.solution.solverCheckPassed, "${c.id}: independent check failed")
                for ((k, want) in c.answers) {
                    val got = s.solution.answer(k)
                    assertTrue(got != null, "${c.id}: missing answer $k, have ${s.solution.answers.map { it.key }}")
                    assertTrue(abs(got!! - want) <= 0.005 * max(abs(want), 1e-9), "${c.id}: $k = $got, expected $want")
                }
                assertTrue(s.solution.steps.isNotEmpty(), "${c.id}: no steps")
                assertTrue(s.solution.finalAnswer.isNotBlank())
            }
        }

    @TestFactory
    fun everySceneIsPlayableAndDeterministic(): List<DynamicTest> =
        NcertCorpus.cases.map { c ->
            DynamicTest.dynamicTest(c.id) {
                val a = solved(c.spec()).scene
                val b = solved(c.spec()).scene
                assertEquals(emptyList<String>(), a.validate(), c.id)
                assertEquals(a, b, "${c.id}: scene must be identical on every run")
                assertTrue(a.captions.first().fromMs == 0L && a.captions.last().toMs == a.timingMs)
                assertTrue(a.captions.zipWithNext().all { (x, y) -> x.toMs == y.fromMs }, "captions must tile the timeline")
            }
        }

    @Test
    fun projectileSceneLandsAtTheSolvedRangeAndPeaksAtTheSolvedHeight() {
        val s = solved(NcertCorpus.case("proj_30").spec())
        val range = s.solution.answer("R")!!
        val h = s.solution.answer("H")!!
        val end = s.scene.frameAt(s.scene.timingMs).bodies.single()
        assertEquals(range, end.x, range * 0.005)
        assertEquals(0.0, end.y, 1e-6)
        val peak = s.scene.keyframes.maxOf { it.bodies.single().y }
        assertEquals(h, peak, h * 0.01)
    }

    @Test
    fun frameAtInterpolatesLinearlyAndClamps() {
        val scene = solved(NcertCorpus.case("kin_car_accel").spec()).scene
        val k1 = scene.keyframes[10]; val k2 = scene.keyframes[11]
        val mid = scene.frameAt((k1.tMs + k2.tMs) / 2)
        assertEquals((k1.bodies[0].x + k2.bodies[0].x) / 2, mid.bodies[0].x, 0.05)
        assertEquals(scene.keyframes.first().bodies, scene.frameAt(-500).bodies)
        assertEquals(scene.keyframes.last().bodies, scene.frameAt(scene.timingMs + 9999).bodies)
        val trail = scene.trailUntil("body", scene.timingMs)
        assertTrue(trail.zipWithNext().all { (p, q) -> q.x >= p.x - 1e-9 }, "an accelerating car never moves backwards")
    }

    @Test
    fun captionsFollowTheSolutionSteps() {
        val s = solved(NcertCorpus.case("circ_period").spec())
        assertEquals(s.solution.steps.size + 1, s.scene.captions.size)
        assertTrue(s.scene.captions.last().text.startsWith("Answer: "))
        assertEquals(0, s.scene.captionAt(0)!!.stepIndex)
        assertEquals(s.scene.captions.lastIndex, s.scene.captionAt(s.scene.timingMs)!!.stepIndex)
    }

    @Test
    fun impossibleQuestionsAreRefusedKindly() {
        val noRoot = ExtractedProblemSpec(NcertTopic.KINEMATICS_1D, listOf(Given("u", 1.0), Given("v", 50.0), Given("s", 1.0)), listOf("t"), DiagramType.MOTION_LINE, 0.9)
        // v = 50 after only 1 m from u = 1 needs a = 1249.5 and t ≈ 0.04 s: valid. A truly impossible one:
        val impossible = ExtractedProblemSpec(NcertTopic.KINEMATICS_1D, listOf(Given("u", 10.0), Given("a", -5.0), Given("t", -1.0)), listOf("s"), DiagramType.MOTION_LINE, 0.9)
        assertTrue(solver.solve(noRoot) is NcertSolveOutcome.Solved)
        val out = solver.solve(impossible)
        assertTrue(out is NcertSolveOutcome.Unsolvable, out.toString())
        val msg = (out as NcertSolveOutcome.Unsolvable).message.lowercase()
        assertTrue("wrong" !in msg && "fail" !in msg)
        val tooFew = ExtractedProblemSpec(NcertTopic.PROJECTILE, emptyList(), listOf("R"), DiagramType.PROJECTILE_ARC, 0.9)
        assertTrue(solver.solve(tooFew) is NcertSolveOutcome.Unsolvable)
        val nan = ExtractedProblemSpec(NcertTopic.VECTORS, listOf(Given("A", Double.NaN), Given("B", 1.0)), listOf("R"), DiagramType.VECTOR_TRIANGLE, 0.9)
        assertTrue(solver.solve(nan) is NcertSolveOutcome.Unsolvable)
    }

    @Test
    fun contractsRoundTripThroughJson() {
        val s = solved(NcertCorpus.case("proj_45").spec())
        val json = kotlinx.serialization.json.Json { encodeDefaults = true }
        val enc = json.encodeToString(AnimationSceneSpec.serializer(), s.scene)
        assertEquals(s.scene, json.decodeFromString(AnimationSceneSpec.serializer(), enc))
        val sol = json.encodeToString(VerifiedSolution.serializer(), s.solution)
        assertEquals(s.solution, json.decodeFromString(VerifiedSolution.serializer(), sol))
    }
}
