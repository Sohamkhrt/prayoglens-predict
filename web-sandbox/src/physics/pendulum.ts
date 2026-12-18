/**
 * Port of android/core-physics/.../physics/PendulumPhysicsSolver.kt (deterministic damped pendulum).
 *
 * 1. θ(t) = atan2(x − x_pivot, y − y_pivot) from the calibrated track.
 * 2. Release from the 1-second static lock, back-dated by the time needed to leave the lock band.
 * 3. Period from zero crossings, each half-swing corrected to its small-angle value.
 * 4. Damping γ from the slope of ln A_k against time.
 * 5. g = L (ω_d² + γ²) with ω_d = 2π / T0.
 */
import type { PhysicsResult, Point2D, TrajectorySample } from "../contracts";
import { formatFixed } from "./format";
import {
  DEGREES_TO_RADIANS,
  RADIANS_TO_DEGREES,
  STANDARD_G,
  average,
  clamp,
  f32,
  interpolate,
  leastSquares,
  linearFit,
  median,
  rSquared as rSquaredOf,
} from "./numerics";

export interface PendulumInput {
  samples: readonly TrajectorySample[];
  pivotPx: Point2D | null;
  pxPerMeter: number | null;
  lengthM?: number | null;
}

export interface ReleaseLock {
  releaseTimeSec: number;
  theta0Rad: number;
  firstMovingIndex: number;
  hadStaticLock: boolean;
}

/** Release angle above which the small-angle (SHM) approximation is flagged. */
export const LARGE_ANGLE_DEG = 15;

/** Ratio of the true period to the small-angle period at amplitude [a] (radians). */
export function largeAngleFactor(a: number): number {
  return 1 + Math.pow(a, 2) / 16 + (11 * Math.pow(a, 4)) / 3072 + (173 * Math.pow(a, 6)) / 737280;
}

type Valid = TrajectorySample & { xPx: number; yPx: number };

function validSamples(samples: readonly TrajectorySample[]): Valid[] {
  return samples
    .filter(
      (s): s is Valid =>
        typeof s.xPx === "number" &&
        Number.isFinite(s.xPx) &&
        typeof s.yPx === "number" &&
        Number.isFinite(s.yPx) &&
        Number.isFinite(s.tSec),
    )
    .slice()
    .sort((a, b) => a.tSec - b.tSec);
}

export class PendulumPhysicsSolver {
  constructor(private readonly curveResolution: number = 360) {}

