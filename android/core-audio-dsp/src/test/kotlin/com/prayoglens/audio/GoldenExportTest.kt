package com.prayoglens.audio

import com.prayoglens.contracts.AcousticImpactEvent
import com.prayoglens.contracts.ContractJson
import com.prayoglens.contracts.ExperimentType
import com.prayoglens.contracts.MassProbeAnswer
import com.prayoglens.contracts.PhysicsResult
import com.prayoglens.contracts.Point2D
import com.prayoglens.contracts.SketchPrediction
import com.prayoglens.contracts.SocraticPromptPayload
import com.prayoglens.contracts.TrajectoryFixture
import com.prayoglens.physics.BounceInput
import com.prayoglens.physics.BouncePhysicsSolver
import com.prayoglens.physics.MisconceptionDiagnoser
import com.prayoglens.physics.PendulumInput
import com.prayoglens.physics.PendulumPhysicsSolver
import kotlinx.serialization.builtins.ListSerializer
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Assertions.fail
import org.junit.jupiter.api.Test
import java.io.File
import kotlin.math.abs
import kotlin.math.pow

/**
 * Exports the Kotlin pipeline's outputs on every bundled dataset as the golden reference for the
 * web sandbox (`web-sandbox/src/data/`):
 *
 * - `acoustic_impacts.json`: impacts the real [AcousticBounceDetector] hears in each bounce WAV. The
 *   web app feeds these to its TypeScript solver port, exactly as Demo Replay Mode does on Android.
 * - `golden.json`: solver results, diagnoses and Socratic payloads for a fixed set of predictions.
 *   The Vitest parity suite runs the TypeScript port on the same inputs and compares.
 *
 * Run with `-PwriteGolden` to rewrite the files; otherwise the committed files must match what the
 * Kotlin code produces today (numbers to 1e-9 relative, text exactly).
 */
class GoldenExportTest {

    private val fixtures = File(requireNotNull(System.getProperty("prayog.fixtures")))
    private val outDir = File(requireNotNull(System.getProperty("prayog.golden")))
    private val write = System.getProperty("prayog.golden.write") == "true"
    private val pretty = Json(from = ContractJson) { prettyPrint = true }

    private val bounceSolver = BouncePhysicsSolver()
    private val pendulumSolver = PendulumPhysicsSolver()
    private val diagnoser = MisconceptionDiagnoser()

    private data class BounceSet(val id: String, val trajectory: String, val wav: String, val expectedImpacts: Int)

    private val bounceSets = listOf(
        BounceSet("bounce_tile", "bounce_pingpong_trajectory.json", "bounce_pingpong_tile.wav", 5),
        BounceSet("bounce_carpet", "bounce_pingpong_carpet_trajectory.json", "bounce_pingpong_carpet.wav", 1),
    )
    private val pendulumSets = listOf(
        "pendulum_large" to "pendulum_large_angle.json",
        "pendulum_small" to "pendulum_small_angle.json",
    )

    private fun fixture(name: String): TrajectoryFixture =
        ContractJson.decodeFromString(TrajectoryFixture.serializer(), File(fixtures, name).readText())

    private val impactsById: Map<String, List<AcousticImpactEvent>> by lazy {
        bounceSets.associate { set ->
            set.id to AcousticBounceDetector.detectAll(WavReader.read(File(fixtures, set.wav)).samples)
        }
    }

    @Test
    fun tileImpactsAreAllHeardAndCarpetOnlyHasRealOnes() {
        for (set in bounceSets) {
            val heard = impactsById.getValue(set.id).map { it.timestampSec }
            val truth = fixture(set.trajectory).groundTruth.impactTimesSec
            assertEquals(set.expectedImpacts, heard.size, "${set.id}: heard $heard")
            // No false positives: every sound that was heard is a real impact.
            heard.forEach { h -> assertTrue(truth.any { abs(it - h) < 0.002 }, "${set.id}: $h is not in $truth") }
        }
    }

    @Test
    fun carpetFallsBackToTheCameraAndStillMeasuresRestitution() {
        // Soft carpet muffles the later bounces below the detector's onset threshold, so the solver
        // must take the flight times from the camera track instead (graceful degradation).
        val fx = fixture("bounce_pingpong_carpet_trajectory.json")
        val raw = bounceSolver.solve(bounceInput(fx, impactsById.getValue("bounce_carpet")))
        val e = requireNotNull(raw.restitutionE)
        assertTrue(abs(e - 0.55) < 0.01, "carpet e = $e")
        assertTrue(raw.confidenceScore >= 0.5, "carpet confidence ${raw.confidenceScore}")
        assertTrue(raw.measurementWarnings.any { "bounce sound" in it }, "warnings ${raw.measurementWarnings}")
    }

