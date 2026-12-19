package com.prayoglens.ncert

import kotlinx.serialization.Serializable
import kotlin.math.abs

/**
 * Multimodal "Scan a question" contracts (schema v1). The vision-language model (or the OCR +
 * rule-based fallback) only ever produces an [ExtractedProblemSpec]; every number the student sees
 * comes from [NcertSolver] through [VerifiedSolution]. The TypeScript mirror is
 * `web-sandbox/src/ncert/types.ts`.
 */
const val NCERT_SCHEMA_VERSION: Int = 1

/** NCERT Class 9-12 topics the deterministic solver can work out. */
@Serializable
enum class NcertTopic(val title: String) {
    KINEMATICS_1D("Motion in a straight line"),
    FREE_FALL("Free fall"),
    PROJECTILE("Projectile motion"),
    SHM_PENDULUM("Simple pendulum and SHM"),
    WORK_ENERGY("Work, energy and power"),
    CIRCULAR_MOTION("Uniform circular motion"),
    OPTICS_MIRROR("Spherical mirrors"),
    OPTICS_LENS("Thin lenses"),
    VECTORS("Vector addition"),
}

/** Which kind of scene the animation player draws. */
@Serializable
enum class DiagramType { MOTION_LINE, PROJECTILE_ARC, FREE_FALL, PENDULUM, CIRCLE, RAY_DIAGRAM, VECTOR_TRIANGLE, ENERGY_SLIDE }

/** One number the question states. [name] is the canonical symbol (see [NcertSolver]); values are SI. */
@Serializable
data class Given(val name: String, val value: Double, val unit: String = "")

/**
 * A photo (or typed text) to read. [imageRef] is an opaque handle owned by the Android layer;
 * [ocrText] is filled by the OCR stage when the VLM is absent. [deviceRamMb] drives model tiering.
 */
@Serializable
data class QuestionSolveRequest(
    val imageRef: String? = null,
    val ocrText: String? = null,
    /** Mean OCR line confidence 0..1; scales the rule reader's confidence so a blurry photo leads to a retake prompt. */
    val ocrConfidence: Double = 1.0,
    val language: String = "en",
    val deviceRamMb: Int = 0,
)

/**
 * What was read from the question. [confidence] (0..1) is the reader's own estimate; below
 * [NcertSolverBridge.ABSTAIN_BELOW] the app asks for a retake instead of guessing.
 * [claimedAnswers] are numbers the reader itself wrote (a VLM may "solve" the question); they are
 * never shown, only compared with the solver.
 */
@Serializable
data class ExtractedProblemSpec(
    val topic: NcertTopic,
    val givens: List<Given>,
    val unknowns: List<String>,
    val diagramType: DiagramType,
    val confidence: Double,
    val questionText: String = "",
    val claimedAnswers: Map<String, Double> = emptyMap(),
    /** Which reader produced the spec: "vlm", "compact-llm" or "rules". */
    val source: String = "rules",
) {
    fun given(name: String): Double? = givens.lastOrNull { it.name == name }?.value
}

@Serializable
data class SolutionStepSpec(val title: String, val formula: String, val working: String)

@Serializable
data class AnswerValue(val key: String, val label: String, val value: Double, val unit: String) {
    val display: String get() = Fmt2.withUnit(value, unit)
}

/** The VLM claimed [vlmValue] for [key]; the solver says [solverValue]. The solver always wins. */
@Serializable
data class Disagreement(val key: String, val vlmValue: Double, val solverValue: Double)

@Serializable
data class VerifiedSolution(
    val topic: NcertTopic,
    val givens: List<AnswerValue>,
    val answers: List<AnswerValue>,
    val steps: List<SolutionStepSpec>,
    /** e.g. "R = 35.3 m". Built from [answers] only. */
    val finalAnswer: String,
    /** Units of the main answer. */
    val units: String,
    /** True when an independent recomputation (numerical integration or residual check) agrees within 0.5%. */
    val solverCheckPassed: Boolean,
    val assumptions: List<String> = emptyList(),
    val disagreements: List<Disagreement> = emptyList(),
) {
    fun answer(key: String): Double? = answers.firstOrNull { it.key == key }?.value
}

@Serializable
data class Vec2(val x: Double, val y: Double)

@Serializable
data class SceneBounds(val minX: Double, val minY: Double, val maxX: Double, val maxY: Double) {
    val width: Double get() = maxX - minX
    val height: Double get() = maxY - minY
}

@Serializable
enum class VectorKind { VELOCITY, FORCE, ACCELERATION, DISPLACEMENT, RAY, COMPONENT }

@Serializable
data class BodyState(val id: String, val x: Double, val y: Double)

@Serializable
data class VectorState(val id: String, val kind: VectorKind, val label: String, val ox: Double, val oy: Double, val dx: Double, val dy: Double)

/** The world at [tMs]. Everything between two keyframes is linearly interpolated, so playback is deterministic. */
@Serializable
data class Keyframe(val tMs: Long, val bodies: List<BodyState>, val vectors: List<VectorState> = emptyList())

@Serializable
enum class ShapeKind { LINE, CIRCLE, POINT }

/** Fixed scenery: ground line, pivot, circle path, mirror, lens axis. */
@Serializable
data class StaticShape(val kind: ShapeKind, val x: Double, val y: Double, val x2: Double = x, val y2: Double = y, val r: Double = 0.0, val label: String = "", val appearAtMs: Long = 0)

