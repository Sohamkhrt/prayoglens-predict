/** One complete Predict → Observe → Explain run: grounded result, coach payload and residuals. */
import type { MassProbeAnswer, MisconceptionCode, PhysicsResult, SketchPrediction, SocraticPromptPayload } from "../contracts";
import { DATASETS, measure, type DatasetId } from "../data/datasets";
import { MisconceptionDiagnoser, extractPeaks } from "../physics/diagnoser";
import { buildSocraticPayload } from "../physics/payload";
import { displayCurve } from "../sketch/sketchMath";

export interface PeakResidual {
  n: number;
  predicted: number;
  measured: number;
  residual: number;
}

export interface Analysis {
  datasetId: DatasetId;
  sketch: SketchPrediction | null;
  massProbe: MassProbeAnswer | null;
  result: PhysicsResult;
  payload: SocraticPromptPayload;
  residuals: PeakResidual[];
}

const diagnoser = new MisconceptionDiagnoser();

export function analyze(datasetId: DatasetId, sketch: SketchPrediction | null, massProbe: MassProbeAnswer | null): Analysis {
  const raw = measure(datasetId);
  const result = diagnoser.diagnose(raw, sketch, massProbe);
  const payload = buildSocraticPayload(result);
  return { datasetId, sketch, massProbe, result, payload, residuals: peakResiduals(result, sketch) };
}

/** Predicted vs measured peak heights (bounce) or swing sizes (pendulum), in normalized units. */
export function peakResiduals(result: PhysicsResult, sketch: SketchPrediction | null): PeakResidual[] {
  if (sketch === null || sketch.experimentType !== result.experimentType || result.measuredCurvePoints.length === 0) return [];
  const absolute = result.experimentType === "DAMPED_PENDULUM";
  const measured = extractPeaks(result.measuredCurvePoints, absolute);
  const predicted =
    sketch.predictedPeaks.length > 0
      ? sketch.predictedPeaks.map((p) => Math.abs(p))
      : extractPeaks(displayCurve(sketch), absolute);
  const n = Math.min(measured.length, predicted.length);
  return Array.from({ length: n }, (_, i) => ({
    n: i + 1,
    predicted: predicted[i]!,
    measured: measured[i]!,
    residual: predicted[i]! - measured[i]!,
  }));
}

/** The exact numbers behind the explanation, as shown in the "JSON residuals" block. */
export function residualJson(a: Analysis): string {
  const r = a.result;
  return JSON.stringify(
    {
      dataset: DATASETS[a.datasetId].fixtureFile,
      misconceptionCode: r.misconceptionCode,
      sketchRmse: r.sketchRmse,
      rSquared: r.rSquared,
      confidenceScore: r.confidenceScore,
      peaks: a.residuals,
    },
    null,
    2,
  );
}

/** Plain-language name for each code. Shame-free: these describe an expectation, never a mistake. */
export const CODE_LABEL: Readonly<Record<MisconceptionCode, string>> = {
  LINEAR_BOUNCE_DECAY: "Equal-steps expectation",
  ENERGY_CONSERVATION_ASSUMED: "No-loss expectation",
  MASS_FALL_FALLACY: "Heavier-is-faster idea",
  LARGE_ANGLE_SHM_BREAKDOWN: "Wide-swing effect",
  UNDAMPED_IDEAL_EXPECTATION: "Forever-swing expectation",
  ACCURATE_INTUITION: "Intuition matched nature",
  INSUFFICIENT_DATA: "Nothing to compare yet",
};

/** Human labels for GroundedFact keys. */
export const FACT_LABEL: Readonly<Record<string, string>> = {
  gMeasured: "Gravity g",
  restitutionE: "Restitution e",
  heightRetainedPct: "Height kept per bounce",
  energyLossPct: "Energy lost per bounce",
  dampingGamma: "Damping γ (1/s)",
  releaseAngleDeg: "Release angle",
  periodMeasuredSec: "Measured period",
  periodIdealSec: "Textbook period 2π√(L/g)",
  periodDeviationPct: "Period longer than textbook",
};
