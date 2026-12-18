/**
 * Port of android/core-physics/.../physics/MisconceptionDiagnoser.kt.
 *
 * Compares the student's SketchPrediction with the measured curve and names the gap. Decision
 * order (documented in the Kotlin file and docs/CONTRACTS.md):
 *
 * Bounce: abstain → no sketch (probe) → peaks barely shrink → close match → equal-step decay →
 *         probe → slower geometric decay than measured.
 * Pendulum: abstain → large-angle SHM breakdown → no sketch (probe) → close match → undamped
 *         expectation → probe → slower decay than measured.
 */
import type {
  MassProbeAnswer,
  MisconceptionCode,
  PhysicsResult,
  Point2D,
  SketchPrediction,
} from "../contracts";
import { average, f32, interpolate, linearFit, rmse } from "./numerics";
import { LARGE_ANGLE_DEG } from "./pendulum";

const PEAK_SEPARATION = f32(0.03);

export class MisconceptionDiagnoser {
  constructor(
    private readonly accurateCurveRmse = 0.1,
    private readonly accuratePeakRmse = 0.08,
  ) {}

  /** Returns [result] with sketchRmse and misconceptionCode filled in. */
  diagnose(
    result: PhysicsResult,
    sketch: SketchPrediction | null,
    massProbe: MassProbeAnswer | null = null,
  ): PhysicsResult {
    if (result.confidenceScore < 0.5 || result.measuredCurvePoints.length === 0) {
      return { ...result, sketchRmse: null, misconceptionCode: "INSUFFICIENT_DATA" };
    }
    const s = sketch === null ? null : toFloatSketch(sketch);
    const usable =
      s !== null &&
      s.experimentType === result.experimentType &&
      (s.predictedPeaks.length > 0 || s.normalizedPoints.length >= 2)
        ? s
        : null;
    const warnings =
      s !== null && s.experimentType !== result.experimentType
        ? [...result.measurementWarnings, "Prediction was drawn for a different experiment and was ignored."]
        : result.measurementWarnings;
    const believesMassMatters = massProbe === "HEAVIER_FASTER";
    const [code, sketchRmse] =
      result.experimentType === "BALL_BOUNCE"
        ? this.diagnoseBounce(result, usable, believesMassMatters)
        : this.diagnosePendulum(result, usable, believesMassMatters);
    return { ...result, sketchRmse, misconceptionCode: code, measurementWarnings: warnings };
  }

  private diagnoseBounce(
    result: PhysicsResult,
    sketch: SketchPrediction | null,
    believesMassMatters: boolean,
  ): [MisconceptionCode, number | null] {
    if (sketch === null) return [probeOnly(believesMassMatters), null];

    const measuredPeaks = extractPeaks(result.measuredCurvePoints, false);
    const predictedPeaks = predictedPeaksOf(sketch, false);
    const curve = curveRmse(sketch.normalizedPoints, result.measuredCurvePoints);
    const peak = peakRmse(predictedPeaks, measuredPeaks);
    const r = curve ?? peak;

    if (predictedPeaks.length > 0 && meanRatio(predictedPeaks) >= 0.95) {
      return ["ENERGY_CONSERVATION_ASSUMED", r];
    }
    const accurate =
      (curve !== null && curve < this.accurateCurveRmse) ||
      (curve === null && peak !== null && peak < this.accuratePeakRmse);
    if (accurate) return [believesMassMatters ? "MASS_FALL_FALLACY" : "ACCURATE_INTUITION", r];
    if (predictedPeaks.length >= 2 && looksLinear([1, ...predictedPeaks])) return ["LINEAR_BOUNCE_DECAY", r];
    if (believesMassMatters) return ["MASS_FALL_FALLACY", r];
    const predictedRatio = predictedPeaks.length > 0 ? meanRatio(predictedPeaks) : null;
    const measuredRatio = measuredPeaks.length > 0 ? meanRatio(measuredPeaks) : null;
    const code: MisconceptionCode =
      predictedRatio !== null && measuredRatio !== null && predictedRatio > measuredRatio + 0.05
        ? "ENERGY_CONSERVATION_ASSUMED"
        : "ACCURATE_INTUITION";
    return [code, r];
  }

  private diagnosePendulum(
    result: PhysicsResult,
    sketch: SketchPrediction | null,
    believesMassMatters: boolean,
  ): [MisconceptionCode, number | null] {
    const measuredPeaks = extractPeaks(result.measuredCurvePoints, true);
    const predictedPeaks = sketch !== null ? predictedPeaksOf(sketch, true) : [];
    const r = sketch === null ? null : peakRmse(predictedPeaks, measuredPeaks);

    const angle = result.releaseAngleDeg;
    const measuredT = result.periodMeasuredSec;
    const idealT = result.periodIdealSec;
    if (angle !== null && measuredT !== null && idealT !== null && angle > LARGE_ANGLE_DEG && measuredT / idealT > 1.005) {
      return ["LARGE_ANGLE_SHM_BREAKDOWN", r];
    }
    if (sketch === null) return [probeOnly(believesMassMatters), null];

    if (r !== null && r < this.accuratePeakRmse) {
      return [believesMassMatters ? "MASS_FALL_FALLACY" : "ACCURATE_INTUITION", r];
    }
    const predictedKeep = keepFraction(predictedPeaks);
    const measuredKeep = keepFraction(measuredPeaks);
    if (predictedKeep !== null && measuredKeep !== null && predictedKeep >= 0.95 && measuredKeep < 0.95) {
      return ["UNDAMPED_IDEAL_EXPECTATION", r];
    }
    if (believesMassMatters) return ["MASS_FALL_FALLACY", r];
    const code: MisconceptionCode =
      predictedKeep !== null && measuredKeep !== null && predictedKeep > measuredKeep + 0.05
        ? "UNDAMPED_IDEAL_EXPECTATION"
        : "ACCURATE_INTUITION";
    return [code, r];
  }
}