@Serializable
data class SceneLabel(val text: String, val x: Double, val y: Double, val fromMs: Long, val toMs: Long)

/** The words for one solution step. [fromMs]..[toMs] is when the caption is on screen and spoken. */
@Serializable
data class StepCaption(val fromMs: Long, val toMs: Long, val text: String, val stepIndex: Int)

/** [radius] is in scene units; [appearAtMs] hides a body (the image in a ray diagram) until its moment. */
@Serializable
data class BodySpec(val id: String, val label: String, val radius: Double, val trail: Boolean, val appearAtMs: Long = 0)

@Serializable
data class AnimationSceneSpec(
    val schemaVersion: Int = NCERT_SCHEMA_VERSION,
    val diagram: DiagramType,
    val timingMs: Long,
    val cameraBounds: SceneBounds,
    val bodies: List<BodySpec>,
    val shapes: List<StaticShape>,
    /** Pairs of body ids (or "@pivot" shapes) joined by a line, e.g. a pendulum string. */
    val links: List<Pair<String, String>> = emptyList(),
    val keyframes: List<Keyframe>,
    val labels: List<SceneLabel>,
    val captions: List<StepCaption>,
) {
    /** The interpolated world at [tMs] (clamped into 0..timingMs). Pure function of the spec. */
    fun frameAt(tMs: Long): Keyframe {
        val t = tMs.coerceIn(0L, timingMs)
        val ks = keyframes
        if (ks.isEmpty()) return Keyframe(t, emptyList())
        if (t <= ks.first().tMs) return ks.first().copy(tMs = t)
        if (t >= ks.last().tMs) return ks.last().copy(tMs = t)
        var hi = ks.indexOfFirst { it.tMs >= t }
        if (hi <= 0) hi = 1
        val a = ks[hi - 1]
        val b = ks[hi]
        val span = (b.tMs - a.tMs).coerceAtLeast(1L)
        val f = (t - a.tMs).toDouble() / span
        fun lerp(p: Double, q: Double) = p + (q - p) * f
        val bodiesOut = a.bodies.map { ba ->
            val bb = b.bodies.firstOrNull { it.id == ba.id } ?: ba
            BodyState(ba.id, lerp(ba.x, bb.x), lerp(ba.y, bb.y))
        }
        val vectorsOut = a.vectors.map { va ->
            val vb = b.vectors.firstOrNull { it.id == va.id } ?: va
            va.copy(ox = lerp(va.ox, vb.ox), oy = lerp(va.oy, vb.oy), dx = lerp(va.dx, vb.dx), dy = lerp(va.dy, vb.dy))
        }
        return Keyframe(t, bodiesOut, vectorsOut)
    }

    /** Trail points of [bodyId] up to [tMs], taken from the keyframes (the path the body has already travelled). */
    fun trailUntil(bodyId: String, tMs: Long): List<Vec2> {
        val t = tMs.coerceIn(0L, timingMs)
        val pts = keyframes.filter { it.tMs <= t }.mapNotNull { k -> k.bodies.firstOrNull { it.id == bodyId }?.let { Vec2(it.x, it.y) } }.toMutableList()
        frameAt(t).bodies.firstOrNull { it.id == bodyId }?.let { pts += Vec2(it.x, it.y) }
        return pts
    }

    /** Caption on screen at [tMs], or null. */
    fun captionAt(tMs: Long): StepCaption? = captions.lastOrNull { tMs >= it.fromMs && tMs < it.toMs }
        ?: captions.lastOrNull()?.takeIf { tMs >= it.toMs }

    /** Reports problems that would make a renderer misbehave; empty means the spec is playable. */
    fun validate(): List<String> {
        val problems = mutableListOf<String>()
        if (timingMs <= 0) problems += "timingMs must be positive"
        if (keyframes.size < 2) problems += "need at least 2 keyframes"
        if (keyframes.zipWithNext().any { (a, b) -> b.tMs < a.tMs }) problems += "keyframes must be in time order"
        if (keyframes.lastOrNull()?.tMs != timingMs) problems += "last keyframe must sit at timingMs"
        if (cameraBounds.width <= 0 || cameraBounds.height <= 0) problems += "cameraBounds must have area"
        val ids = bodies.map { it.id }.toSet()
        if (keyframes.any { k -> k.bodies.any { it.id !in ids } }) problems += "keyframe refers to an unknown body"
        if (keyframes.any { k -> k.bodies.size != ids.size }) problems += "every keyframe must place every body"
        val finite = keyframes.all { k -> k.bodies.all { it.x.isFinite() && it.y.isFinite() } && k.vectors.all { it.dx.isFinite() && it.dy.isFinite() } }
        if (!finite) problems += "non-finite coordinate"
        if (captions.any { it.toMs < it.fromMs || it.toMs > timingMs + 1 }) problems += "caption outside the timeline"
        return problems
    }
}

/** Number formatting for answers (three significant figures), kept apart from the older textbook formatter. */
internal object Fmt2 {
    fun num(v: Double): String {
        if (!v.isFinite()) return "—"
        if (v == 0.0) return "0"
        val a = abs(v)
        val decimals = if (a >= 100) 0 else (2 - Math.floor(Math.log10(a)).toInt()).coerceIn(0, 6)
        return String.format(java.util.Locale.US, "%.${decimals}f", v)
    }

    fun withUnit(v: Double, unit: String): String = when (unit) {
        "" -> num(v)
        "°", "%" -> num(v) + unit
        else -> num(v) + " " + unit
    }
}
