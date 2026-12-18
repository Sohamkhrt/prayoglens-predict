package com.prayoglens.contracts

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * FROZEN CONTRACTS (v1). Mirrored 1:1 in `web-sandbox/src/contracts.ts` and documented in
 * `docs/CONTRACTS.md`. Any change here requires a matching change in both files and a bump
 * of [CONTRACT_SCHEMA_VERSION].
 *
 * Units: SI (m, s, m/s^2) unless the field name says otherwise (Px, Mm, Deg, Db, Pct, Ms).
 * Image coordinates: origin top-left, +x right, +y DOWN (camera pixel convention).
 */
const val CONTRACT_SCHEMA_VERSION: Int = 1

/** Shared JSON configuration for every contract encode/decode on Android and in tests. */
val ContractJson: Json = Json {
    encodeDefaults = true
    ignoreUnknownKeys = true
    explicitNulls = true
    prettyPrint = false
}

@Serializable
enum class ExperimentType {
    @SerialName("BALL_BOUNCE") BALL_BOUNCE,
    @SerialName("DAMPED_PENDULUM") DAMPED_PENDULUM,
}

@Serializable
data class Point2D(val x: Float, val y: Float)

/** Result of the in-plane auto-calibration (40 mm ball or 85.6 x 54 mm ID badge). */
@Serializable
data class CalibrationLock(
    val pxPerMeter: Double,
    /** 0..1 confidence that the reference object lies in the plane of motion. */
    val planeConfidence: Float,
    val referenceObjectMm: Double,
    val timestampMs: Long,
)

/**
 * Student's pre-release prediction. [normalizedPoints] live in a unit box: x = normalized time
 * (0..1 across the capture window), y = normalized height/angle (0 = floor/rest, 1 = start).
 * [predictedPeaks] are normalized bounce apex heights (bounce) or swing amplitudes (pendulum).
 */
@Serializable
data class SketchPrediction(
    val experimentType: ExperimentType,
    val normalizedPoints: List<Point2D>,
    val predictedPeaks: List<Float>,
)

/** One acoustic bounce impact detected by `:core-audio-dsp`. */
@Serializable
data class AcousticImpactEvent(
    val timestampSec: Double,
    val peakAmplitudeDb: Float,
    val snrDb: Float,
)

@Serializable
enum class MisconceptionCode {
    @SerialName("LINEAR_BOUNCE_DECAY") LINEAR_BOUNCE_DECAY,
    @SerialName("ENERGY_CONSERVATION_ASSUMED") ENERGY_CONSERVATION_ASSUMED,
    @SerialName("MASS_FALL_FALLACY") MASS_FALL_FALLACY,
    @SerialName("LARGE_ANGLE_SHM_BREAKDOWN") LARGE_ANGLE_SHM_BREAKDOWN,
    @SerialName("UNDAMPED_IDEAL_EXPECTATION") UNDAMPED_IDEAL_EXPECTATION,
    @SerialName("ACCURATE_INTUITION") ACCURATE_INTUITION,
    /**
     * No diagnosis: either the solver abstained (confidenceScore < 0.5) or the student gave no
     * prediction to compare against.
     */
    @SerialName("INSUFFICIENT_DATA") INSUFFICIENT_DATA,
}

/** Answer to the one-tap concept probe "If the ball/bob were twice as heavy, it would fall/swing...". */
@Serializable
enum class MassProbeAnswer {
    @SerialName("HEAVIER_FASTER") HEAVIER_FASTER,
    @SerialName("SAME") SAME,
    @SerialName("HEAVIER_SLOWER") HEAVIER_SLOWER,
}

/**
 * One number the coach is allowed to say. [value] is the exact solver number; [display] is the
 * rounded text form. The guardrail (Part 5) accepts only numbers that match a fact.
 */
@Serializable
data class GroundedFact(
    val key: String,
    val value: Double,
    val unit: String,
    val display: String,
)

/**
 * Structured, grounded input for the Socratic coach (SLM or deterministic template). All text is
 * shame-free; every number in it appears in [facts]. When the solver abstained, [facts] is empty
 * and the text contains no digits.
 */
@Serializable
data class SocraticPromptPayload(
    val experimentType: ExperimentType,
    val misconceptionCode: MisconceptionCode,
    val confidenceScore: Double,
    val headline: String,
    val observation: String,
    val socraticQuestions: List<String>,
    val nextStep: String,
    val facts: List<GroundedFact>,
    val toneRules: List<String>,
)

/**
 * The single source of numeric truth. The SLM may only paraphrase these numbers; the
 * NumericHallucinationGuardrail checks every number it speaks against this object.
 * Fields that do not apply to the active experiment are null.
 */