    @Test
    fun goldenFilesMatchTheKotlinPipeline() {
        val impactsJson = buildJsonObject {
            put("generator", GENERATOR)
            for (set in bounceSets) {
                put(set.id, ContractJson.encodeToJsonElement(ListSerializer(AcousticImpactEvent.serializer()), impactsById.getValue(set.id)))
            }
        }
        val golden = buildJsonObject {
            put("generator", GENERATOR)
            putJsonArray("datasets") {
                for (set in bounceSets) {
                    val fx = fixture(set.trajectory)
                    val raw = bounceSolver.solve(bounceInput(fx, impactsById.getValue(set.id)))
                    add(datasetJson(set.id, set.trajectory, raw, bounceCases(raw)))
                }
                // Abstention: two sounds and no camera track cannot give a restitution.
                val twoImpacts = impactsById.getValue("bounce_tile").take(2).map { it.timestampSec }
                val abstained = bounceSolver.solve(BounceInput(impactTimesSec = twoImpacts))
                add(
                    datasetJson("bounce_abstain", null, abstained, bounceCases(abstained)).let { obj ->
                        JsonObject(obj + ("impactTimesSec" to buildJsonArray { twoImpacts.forEach { add(it) } }))
                    },
                )
                for ((id, file) in pendulumSets) {
                    val fx = fixture(file)
                    val raw = pendulumSolver.solve(
                        PendulumInput(samples = fx.samples, pivotPx = fx.pivotPx, pxPerMeter = fx.pxPerMeter),
                    )
                    add(datasetJson(id, file, raw, pendulumCases(raw)))
                }
            }
        }
        check("acoustic_impacts.json", impactsJson, pretty)
        check("golden.json", golden, ContractJson)
    }

    // ---------------------------------------------------------------------------------------------

    private fun bounceInput(fx: TrajectoryFixture, impacts: List<AcousticImpactEvent>) = BounceInput(
        impactTimesSec = impacts.map { it.timestampSec },
        trajectory = fx.samples,
        pxPerMeter = fx.pxPerMeter,
        floorYPx = fx.floorYPx,
        fps = fx.fps,
    )

    private class Case(val name: String, val sketch: SketchPrediction?, val probe: MassProbeAnswer?)

    private fun geometric(keep: Double, count: Int = 5) = List(count) { keep.pow(it + 1).toFloat() }

    private fun everyFourth(points: List<Point2D>) = points.filterIndexed { i, _ -> i % 4 == 0 }

    private fun bounceCases(raw: PhysicsResult): List<Case> {
        val t = ExperimentType.BALL_BOUNCE
        val e2 = (raw.restitutionE ?: 0.7).pow(2)
        val measured = everyFourth(raw.measuredCurvePoints)
        return listOf(
            Case("no_sketch", null, null),
            Case("no_sketch_heavier_faster", null, MassProbeAnswer.HEAVIER_FASTER),
            Case("peaks_keep_95", SketchPrediction(t, emptyList(), geometric(0.95)), null),
            Case("peaks_linear", SketchPrediction(t, emptyList(), listOf(0.8f, 0.6f, 0.4f, 0.2f)), null),
            Case("peaks_match", SketchPrediction(t, emptyList(), geometric(e2, 4)), MassProbeAnswer.SAME),
            Case("peaks_slow_decay", SketchPrediction(t, emptyList(), geometric(minOf(0.92, e2 + 0.2))), null),
            Case("peaks_fast_decay_heavier", SketchPrediction(t, emptyList(), geometric(e2 * 0.5)), MassProbeAnswer.HEAVIER_FASTER),
            Case("curve_match", SketchPrediction(t, measured, emptyList()), null),
            Case("curve_match_heavier_faster", SketchPrediction(t, measured, emptyList()), MassProbeAnswer.HEAVIER_FASTER),
            Case("wrong_experiment", SketchPrediction(ExperimentType.DAMPED_PENDULUM, emptyList(), listOf(0.9f, 0.8f)), null),
        )
    }

