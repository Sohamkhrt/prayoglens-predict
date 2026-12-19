/** What the Lab remembers between visits: the choices, never the derived numbers (those are recomputed). */
import { EXPERIMENT_TYPES, MASS_PROBE_ANSWERS, type ExperimentType, type MassProbeAnswer, type Point2D, type SketchPrediction } from "../contracts";
import { DATASETS, DEFAULT_DATASET, type DatasetId } from "../data/datasets";
import { isRecord, type Validator } from "../lib/storage";
import { fromKeepFraction } from "../sketch/sketchMath";

export interface LabSession {
  type: ExperimentType;
  datasetId: DatasetId;
  keepPct: number;
  source: "slider" | "drawing" | "none";
  sketch: SketchPrediction | null;
  massProbe: MassProbeAnswer | null;
  sound: boolean;
  /** True once a run has been started; the finished result is restored on the next visit. */
  ran: boolean;
  whatIfId: string | null;
}

export const DEFAULT_KEEP: Record<ExperimentType, number> = { BALL_BOUNCE: 85, DAMPED_PENDULUM: 97 };

export function freshSession(type: ExperimentType = "BALL_BOUNCE"): LabSession {
  return {
    type,
    datasetId: DEFAULT_DATASET[type],
    keepPct: DEFAULT_KEEP[type],
    source: "slider",
    sketch: fromKeepFraction(DEFAULT_KEEP[type] / 100, type),
    massProbe: null,
    sound: true,
    ran: false,
    whatIfId: null,
  };
}

const isPoint = (p: unknown): p is Point2D => isRecord(p) && Number.isFinite(p.x) && Number.isFinite(p.y);
const isNumberArray = (a: unknown): a is number[] => Array.isArray(a) && a.length <= 64 && a.every((n) => typeof n === "number" && Number.isFinite(n));

function sketchOf(v: unknown, type: ExperimentType): SketchPrediction | null {
  if (!isRecord(v) || v.experimentType !== type) return null;
  const pts = v.normalizedPoints;
  if (!Array.isArray(pts) || pts.length > 4000 || !pts.every(isPoint) || !isNumberArray(v.predictedPeaks)) return null;
  return { experimentType: type, normalizedPoints: pts as Point2D[], predictedPeaks: v.predictedPeaks };
}

export const validateSession: Validator<LabSession> = (v) => {
  if (!isRecord(v)) return null;
  const type = v.type as ExperimentType;
  if (!EXPERIMENT_TYPES.includes(type)) return null;
  const datasetId = v.datasetId as DatasetId;
  if (!(datasetId in DATASETS) || DATASETS[datasetId].experimentType !== type) return null;
  const keepPct = typeof v.keepPct === "number" && v.keepPct >= 0 && v.keepPct <= 100 ? Math.round(v.keepPct) : DEFAULT_KEEP[type];
  const source = v.source === "drawing" || v.source === "none" ? v.source : "slider";
  const stored = v.sketch === null ? null : sketchOf(v.sketch, type);
  // A drawn curve that no longer validates falls back to the slider so the UI never says "drawn" for nothing.
  const sketch = source === "none" ? null : stored ?? fromKeepFraction(keepPct / 100, type);
  const massProbe = MASS_PROBE_ANSWERS.includes(v.massProbe as MassProbeAnswer) ? (v.massProbe as MassProbeAnswer) : null;
  return {
    type,
    datasetId,
    keepPct,
    source: source === "drawing" && stored === null ? "slider" : source,
    sketch,
    massProbe,
    sound: v.sound !== false,
    ran: v.ran === true,
    whatIfId: typeof v.whatIfId === "string" ? v.whatIfId : null,
  };
};