/** Kotlin keeps sketch coordinates as 32-bit floats; round once so comparisons match exactly. */
function toFloatSketch(s: SketchPrediction): SketchPrediction {
  return {
    experimentType: s.experimentType,
    normalizedPoints: s.normalizedPoints.map((p) => ({ x: f32(p.x), y: f32(p.y) })),
    predictedPeaks: s.predictedPeaks.map(f32),
  };
}

function probeOnly(believesMassMatters: boolean): MisconceptionCode {
  return believesMassMatters ? "MASS_FALL_FALLACY" : "INSUFFICIENT_DATA";
}

function predictedPeaksOf(sketch: SketchPrediction, absolute: boolean): number[] {
  return sketch.predictedPeaks.length > 0
    ? sketch.predictedPeaks.map((p) => Math.abs(p))
    : extractPeaks(sketch.normalizedPoints, absolute);
}

/** Fraction of the first peak that is left by the last one. */
function keepFraction(peaks: readonly number[]): number | null {
  if (peaks.length < 2 || peaks[0]! <= 0) return null;
  return peaks[peaks.length - 1]! / peaks[0]!;
}

function meanRatio(peaks: readonly number[]): number {
  const seq = [1, ...peaks];
  const ratios: number[] = [];
  for (let i = 0; i + 1 < seq.length; i++) ratios.push(seq[i]! > 1e-6 ? seq[i + 1]! / seq[i]! : 0);
  return average(ratios);
}

/** True when equal steps (y = a + b n) explain the sequence better than y = A rⁿ. */
function looksLinear(seq: readonly number[]): boolean {
  if (seq.length < 3 || seq.some((v) => v <= 0)) return seq.length >= 3 && seq[seq.length - 1]! <= 0.05;
  const x = seq.map((_, i) => i);
  const lin = linearFit(x, seq);
  if (lin === null) return false;
  const logFit = linearFit(
    x,
    seq.map((v) => Math.log(v)),
  );
  if (logFit === null) return false;
  let sseLin = 0;
  let sseGeo = 0;
  for (let i = 0; i < seq.length; i++) {
    const l = lin.slope * x[i]! + lin.intercept;
    const g = Math.exp(logFit.slope * x[i]! + logFit.intercept);
    sseLin += (seq[i]! - l) * (seq[i]! - l);
    sseGeo += (seq[i]! - g) * (seq[i]! - g);
  }
  return lin.slope < 0 && sseLin < sseGeo;
}

/** Local maxima after the release point, at least 0.03 apart in x and above 0.02. */
export function extractPeaks(points: readonly Point2D[], absolute: boolean): number[] {
  if (points.length < 3) return [];
  const sorted = points
    .map((p) => ({ x: f32(p.x), y: f32(p.y) }))
    .sort((a, b) => a.x - b.x);
  const y = sorted.map((p) => (absolute ? Math.abs(p.y) : p.y));
  const peaks: [number, number][] = [];
  for (let i = 1; i < y.length - 1; i++) {
    if (y[i]! > y[i - 1]! && y[i]! >= y[i + 1]! && y[i]! > 0.02) {
      const x = sorted[i]!.x;
      const last = peaks.length > 0 ? peaks[peaks.length - 1]! : null;
      if (last !== null && f32(x - last[0]) < PEAK_SEPARATION) {
        if (y[i]! > last[1]) peaks[peaks.length - 1] = [x, y[i]!];
      } else {
        peaks.push([x, y[i]!]);
      }
    }
  }
  return peaks.map(([, v]) => v);
}

function peakRmse(predicted: readonly number[], measured: readonly number[]): number | null {
  const n = Math.min(predicted.length, measured.length);
  if (n === 0) return null;
  return rmse(predicted.slice(0, n), measured.slice(0, n));
}

/** RMSE of the sketch against the measured curve, over the x range the sketch covers. */
function curveRmse(sketch: readonly Point2D[], measured: readonly Point2D[]): number | null {
  if (sketch.length < 2) return null;
  const s = sketch.slice().sort((a, b) => a.x - b.x);
  const xs = s.map((p) => p.x);
  const ys = s.map((p) => p.y);
  const covered = measured
    .map((p) => ({ x: f32(p.x), y: f32(p.y) }))
    .filter((p) => p.x >= xs[0]! && p.x <= xs[xs.length - 1]!);
  if (covered.length < Math.max(5, Math.floor(measured.length / 4))) return null;
  const predicted = covered.map((p) => interpolate(xs, ys, p.x));
  const actual = covered.map((p) => p.y);
  return rmse(predicted, actual);
}