    private fun pendulumCases(raw: PhysicsResult): List<Case> {
        val t = ExperimentType.DAMPED_PENDULUM
        val measured = everyFourth(raw.measuredCurvePoints)
        val measuredPeaks = swingPeaks(raw.measuredCurvePoints)
        return listOf(
            Case("no_sketch", null, null),
            Case("no_sketch_heavier_faster", null, MassProbeAnswer.HEAVIER_FASTER),
            Case("peaks_undamped", SketchPrediction(t, emptyList(), geometric(0.995, 6)), null),
            Case("peaks_match", SketchPrediction(t, emptyList(), measuredPeaks), MassProbeAnswer.SAME),
            Case("peaks_heavy_damping", SketchPrediction(t, emptyList(), geometric(0.6, 6)), null),
            Case("peaks_heavy_damping_heavier", SketchPrediction(t, emptyList(), geometric(0.6, 6)), MassProbeAnswer.HEAVIER_FASTER),
            Case("curve_match", SketchPrediction(t, measured, emptyList()), null),
            Case("wrong_experiment", SketchPrediction(ExperimentType.BALL_BOUNCE, emptyList(), listOf(0.6f, 0.36f)), null),
        )
    }

    /** |θ| local maxima of the measured swing (a "perfect" amplitude prediction). */
    private fun swingPeaks(points: List<Point2D>): List<Float> {
        val y = points.map { abs(it.y) }
        return (1 until y.size - 1).filter { y[it] > y[it - 1] && y[it] >= y[it + 1] && y[it] > 0.02f }.map { y[it] }
    }

    private fun datasetJson(id: String, file: String?, raw: PhysicsResult, cases: List<Case>): JsonObject = buildJsonObject {
        put("id", id)
        put("fixture", file)
        put("raw", ContractJson.encodeToJsonElement(PhysicsResult.serializer(), raw))
        putJsonArray("cases") {
            for (c in cases) {
                val diagnosed = diagnoser.diagnose(raw, c.sketch, c.probe)
                val payload = diagnoser.buildSocraticPayload(diagnosed)
                addJsonObject {
                    put("name", c.name)
                    put("sketch", c.sketch?.let { ContractJson.encodeToJsonElement(SketchPrediction.serializer(), it) } ?: JsonNull)
                    put("massProbe", c.probe?.name)
                    // Curves are unchanged by the diagnoser; the raw result above carries them.
                    put("sketchRmse", diagnosed.sketchRmse)
                    put("misconceptionCode", diagnosed.misconceptionCode.name)
                    put("measurementWarnings", buildJsonArray { diagnosed.measurementWarnings.forEach { add(it) } })
                    put("payload", ContractJson.encodeToJsonElement(SocraticPromptPayload.serializer(), payload))
                }
            }
        }
    }

    private fun check(name: String, expected: JsonObject, format: Json) {
        val file = File(outDir, name)
        if (write) {
            outDir.mkdirs()
            file.writeText(format.encodeToString(JsonElement.serializer(), expected) + "\n")
            return
        }
        if (!file.isFile) fail<Unit>("$file is missing; run the Gradle test with -PwriteGolden to create it.")
        val actual = ContractJson.parseToJsonElement(file.readText())
        assertJsonClose(expected, actual, name)
    }

    private fun assertJsonClose(expected: JsonElement, actual: JsonElement, path: String) {
        when (expected) {
            is JsonObject -> {
                assertTrue(actual is JsonObject, "$path: expected object")
                actual as JsonObject
                assertEquals(expected.keys, actual.keys, "$path: keys differ")
                for (k in expected.keys) assertJsonClose(expected.getValue(k), actual.getValue(k), "$path.$k")
            }
            is JsonArray -> {
                assertTrue(actual is JsonArray, "$path: expected array")
                actual as JsonArray
                assertEquals(expected.size, actual.size, "$path: sizes differ; rerun with -PwriteGolden after an intended change")
                expected.indices.forEach { assertJsonClose(expected[it], actual[it], "$path[$it]") }
            }
            is JsonNull -> assertEquals(JsonNull, actual, path)
            is JsonPrimitive -> {
                assertTrue(actual is JsonPrimitive, "$path: expected primitive")
                actual as JsonPrimitive
                val e = expected.doubleOrNull
                val a = actual.doubleOrNull
                if (!expected.isString && e != null && a != null) {
                    assertTrue(abs(e - a) <= 1e-9 * maxOf(1.0, abs(e)), "$path: $a vs $e; rerun with -PwriteGolden after an intended change")
                } else {
                    assertEquals(expected.content, actual.content, "$path; rerun with -PwriteGolden after an intended change")
                }
            }
        }
    }

    private companion object {
        const val GENERATOR = "android/core-audio-dsp GoldenExportTest (Kotlin solvers, diagnoser, payload builder)"
    }
}
