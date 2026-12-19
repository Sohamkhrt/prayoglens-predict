/**
 * Port of android/core-physics/.../physics/BouncePhysicsSolver.kt (deterministic bounce solver).
 *
 * - Restitution e: Δt_{n+1}/Δt_n = e, so e = exp(slope of ln Δt_n against n).
 * - Apex heights: h_n = g Δt_n² / 8.
 * - g: one joint least-squares fit h(t) = a τ² + b_k τ + c_k over every complete flight arc of the
 *   calibrated camera track (shared curvature a), g = −2a.
 * - energyLossPct = (1 − e²) · 100.
 */
import type { PhysicsResult, Point2D, TrajectorySample } from "../contracts";
import { formatFixed } from "./format";
import {
  PING_PONG_DIAMETER_M,
  STANDARD_G,
  clamp,
  f32,
  leastSquares,
  linearFit,
  rSquared as rSquaredOf,
} from "./numerics";

export interface BounceInput {
  impactTimesSec?: readonly number[];
  trajectory?: readonly TrajectorySample[];
  pxPerMeter?: number | null;
  floorYPx?: number | null;
  ballDiameterM?: number;
  fps?: number;
}

interface RestitutionFit {
  e: number;
  rSquared: number;
  count: number;
}

type Duration = readonly [index: number, duration: number];

export class BouncePhysicsSolver {
  constructor(private readonly curveResolution: number = 240) {}

  solve(input: BounceInput): PhysicsResult {
    const fps = input.fps ?? 60;
    const warnings: string[] = [];
    const audioImpacts = sanitizeImpacts(input.impactTimesSec ?? []);
    const track = VisionTrack.from(input, warnings);

    const segmentTimes =
      audioImpacts.length >= 2 ? audioImpacts : track !== null ? track.detectImpacts() : [];
    const arcFit = track !== null ? fitArcs(track, segmentTimes, fps) : null;

    const audioE =
      audioImpacts.length >= 3
        ? restitutionFromDurations(intervals(audioImpacts).map((d, i) => [i, d] as const))
        : null;
    const visionE = arcFit !== null ? restitutionFromDurations(arcFit.durations) : null;
    if (audioImpacts.length >= 1 && audioImpacts.length <= 2) {
      warnings.push(
        `Only ${audioImpacts.length} bounce sound(s) detected; at least 3 are needed for timing-based restitution.`,
      );
    }

    const eFit = audioE ?? visionE;
    if (eFit === null) {
      warnings.push("Need at least 3 bounce impacts (2 flight intervals) to measure restitution.");
      return abstain(warnings);
    }
    const disagree = audioE !== null && visionE !== null && Math.abs(audioE.e - visionE.e) > 0.05;
    if (disagree) {
      warnings.push(
        `Sound timing and camera tracking disagree on restitution (${formatFixed(audioE!.e, 2)} vs ${formatFixed(visionE!.e, 2)}).`,
      );
    }
    const e = eFit.e;
    if (!(e > 0.05 && e < 0.99)) {
      warnings.push(
        `Measured restitution ${formatFixed(e, 2)} is outside the physical range for a bounce (0 < e < 1); check for missed or extra impacts.`,
      );
      return abstain(warnings, 0.2);
    }

    const gMeasured = arcFit?.g ?? null;
    if (gMeasured === null) {
      warnings.push("g not measured (no calibrated camera track); heights use standard gravity 9.81 m/s².");
    } else if (Math.abs(gMeasured / STANDARD_G - 1) > 0.15) {
      warnings.push(`Measured g = ${formatFixed(gMeasured, 2)} m/s² is far from 9.81; check the in-plane calibration.`);
    }
    const gUsed = gMeasured !== null && gMeasured > 0 ? gMeasured : STANDARD_G;

    const impacts = audioImpacts.length >= 3 ? audioImpacts : segmentTimes;
    const flightTimes = intervals(impacts);
    const apexHeights = flightTimes.map((t) => (gUsed * t * t) / 8);
    if (apexHeights.length === 0) return abstain(warnings);
    const firstApex = apexHeights[0]!;
    const before = track?.maxHeightBefore(impacts[0]!) ?? null;
    const dropHeight = before !== null && before > firstApex ? before : firstApex / (e * e);

    const rSquared = arcFit !== null ? arcFit.rSquared : eFit.count >= 3 ? eFit.rSquared : 1;
    let confidence = (flightTimes.length >= 3 ? 0.95 : 0.75) * clamp(rSquared, 0, 1);
    if (gMeasured !== null && Math.abs(gMeasured / STANDARD_G - 1) > 0.15) confidence *= 0.6;
    if (disagree) confidence *= 0.8;
    if (confidence < 0.5) {
      warnings.push(`Measurement is too noisy to trust (fit quality R² = ${formatFixed(rSquared, 2)}).`);
      return abstain(warnings, confidence);
    }

    const { measured, ideal } = this.buildCurves(impacts, flightTimes, dropHeight, gUsed);
    return {
      experimentType: "BALL_BOUNCE",
      gMeasured,
      restitutionE: e,
      energyLossPct: (1 - e * e) * 100,
      dampingGamma: null,
      releaseAngleDeg: null,
      periodMeasuredSec: null,
      periodIdealSec: null,
      rSquared,
      sketchRmse: null,
      idealCurvePoints: ideal,
      measuredCurvePoints: measured,
      misconceptionCode: "INSUFFICIENT_DATA",
      confidenceScore: confidence,
      measurementWarnings: warnings,
    };
  }

