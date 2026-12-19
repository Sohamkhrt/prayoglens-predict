/**
 * Port of android/app/.../sketch/SketchMath.kt: pure geometry for the prediction canvas.
 *
 * Normalized curve space (shared with SketchPrediction and PhysicsResult):
 *   Bounce: x 0..1 = time across the capture window, y 0 (floor) .. 1 (release height).
 *   Pendulum: y −1..1 = θ/θ0.
 */
import type { ExperimentType, Point2D, SketchPrediction } from "../contracts";
import { clamp, f32 } from "../physics/numerics";

export const CURVE_SAMPLES = 200;

/** Maps between normalized curve space and a plot rectangle on screen (y-down pixels). */
export class PlotFrame {
  constructor(
    readonly left: number,
    readonly top: number,
    readonly width: number,
    readonly height: number,
    readonly type: ExperimentType,
  ) {}

  get right(): number {
    return this.left + this.width;
  }
  get bottom(): number {
    return this.top + this.height;
  }
  private get signed(): boolean {
    return this.type === "DAMPED_PENDULUM";
  }

  toScreen(p: Point2D): Point2D {
    const sx = this.left + p.x * this.width;
    const sy = this.signed ? this.top + this.height / 2 - (p.y * this.height) / 2 : this.bottom - p.y * this.height;
    return { x: sx, y: sy };
  }

  toNormalized(sx: number, sy: number): Point2D {
    const x = clamp((sx - this.left) / this.width, 0, 1);
    const y = this.signed
      ? clamp((this.top + this.height / 2 - sy) / (this.height / 2), -1, 1)
      : clamp((this.bottom - sy) / this.height, 0, 1);
    return { x, y };
  }

  /** Plot area inside a canvas, leaving room for axis labels. */
  static inset(canvasWidth: number, canvasHeight: number, type: ExperimentType, margin: number): PlotFrame {
    return new PlotFrame(margin, margin, Math.max(1, canvasWidth - 2 * margin), Math.max(1, canvasHeight - 2 * margin), type);
  }
}

function cr(p0: number, p1: number, p2: number, p3: number, t: number): number {
  const t2 = t * t;
  const t3 = t2 * t;
  return 0.5 * (2 * p1 + (-p0 + p2) * t + (2 * p0 - 5 * p1 + 4 * p2 - p3) * t2 + (-p0 + 3 * p1 - 3 * p2 + p3) * t3);
}

/** Uniform Catmull-Rom spline through [points] (endpoints duplicated); passes through every point. */
export function catmullRom(points: readonly Point2D[], samplesPerSegment = 8): Point2D[] {
  if (samplesPerSegment < 1) throw new Error("samplesPerSegment must be at least 1");
  if (points.length < 3) return points.slice();
  const out: Point2D[] = [];
  for (let i = 0; i < points.length - 1; i++) {
    const p0 = points[Math.max(0, i - 1)]!;
    const p1 = points[i]!;
    const p2 = points[i + 1]!;
    const p3 = points[Math.min(points.length - 1, i + 2)]!;
    for (let k = 0; k < samplesPerSegment; k++) {
      const t = k / samplesPerSegment;
      out.push({ x: cr(p0.x, p1.x, p2.x, p3.x, t), y: cr(p0.y, p1.y, p2.y, p3.y, t) });
    }
  }
  out.push(points[points.length - 1]!);
  return out;
}

/**
 * Raw normalized finger points → a clean function of time: drops back-tracking in x, smooths with
 * Catmull-Rom, clamps to the valid range and resamples to CURVE_SAMPLES evenly spaced x values.
 */
export function cleanStroke(raw: readonly Point2D[], type: ExperimentType): Point2D[] {
  const forward: Point2D[] = [];
  for (const p of raw) {
    if (!Number.isFinite(p.x) || !Number.isFinite(p.y)) continue;
    const last = forward[forward.length - 1];
    if (last === undefined || p.x > last.x + 1e-4) forward.push(p);
  }
  if (forward.length < 2) return [];
  const mono: Point2D[] = [];
  for (const p of catmullRom(forward)) if (mono.length === 0 || p.x > mono[mono.length - 1]!.x) mono.push(p);
  const lo = type === "DAMPED_PENDULUM" ? -1 : 0;
  const x0 = mono[0]!.x;
  const x1 = mono[mono.length - 1]!.x;
  if (x1 - x0 < 1e-3) return [];
  const out: Point2D[] = [];
  let j = 0;
  for (let i = 0; i < CURVE_SAMPLES; i++) {
    const x = x0 + ((x1 - x0) * i) / (CURVE_SAMPLES - 1);
    while (j < mono.length - 2 && mono[j + 1]!.x < x) j++;
    const a = mono[j]!;
    const b = mono[j + 1]!;
    const u = b.x - a.x <= 0 ? 0 : clamp((x - a.x) / (b.x - a.x), 0, 1);
    out.push({ x: f32(x), y: f32(clamp(a.y + (b.y - a.y) * u, lo, 1)) });
  }
  return out;
}