  solve(input: PendulumInput): PhysicsResult {
    const warnings: string[] = [];
    const pivot = input.pivotPx;
    const ppm = input.pxPerMeter;
    if (pivot === null) {
      warnings.push("No pivot locked; hold the ID badge still for one second before release.");
      return abstain(warnings);
    }
    if (ppm === null || !(ppm > 0) || !Number.isFinite(ppm)) {
      warnings.push("No in-plane calibration (pixels per meter).");
      return abstain(warnings);
    }
    const px = f32(pivot.x);
    const py = f32(pivot.y);
    const valid = validSamples(input.samples);
    const dropped = input.samples.length - valid.length;
    if (dropped > 0) warnings.push(`${dropped} camera frame(s) were dropped or blurred and were skipped.`);
    if (valid.length < 30) {
      warnings.push(`Camera track too short to use (${valid.length} usable frames).`);
      return abstain(warnings);
    }

    const t = valid.map((s) => s.tSec);
    const theta = valid.map((s) => Math.atan2(s.xPx - px, s.yPx - py));
    const length = input.lengthM ?? median(valid.map((s) => Math.hypot(s.xPx - px, s.yPx - py) / ppm));
    if (!(length >= 0.05 && length <= 5)) {
      warnings.push(`Pendulum length ${formatFixed(length, 2)} m is outside 0.05–5 m; check the pivot lock.`);
      return abstain(warnings);
    }

    // ---- Release detection ----
    const lock = findRelease(t, theta, length);
    if (lock === null) {
      warnings.push("The pendulum never left the pre-release lock.");
      return abstain(warnings);
    }
    if (!lock.hadStaticLock) {
      warnings.push("No steady pre-release lock detected; release angle is taken from the first frame.");
    }
    const releaseIndex = lock.firstMovingIndex;
    const releaseTime = lock.releaseTimeSec;
    const theta0 = lock.theta0Rad;
    const releaseAngleDeg = Math.abs(theta0 * RADIANS_TO_DEGREES);
    if (releaseAngleDeg < 2) {
      warnings.push(`Release angle is too small to measure reliably (${formatFixed(releaseAngleDeg, 1)}°).`);
      return abstain(warnings);
    }

    // ---- Post-release analysis ----
    const idx: number[] = [];
    for (let i = releaseIndex; i < valid.length; i++) if (t[i]! >= releaseTime) idx.push(i);
    const tau = idx.map((i) => t[i]! - releaseTime);
    const th = idx.map((i) => theta[i]!);
    const dt = tau.length > 1 ? (tau[tau.length - 1]! - tau[0]!) / (tau.length - 1) : 0;

    const crossings = zeroCrossings(tau, th, 3.5 * dt);
    const twoSwings = "Need at least two full half-swings after release to measure the period.";
    if (crossings.length < 3) {
      warnings.push(twoSwings);
      return abstain(warnings);
    }
    const halfSwings: { duration: number; peak: number; peakTime: number }[] = [];
    for (let c = 0; c + 1 < crossings.length; c++) {
      const a = crossings[c]!;
      const b = crossings[c + 1]!;
      const inside: number[] = [];
      for (let i = 0; i < tau.length; i++) if (tau[i]! > a && tau[i]! < b) inside.push(i);
      if (inside.length < 3) continue;
      let m = inside[0]!;
      for (const i of inside) if (Math.abs(th[i]!) > Math.abs(th[m]!)) m = i;
      const [peak, peakTime] = refinePeak(tau, th, m);
      halfSwings.push({ duration: b - a, peak, peakTime });
    }
    if (halfSwings.length < 2) {
      warnings.push(twoSwings);
      return abstain(warnings);
    }

    const periodRaw = 2 * average(halfSwings.map((h) => h.duration));
    const periodSmallAngle = 2 * average(halfSwings.map((h) => h.duration / largeAngleFactor(h.peak)));

    const decayT = [0, ...halfSwings.map((h) => h.peakTime)];
    const decayLnA = [Math.log(Math.abs(theta0)), ...halfSwings.map((h) => Math.log(h.peak))];
    const decayFit = linearFit(decayT, decayLnA);
    let gamma = -(decayFit?.slope ?? 0);
    if (gamma < 0) {
      warnings.push("Swing amplitude did not decay measurably; damping set to zero.");
      gamma = 0;
    }

    const omegaD = (2 * Math.PI) / periodSmallAngle;
    const gMeasured = length * (omegaD * omegaD + gamma * gamma);
    const periodIdeal = 2 * Math.PI * Math.sqrt(length / STANDARD_G);

    if (releaseAngleDeg > LARGE_ANGLE_DEG) {
      warnings.push(
        `Large release angle (${formatFixed(releaseAngleDeg, 0)}°): the small-angle formula 2π√(L/g) predicts ` +
          `${formatFixed(periodIdeal, 2)} s but the swing took ${formatFixed(periodRaw, 2)} s ` +
          `(${formatFixed((periodRaw / periodIdeal - 1) * 100, 1)}% longer).`,
      );
    }
    if (Math.abs(gMeasured / STANDARD_G - 1) > 0.15) {
      warnings.push(`Measured g = ${formatFixed(gMeasured, 2)} m/s² is far from 9.81; check the length and calibration.`);
    }

    // Goodness of fit of θ(τ) = e^(−γτ)(C cos ωτ + S sin ωτ), ω from the raw period.
    const omegaRaw = (2 * Math.PI) / periodRaw;
    const rows = tau.map((x) => {
      const env = Math.exp(-gamma * x);
      return [env * Math.cos(omegaRaw * x), env * Math.sin(omegaRaw * x)];
    });
    const cs = leastSquares(rows, th);
    const rSquared =
      cs === null ? 0 : rSquaredOf(th, rows.map((r) => r[0]! * cs[0]! + r[1]! * cs[1]!));

    let confidence = (halfSwings.length >= 4 ? 0.95 : 0.7) * rSquared;
    if (Math.abs(gMeasured / STANDARD_G - 1) > 0.15) confidence *= 0.6;
    if (confidence < 0.5) {
      warnings.push(`Measurement is too noisy to trust (fit quality R² = ${formatFixed(rSquared, 2)}).`);
      return abstain(warnings, confidence);
    }

    const window = tau[tau.length - 1]!;
    const sign = theta0 >= 0 ? 1 : -1;
    const n = Math.max(this.curveResolution, 16);
    const measured: Point2D[] = [];
    const ideal: Point2D[] = [];
    for (let i = 0; i < n; i++) {
      const x = i / (n - 1);
      const time = x * window;
      const y = (sign * interpolate(tau, th, time)) / Math.abs(theta0);
      measured.push({ x: f32(x), y: f32(clamp(y, -1, 1)) });
      ideal.push({ x: f32(x), y: f32(Math.cos((2 * Math.PI * time) / periodIdeal)) });
    }

    return {
      experimentType: "DAMPED_PENDULUM",
      gMeasured,
      restitutionE: null,
      energyLossPct: null,
      dampingGamma: gamma,
      releaseAngleDeg,
      periodMeasuredSec: periodRaw,
      periodIdealSec: periodIdeal,
      rSquared,
      sketchRmse: null,
      idealCurvePoints: ideal,
      measuredCurvePoints: measured,
      misconceptionCode: "INSUFFICIENT_DATA",
      confidenceScore: confidence,
      measurementWarnings: warnings,
    };
  }