  /** Apex height after each measured impact, h_n = g Δt_n² / 8 (m). */
  apexHeights(impactTimesSec: readonly number[], g: number = STANDARD_G): number[] {
    return intervals(sanitizeImpacts(impactTimesSec)).map((t) => (g * t * t) / 8);
  }

  private buildCurves(
    impacts: readonly number[],
    flights: readonly number[],
    dropHeight: number,
    g: number,
  ): { measured: Point2D[]; ideal: Point2D[] } {
    const fallTime = Math.sqrt((2 * dropHeight) / g);
    const tStart = impacts[0]! - fallTime;
    const tEnd = impacts[impacts.length - 1]!;
    const idealPeriod = 2 * fallTime;
    const n = Math.max(this.curveResolution, 16);
    const measured: Point2D[] = [];
    const ideal: Point2D[] = [];
    for (let i = 0; i < n; i++) {
      const x = i / (n - 1);
      const t = tStart + x * (tEnd - tStart);
      let hMeasured: number;
      let hIdeal: number;
      if (t < impacts[0]!) {
        const tau = t - tStart;
        hMeasured = dropHeight - 0.5 * g * tau * tau;
        hIdeal = hMeasured;
      } else {
        let last = -1;
        for (let j = 0; j < impacts.length; j++) if (impacts[j]! <= t) last = j;
        let k = Math.min(last, flights.length - 1);
        if (k < 0) k = 0;
        const tau = t - impacts[k]!;
        hMeasured = 0.5 * g * tau * (flights[k]! - tau);
        const tauIdeal = (t - impacts[0]!) % idealPeriod;
        hIdeal = 0.5 * g * tauIdeal * (idealPeriod - tauIdeal);
      }
      measured.push({ x: f32(x), y: f32(clamp(hMeasured / dropHeight, 0, 1)) });
      ideal.push({ x: f32(x), y: f32(clamp(hIdeal / dropHeight, 0, 1)) });
    }
    return { measured, ideal };
  }
}

/** Finite, sorted, de-duplicated; impacts closer than the 90 ms refractory window are echoes. */
export function sanitizeImpacts(raw: readonly number[]): number[] {
  const sorted = raw.filter((t) => Number.isFinite(t) && t >= 0).sort((a, b) => a - b);
  const out: number[] = [];
  for (const t of sorted) if (out.length === 0 || t - out[out.length - 1]! >= 0.09) out.push(t);
  return out;
}

function intervals(impacts: readonly number[]): number[] {
  const out: number[] = [];
  for (let i = 0; i + 1 < impacts.length; i++) out.push(impacts[i + 1]! - impacts[i]!);
  return out;
}

/** [durations] are (index, duration) pairs; index gaps from skipped arcs are allowed. */
function restitutionFromDurations(durations: readonly Duration[]): RestitutionFit | null {
  const valid = durations.filter(([, d]) => d > 0 && Number.isFinite(d));
  if (valid.length < 2) return null;
  const x = valid.map(([i]) => i);
  const y = valid.map(([, d]) => Math.log(d));
  const fit = linearFit(x, y);
  if (fit === null) return null;
  return { e: Math.exp(fit.slope), rSquared: fit.rSquared, count: valid.length };
}

function abstain(warnings: string[], confidence = 0): PhysicsResult {
  return {
    experimentType: "BALL_BOUNCE",
    gMeasured: null,
    restitutionE: null,
    energyLossPct: null,
    dampingGamma: null,
    releaseAngleDeg: null,
    periodMeasuredSec: null,
    periodIdealSec: null,
    rSquared: 0,
    sketchRmse: null,
    idealCurvePoints: [],
    measuredCurvePoints: [],
    misconceptionCode: "INSUFFICIENT_DATA",
    confidenceScore: Math.min(confidence, 0.49),
    measurementWarnings: warnings,
  };
}

/** Calibrated track: time (s) and ball-bottom height above the contact level (m). */
class VisionTrack {
  constructor(
    readonly t: number[],
    readonly h: number[],
  ) {}