@Serializable
data class PhysicsResult(
    val experimentType: ExperimentType,
    /** Measured gravitational acceleration, m/s^2. */
    val gMeasured: Double?,
    /** Mean coefficient of restitution (bounce only). */
    val restitutionE: Double?,
    /** Kinetic energy lost per bounce, % = (1 - e^2) * 100 (bounce only). */
    val energyLossPct: Double?,
    /** Amplitude damping rate gamma in theta(t) = theta0 * exp(-gamma t) cos(wt + phi), 1/s (pendulum only). */
    val dampingGamma: Double?,
    /** Initial release angle, degrees (pendulum only). */
    val releaseAngleDeg: Double?,
    /** Measured period, s (pendulum only). */
    val periodMeasuredSec: Double?,
    /** Small-angle ideal period 2*pi*sqrt(L/g), s (pendulum only). */
    val periodIdealSec: Double?,
    /** Goodness of fit of the physical model to the measurement, 0..1. */
    val rSquared: Double,
    /** Normalized RMSE between the student's sketch and the measured curve; null if no sketch. */
    val sketchRmse: Double?,
    /** Textbook ghost curve (elastic bounce / undamped small-angle SHM), normalized like SketchPrediction. */
    val idealCurvePoints: List<Point2D>,
    /** Measured curve, normalized like SketchPrediction. */
    val measuredCurvePoints: List<Point2D>,
    val misconceptionCode: MisconceptionCode,
    /** 0..1. Below 0.5 the solver abstains and the coach must not quote numbers. */
    val confidenceScore: Double,
    val measurementWarnings: List<String>,
)

@Serializable
enum class SessionPhase {
    @SerialName("IDLE") IDLE,
    @SerialName("CALIBRATING") CALIBRATING,
    @SerialName("PREDICTING") PREDICTING,
    @SerialName("CAPTURING") CAPTURING,
    @SerialName("RELEASING_VISION") RELEASING_VISION,
    @SerialName("REASONING_SLM") REASONING_SLM,
    @SerialName("COACHING") COACHING;

    /** Legal next phases. Any phase may abort back to IDLE; COACHING may retest via CALIBRATING. */
    val allowedNext: Set<SessionPhase>
        get() = when (this) {
            IDLE -> setOf(CALIBRATING)
            CALIBRATING -> setOf(PREDICTING, IDLE)
            PREDICTING -> setOf(CAPTURING, IDLE)
            CAPTURING -> setOf(RELEASING_VISION, IDLE)
            RELEASING_VISION -> setOf(REASONING_SLM, IDLE)
            REASONING_SLM -> setOf(COACHING, IDLE)
            COACHING -> setOf(CALIBRATING, IDLE)
        }

    fun canTransitionTo(next: SessionPhase): Boolean = next in allowedNext
}

// ---------------------------------------------------------------------------------------------
// Fixture schema: the on-disk format of fixtures/*.json, shared by Kotlin tests and web-sandbox.
// ---------------------------------------------------------------------------------------------

/** One video frame. [xPx]/[yPx] are null when the frame was dropped (motion blur, decoder stall). */
@Serializable
data class TrajectorySample(
    val frameIndex: Int,
    val tSec: Double,
    val xPx: Double?,
    val yPx: Double?,
)

/** Exact values the generator used; tests assert solver output against these. */
@Serializable
data class FixtureGroundTruth(
    val g: Double,
    val restitutionE: Double? = null,
    val dropHeightM: Double? = null,
    val impactTimesSec: List<Double> = emptyList(),
    val apexHeightsM: List<Double> = emptyList(),
    val dampingGamma: Double? = null,
    val releaseAngleDeg: Double? = null,
    val lengthM: Double? = null,
    val periodMeasuredSec: Double? = null,
    val periodIdealSec: Double? = null,
    val releaseTimeSec: Double? = null,
)

@Serializable
data class TrajectoryFixture(
    val schemaVersion: Int,
    val name: String,
    val experimentType: ExperimentType,
    val fps: Double,
    val imageWidthPx: Int,
    val imageHeightPx: Int,
    val pxPerMeter: Double,
    val referenceObjectMm: Double,
    val referenceObjectPx: Double,
    /** Pendulum pivot in image coordinates; null for bounce. */
    val pivotPx: Point2D?,
    /** Floor line y in image coordinates (where the ball's bottom touches); null for pendulum. */
    val floorYPx: Double?,
    val jitterSigmaPx: Double,
    val droppedFrameIndices: List<Int>,
    val samples: List<TrajectorySample>,
    val groundTruth: FixtureGroundTruth,
)