  /** Release detection only (exposed for playback and tests). */
  detectRelease(input: PendulumInput): ReleaseLock | null {
    const pivot = input.pivotPx;
    if (pivot === null) return null;
    const ppm = input.pxPerMeter;
    if (ppm === null || !(ppm > 0) || !Number.isFinite(ppm)) return null;
    const px = f32(pivot.x);
    const py = f32(pivot.y);
    const valid = validSamples(input.samples);
    if (valid.length < 15) return null;
    const t = valid.map((s) => s.tSec);
    const theta = valid.map((s) => Math.atan2(s.xPx - px, s.yPx - py));
    const length = input.lengthM ?? median(valid.map((s) => Math.hypot(s.xPx - px, s.yPx - py) / ppm));
    return findRelease(t, theta, length);
  }
}

function findRelease(t: number[], theta: number[], length: number): ReleaseLock | null {
  const lockCount = Math.min(15, theta.length);
  const lockWindow = theta.slice(0, lockCount);
  const hold = median(lockWindow);
  let spread = -Infinity;
  for (const v of lockWindow) spread = Math.max(spread, Math.abs(v - hold));
  if (spread > 1 * DEGREES_TO_RADIANS) {
    return { releaseTimeSec: t[0]!, theta0Rad: theta[0]!, firstMovingIndex: 0, hadStaticLock: false };
  }
  const band = Math.max(0.4 * DEGREES_TO_RADIANS, 3 * spread);
  const firstMoving = theta.findIndex((v) => Math.abs(v - hold) > band);
  if (firstMoving < 0) return null;
  // Starting from rest, |θ − θ0| ≈ |θ0| ω² τ² / 2; back-date the first moving frame by that lag.
  const omega2 = STANDARD_G / length;
  const lag = Math.sqrt((2 * band) / Math.max(Math.abs(hold) * omega2, 1e-9));
  return {
    releaseTimeSec: Math.max(t[0]!, t[firstMoving]! - lag),
    theta0Rad: hold,
    firstMovingIndex: firstMoving,
    hadStaticLock: true,
  };
}

function zeroCrossings(t: number[], y: number[], maxGap: number): number[] {
  const out: number[] = [];
  for (let i = 0; i < t.length - 1; i++) {
    if (t[i + 1]! - t[i]! > maxGap) continue;
    const a = y[i]!;
    const b = y[i + 1]!;
    if ((a > 0 && b <= 0) || (a < 0 && b >= 0)) {
      const tc = t[i]! + ((t[i + 1]! - t[i]!) * a) / (a - b);
      if (out.length === 0 || tc - out[out.length - 1]! > 0.15) out.push(tc);
    }
  }
  return out;
}

/** Parabolic refinement of the |θ| peak at sample [m]; returns [peak, time]. */
function refinePeak(t: number[], y: number[], m: number): [number, number] {
  const y0 = Math.abs(y[m]!);
  if (m === 0 || m === y.length - 1) return [y0, t[m]!];
  const ym = Math.abs(y[m - 1]!);
  const yp = Math.abs(y[m + 1]!);
  const denom = ym - 2 * y0 + yp;
  if (denom >= 0) return [y0, t[m]!];
  const p = clamp((0.5 * (ym - yp)) / denom, -0.5, 0.5);
  const peak = y0 - 0.25 * (ym - yp) * p;
  const step = 0.5 * (t[m + 1]! - t[m - 1]!);
  return [peak, t[m]! + p * step];
}

function abstain(warnings: string[], confidence = 0): PhysicsResult {
  return {
    experimentType: "DAMPED_PENDULUM",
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