  maxHeightBefore(time: number): number | null {
    let best: number | null = null;
    for (let i = 0; i < this.t.length; i++) {
      if (this.t[i]! < time && (best === null || this.h[i]! > best)) best = this.h[i]!;
    }
    return best;
  }

  /** Impacts = local minima near the contact level, merged within 80 ms. */
  detectImpacts(): number[] {
    const { t, h } = this;
    if (h.length < 5) return [];
    const maxH = Math.max(...h);
    const threshold = 0.1 * maxH + 0.01;
    const candidates: number[] = [];
    for (let i = 1; i < h.length - 1; i++) {
      if (h[i]! <= h[i - 1]! && h[i]! <= h[i + 1]! && h[i]! < threshold) candidates.push(i);
    }
    const merged: number[] = [];
    for (const i of candidates) {
      const last = merged.length > 0 ? merged[merged.length - 1]! : null;
      if (last !== null && t[i]! - t[last]! < 0.08) {
        if (h[i]! < h[last]!) merged[merged.length - 1] = i;
      } else {
        merged.push(i);
      }
    }
    return merged.map((i) => t[i]!);
  }

  static from(input: BounceInput, warnings: string[]): VisionTrack | null {
    const trajectory = input.trajectory ?? [];
    if (trajectory.length === 0) return null;
    const ppm = input.pxPerMeter ?? null;
    if (ppm === null || !(ppm > 0) || !Number.isFinite(ppm)) {
      warnings.push("Camera track ignored: no in-plane calibration (pixels per meter).");
      return null;
    }
    const valid = trajectory
      .filter((s) => isFiniteNum(s.xPx) && isFiniteNum(s.yPx) && Number.isFinite(s.tSec))
      .slice()
      .sort((a, b) => a.tSec - b.tSec);
    const dropped = trajectory.length - valid.length;
    if (dropped > 0) warnings.push(`${dropped} camera frame(s) were dropped or blurred and were skipped.`);
    if (valid.length < 10) {
      warnings.push(`Camera track too short to use (${valid.length} usable frames).`);
      return null;
    }
    const radius = (input.ballDiameterM ?? PING_PONG_DIAMETER_M) / 2;
    const floor = input.floorYPx ?? null;
    let heights: number[];
    if (floor !== null && Number.isFinite(floor)) {
      heights = valid.map((s) => (floor - s.yPx!) / ppm - radius);
    } else {
      let lowest = -Infinity;
      for (const s of valid) if (s.yPx! > lowest) lowest = s.yPx!;
      heights = valid.map((s) => (lowest - s.yPx!) / ppm);
    }
    return new VisionTrack(
      valid.map((s) => s.tSec),
      heights,
    );
  }
}

function isFiniteNum(v: number | null | undefined): v is number {
  return typeof v === "number" && Number.isFinite(v);
}

interface ArcFit {
  g: number;
  rSquared: number;
  durations: Duration[];
}

/** Joint fit with shared curvature over every complete arc between consecutive impacts. */
function fitArcs(track: VisionTrack, impacts: readonly number[], fps: number): ArcFit | null {
  if (impacts.length < 2) return null;
  const margin = 1.5 / fps;
  const arcs: { index: number; mid: number; samples: number[] }[] = [];
  for (let k = 0; k < impacts.length - 1; k++) {
    const lo = impacts[k]! + margin;
    const hi = impacts[k + 1]! - margin;
    const idx: number[] = [];
    for (let i = 0; i < track.t.length; i++) if (track.t[i]! > lo && track.t[i]! < hi) idx.push(i);
    if (idx.length >= 5) arcs.push({ index: k, mid: 0.5 * (impacts[k]! + impacts[k + 1]!), samples: idx });
  }
  if (arcs.length === 0) return null;
  const p = 1 + 2 * arcs.length;
  const rows: number[][] = [];
  const ys: number[] = [];
  arcs.forEach((arc, j) => {
    for (const i of arc.samples) {
      const tau = track.t[i]! - arc.mid;
      const row = new Array<number>(p).fill(0);
      row[0] = tau * tau;
      row[1 + 2 * j] = tau;
      row[2 + 2 * j] = 1;
      rows.push(row);
      ys.push(track.h[i]!);
    }
  });
  const beta = leastSquares(rows, ys);
  if (beta === null) return null;
  const fitted = rows.map((row) => {
    let s = 0;
    for (let c = 0; c < row.length; c++) s += row[c]! * beta[c]!;
    return s;
  });
  const a = beta[0]!;
  if (!(a < 0)) return null;
  const durations: Duration[] = [];
  arcs.forEach((arc, j) => {
    const b = beta[1 + 2 * j]!;
    const c = beta[2 + 2 * j]!;
    const disc = b * b - 4 * a * c;
    if (disc > 0) durations.push([arc.index, Math.sqrt(disc) / Math.abs(a)]);
  });
  return { g: -2 * a, rSquared: rSquaredOf(ys, fitted), durations };
}