/** A drawn-curve prediction. Peaks are left for the diagnoser to extract from the curve. */
export function fromStroke(raw: readonly Point2D[], type: ExperimentType): SketchPrediction | null {
  const curve = cleanStroke(raw, type);
  if (curve.length < 2) return null;
  return { experimentType: type, normalizedPoints: curve, predictedPeaks: [] };
}

/** A peak-marker prediction ("tap how high each bounce/swing reaches"), ordered by tap x. */
export function fromPeakTaps(taps: readonly Point2D[], type: ExperimentType): SketchPrediction | null {
  const peaks = taps
    .slice()
    .sort((a, b) => a.x - b.x)
    .map((p) => f32(clamp(Math.abs(p.y), 0, 1)))
    .filter((v) => v > 0);
  if (peaks.length === 0) return null;
  return { experimentType: type, normalizedPoints: [], predictedPeaks: peaks };
}

/**
 * Accessible prediction without drawing: each bounce (or half-swing) keeps [keepFraction] of the
 * previous one.
 */
export function fromKeepFraction(keepFraction: number, type: ExperimentType, count = 5): SketchPrediction {
  const k = f32(clamp(keepFraction, 0, 1));
  const peaks = Array.from({ length: count }, (_, i) => f32(Math.pow(k, i + 1)));
  return { experimentType: type, normalizedPoints: curveFromPeaks(peaks, type), predictedPeaks: peaks };
}

/**
 * A display curve for a peaks-only prediction. Bounce: fall from 1, then parabolic arcs whose widths
 * scale with √peak (flight time ∝ √height). Pendulum: alternating half-swings.
 */
export function curveFromPeaks(peaks: readonly number[], type: ExperimentType): Point2D[] {
  if (peaks.length === 0) return [];
  const out: Point2D[] = [];
  if (type === "BALL_BOUNCE") {
    const segs = [1, ...peaks.map((p) => 2 * Math.sqrt(Math.max(p, 0)))];
    const total = segs.reduce((a, b) => a + b, 0);
    for (let i = 0; i < CURVE_SAMPLES; i++) {
      const x = i / (CURVE_SAMPLES - 1);
      let t = x * total;
      let k = 0;
      while (k < segs.length - 1 && t > segs[k]!) {
        t -= segs[k]!;
        k++;
      }
      const u = clamp(t / segs[k]!, 0, 1);
      const y = k === 0 ? 1 - u * u : 4 * peaks[k - 1]! * u * (1 - u);
      out.push({ x: f32(x), y: f32(y) });
    }
  } else {
    const amps = [1, ...peaks];
    for (let i = 0; i < CURVE_SAMPLES; i++) {
      const x = i / (CURVE_SAMPLES - 1);
      const phase = x * peaks.length; // one half-swing per peak
      const k = Math.min(Math.floor(phase), peaks.length - 1);
      const u = phase - k;
      const a = amps[k]! + (amps[k + 1]! - amps[k]!) * u;
      out.push({ x: f32(x), y: f32(a * Math.cos(Math.PI * phase)) });
    }
  }
  return out;
}

/** The curve to draw for any prediction (drawn curve if present, else synthesized from peaks). */
export function displayCurve(sketch: SketchPrediction | null): Point2D[] {
  if (sketch === null) return [];
  if (sketch.normalizedPoints.length >= 2) return sketch.normalizedPoints;
  return curveFromPeaks(sketch.predictedPeaks, sketch.experimentType);
}

/** x positions (0..1) where a non-negative bounce curve touches the floor. */
export function floorTouches(points: readonly Point2D[], threshold = 0.03): number[] {
  if (points.length < 3) return [];
  const s = points.slice().sort((a, b) => a.x - b.x);
  const out: number[] = [];
  for (let i = 1; i < s.length - 1; i++) {
    if (s[i]!.y < threshold && s[i]!.y <= s[i - 1]!.y && s[i]!.y < s[i + 1]!.y) out.push(s[i]!.x);
  }
  return out;
}
