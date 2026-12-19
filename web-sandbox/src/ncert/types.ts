/**
 * TypeScript mirror of android/core-physics/.../ncert/NcertContracts.kt (schema v1).
 * Change both together; tests/ncert.test.ts compares the two on fixtures/ncert_questions.json
 * and on src/data/ncert_golden.json (written by the Kotlin NcertGoldenExportTest).
 */
export const NCERT_SCHEMA_VERSION = 1;

export type NcertTopic =
  | "KINEMATICS_1D" | "FREE_FALL" | "PROJECTILE" | "SHM_PENDULUM" | "WORK_ENERGY"
  | "CIRCULAR_MOTION" | "OPTICS_MIRROR" | "OPTICS_LENS" | "VECTORS";

export const NCERT_TOPICS: Record<NcertTopic, string> = {
  KINEMATICS_1D: "Motion in a straight line",
  FREE_FALL: "Free fall",
  PROJECTILE: "Projectile motion",
  SHM_PENDULUM: "Simple pendulum and SHM",
  WORK_ENERGY: "Work, energy and power",
  CIRCULAR_MOTION: "Uniform circular motion",
  OPTICS_MIRROR: "Spherical mirrors",
  OPTICS_LENS: "Thin lenses",
  VECTORS: "Vector addition",
};

export type DiagramType =
  | "MOTION_LINE" | "PROJECTILE_ARC" | "FREE_FALL" | "PENDULUM" | "CIRCLE" | "RAY_DIAGRAM" | "VECTOR_TRIANGLE" | "ENERGY_SLIDE";

export interface Given { name: string; value: number; unit: string }

export interface ExtractedProblemSpec {
  topic: NcertTopic;
  givens: Given[];
  unknowns: string[];
  diagramType: DiagramType;
  confidence: number;
  questionText: string;
  claimedAnswers: Record<string, number>;
  source: string;
}

export interface SolutionStepSpec { title: string; formula: string; working: string }
export interface AnswerValue { key: string; label: string; value: number; unit: string; display: string }
export interface Disagreement { key: string; vlmValue: number; solverValue: number }

export interface VerifiedSolution {
  topic: NcertTopic;
  givens: AnswerValue[];
  answers: AnswerValue[];
  steps: SolutionStepSpec[];
  finalAnswer: string;
  units: string;
  solverCheckPassed: boolean;
  assumptions: string[];
  disagreements: Disagreement[];
}

export interface Bounds { minX: number; minY: number; maxX: number; maxY: number }
export type VectorKind = "VELOCITY" | "FORCE" | "ACCELERATION" | "DISPLACEMENT" | "RAY" | "COMPONENT";
export interface BodyState { id: string; x: number; y: number }
export interface VectorState { id: string; kind: VectorKind; label: string; ox: number; oy: number; dx: number; dy: number }
export interface Keyframe { tMs: number; bodies: BodyState[]; vectors: VectorState[] }
export interface StaticShape { kind: "LINE" | "CIRCLE" | "POINT"; x: number; y: number; x2: number; y2: number; r: number; label: string; appearAtMs: number }
export interface SceneLabel { text: string; x: number; y: number; fromMs: number; toMs: number }
export interface StepCaption { fromMs: number; toMs: number; text: string; stepIndex: number }
export interface BodySpec { id: string; label: string; radius: number; trail: boolean; appearAtMs: number }

export interface AnimationSceneSpec {
  schemaVersion: number;
  diagram: DiagramType;
  timingMs: number;
  cameraBounds: Bounds;
  bodies: BodySpec[];
  shapes: StaticShape[];
  links: [string, string][];
  keyframes: Keyframe[];
  labels: SceneLabel[];
  captions: StepCaption[];
}

export type SolveOutcome =
  | { kind: "solved"; solution: VerifiedSolution; scene: AnimationSceneSpec }
  | { kind: "unsolvable"; message: string };

export type BridgeResult =
  | { kind: "solved"; solution: VerifiedSolution; scene: AnimationSceneSpec }
  | { kind: "abstain"; confidence: number; message: string }
  | { kind: "unsolvable"; message: string };
