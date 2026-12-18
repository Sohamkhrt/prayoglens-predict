/**
 * FROZEN CONTRACTS (v1) — TypeScript mirror of
 * android/core-physics/src/main/kotlin/com/prayoglens/contracts/Contracts.kt.
 * Documented in docs/CONTRACTS.md. Change all three together and bump CONTRACT_SCHEMA_VERSION.
 *
 * Units: SI unless the field name says otherwise (Px, Mm, Deg, Db, Pct, Ms).
 * Image coordinates: origin top-left, +x right, +y DOWN.
 * Kotlin `T?` maps to `T | null` (fields are always present in JSON; explicitNulls = true).
 */

export const CONTRACT_SCHEMA_VERSION = 1 as const;

export const EXPERIMENT_TYPES = ["BALL_BOUNCE", "DAMPED_PENDULUM"] as const;
export type ExperimentType = (typeof EXPERIMENT_TYPES)[number];

export interface Point2D {
  x: number;
  y: number;
}

export interface CalibrationLock {
  pxPerMeter: number;
  planeConfidence: number;
  referenceObjectMm: number;
  timestampMs: number;
}

export interface SketchPrediction {
  experimentType: ExperimentType;
  normalizedPoints: Point2D[];
  predictedPeaks: number[];
}

export interface AcousticImpactEvent {
  timestampSec: number;
  peakAmplitudeDb: number;
  snrDb: number;
}

export const MISCONCEPTION_CODES = [
  "LINEAR_BOUNCE_DECAY",
  "ENERGY_CONSERVATION_ASSUMED",
  "MASS_FALL_FALLACY",
  "LARGE_ANGLE_SHM_BREAKDOWN",
  "UNDAMPED_IDEAL_EXPECTATION",
  "ACCURATE_INTUITION",
  "INSUFFICIENT_DATA",
] as const;
export type MisconceptionCode = (typeof MISCONCEPTION_CODES)[number];

export const MASS_PROBE_ANSWERS = ["HEAVIER_FASTER", "SAME", "HEAVIER_SLOWER"] as const;
export type MassProbeAnswer = (typeof MASS_PROBE_ANSWERS)[number];

/** One number the coach may say; the guardrail accepts only numbers matching a fact. */
export interface GroundedFact {
  key: string;
  value: number;
  unit: string;
  display: string;
}

/** Grounded, shame-free coach input. Abstained results have no facts and no digits in the text. */
export interface SocraticPromptPayload {
  experimentType: ExperimentType;
  misconceptionCode: MisconceptionCode;
  confidenceScore: number;
  headline: string;
  observation: string;
  socraticQuestions: string[];
  nextStep: string;
  facts: GroundedFact[];
  toneRules: string[];
}

export interface PhysicsResult {
  experimentType: ExperimentType;
  gMeasured: number | null;
  restitutionE: number | null;
  energyLossPct: number | null;
  dampingGamma: number | null;
  releaseAngleDeg: number | null;
  periodMeasuredSec: number | null;
  periodIdealSec: number | null;
  rSquared: number;
  sketchRmse: number | null;
  idealCurvePoints: Point2D[];
  measuredCurvePoints: Point2D[];
  misconceptionCode: MisconceptionCode;
  confidenceScore: number;
  measurementWarnings: string[];
}

export const SESSION_PHASES = [
  "IDLE",
  "CALIBRATING",
  "PREDICTING",
  "CAPTURING",
  "RELEASING_VISION",
  "REASONING_SLM",
  "COACHING",
] as const;
export type SessionPhase = (typeof SESSION_PHASES)[number];

/** Legal next phases; mirrors SessionPhase.allowedNext in Kotlin. */
export const ALLOWED_NEXT: Readonly<Record<SessionPhase, readonly SessionPhase[]>> = {
  IDLE: ["CALIBRATING"],
  CALIBRATING: ["PREDICTING", "IDLE"],
  PREDICTING: ["CAPTURING", "IDLE"],
  CAPTURING: ["RELEASING_VISION", "IDLE"],
  RELEASING_VISION: ["REASONING_SLM", "IDLE"],
  REASONING_SLM: ["COACHING", "IDLE"],
  COACHING: ["CALIBRATING", "IDLE"],
};

export function canTransition(from: SessionPhase, to: SessionPhase): boolean {
  return ALLOWED_NEXT[from].includes(to);
}

// ---- Fixture schema (fixtures/*.json) ----

export interface TrajectorySample {
  frameIndex: number;
  tSec: number;
  xPx: number | null;
  yPx: number | null;
}

export interface FixtureGroundTruth {
  g: number;
  restitutionE?: number | null;
  dropHeightM?: number | null;
  impactTimesSec?: number[];
  apexHeightsM?: number[];
  dampingGamma?: number | null;
  releaseAngleDeg?: number | null;
  lengthM?: number | null;
  periodMeasuredSec?: number | null;
  periodIdealSec?: number | null;
  releaseTimeSec?: number | null;
}

export interface TrajectoryFixture {
  schemaVersion: number;
  name: string;
  experimentType: ExperimentType;
  fps: number;
  imageWidthPx: number;
  imageHeightPx: number;
  pxPerMeter: number;
  referenceObjectMm: number;
  referenceObjectPx: number;
  pivotPx: Point2D | null;
  floorYPx: number | null;
  jitterSigmaPx: number;
  droppedFrameIndices: number[];
  samples: TrajectorySample[];
  groundTruth: FixtureGroundTruth;
}
