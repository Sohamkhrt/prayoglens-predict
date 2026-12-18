/**
 * Port of android/core-physics/.../physics/Numerics.kt. Same algorithms and the same order of
 * floating-point operations, so results agree with Kotlin to the last few ulps.
 */

/** Standard gravity used for textbook (ideal) curves. Measured g never comes from here. */
export const STANDARD_G = 9.81;

/** Official table-tennis ball diameter (m). */
export const PING_PONG_DIAMETER_M = 0.04;

/** Java's Math.toRadians / Math.toDegrees constants. */
export const DEGREES_TO_RADIANS = 0.017453292519943295;
export const RADIANS_TO_DEGREES = 57.29577951308232;

/** Kotlin Float: every Point2D coordinate and sketch peak is a 32-bit float. */
export const f32 = Math.fround;

export function clamp(v: number, lo: number, hi: number): number {
  return v < lo ? lo : v > hi ? hi : v;
}

export function average(values: ArrayLike<number>): number {
  if (values.length === 0) return NaN;
  let s = 0;
  for (let i = 0; i < values.length; i++) s += values[i]!;
  return s / values.length;
}

/** Solves A x = b by Gaussian elimination with partial pivoting. Returns null if singular. */
export function solve(a: number[][], b: number[]): number[] | null {
  const n = b.length;
  const m = a.map((row) => row.slice());
  const v = b.slice();
  for (let col = 0; col < n; col++) {
    let pivot = col;
    for (let r = col + 1; r < n; r++) if (Math.abs(m[r]![col]!) > Math.abs(m[pivot]![col]!)) pivot = r;
    if (Math.abs(m[pivot]![col]!) < 1e-12) return null;
    if (pivot !== col) {
      const tmp = m[pivot]!;
      m[pivot] = m[col]!;
      m[col] = tmp;
      const tv = v[pivot]!;
      v[pivot] = v[col]!;
      v[col] = tv;
    }
    for (let r = col + 1; r < n; r++) {
      const f = m[r]![col]! / m[col]![col]!;
      if (f === 0) continue;
      for (let c = col; c < n; c++) m[r]![c] = m[r]![c]! - f * m[col]![c]!;
      v[r] = v[r]! - f * v[col]!;
    }
  }
  const x = new Array<number>(n).fill(0);
  for (let r = n - 1; r >= 0; r--) {
    let s = v[r]!;
    for (let c = r + 1; c < n; c++) s -= m[r]![c]! * x[c]!;
    x[r] = s / m[r]![r]!;
  }
  return x.every(Number.isFinite) ? x : null;
}

/** Ordinary least squares via the normal equations. [rows] are design-matrix rows. */
export function leastSquares(rows: number[][], y: ArrayLike<number>): number[] | null {
  if (rows.length === 0) return null;
  const p = rows[0]!.length;
  if (rows.length < p) return null;
  const ata = Array.from({ length: p }, () => new Array<number>(p).fill(0));
  const aty = new Array<number>(p).fill(0);
  rows.forEach((row, i) => {
    for (let r = 0; r < p; r++) {
      aty[r] = aty[r]! + row[r]! * y[i]!;
      for (let c = 0; c < p; c++) ata[r]![c] = ata[r]![c]! + row[r]! * row[c]!;
    }
  });
  return solve(ata, aty);
}

/** Coefficient of determination for predictions [fitted] of observations [y]. */
export function rSquared(y: ArrayLike<number>, fitted: ArrayLike<number>): number {
  if (y.length < 2) return 0;
  const mean = average(y);
  let ssRes = 0;
  let ssTot = 0;
  for (let i = 0; i < y.length; i++) {
    ssRes += (y[i]! - fitted[i]!) * (y[i]! - fitted[i]!);
    ssTot += (y[i]! - mean) * (y[i]! - mean);
  }
  if (ssTot <= 0) return ssRes <= 1e-18 ? 1 : 0;
  return clamp(1 - ssRes / ssTot, 0, 1);
}

export interface LineFit {
  slope: number;
  intercept: number;
  rSquared: number;
}

/** y = slope * x + intercept. Needs at least two distinct x values. */
export function linearFit(x: ArrayLike<number>, y: ArrayLike<number>): LineFit | null {
  if (x.length < 2 || x.length !== y.length) return null;
  const mx = average(x);
  const my = average(y);
  let sxx = 0;
  let sxy = 0;
  for (let i = 0; i < x.length; i++) {
    sxx += (x[i]! - mx) * (x[i]! - mx);
    sxy += (x[i]! - mx) * (y[i]! - my);
  }
  if (sxx <= 0) return null;
  const slope = sxy / sxx;
  const intercept = my - slope * mx;
  const fitted = Array.from({ length: x.length }, (_, i) => slope * x[i]! + intercept);
  return { slope, intercept, rSquared: rSquared(y, fitted) };
}

export function median(values: readonly number[]): number {
  if (values.length === 0) throw new Error("median of an empty list");
  const s = values.slice().sort((a, b) => a - b);
  const mid = Math.floor(s.length / 2);
  return s.length % 2 === 1 ? s[mid]! : 0.5 * (s[mid - 1]! + s[mid]!);
}

export function rmse(a: ArrayLike<number>, b: ArrayLike<number>): number {
  if (a.length !== b.length || a.length === 0) throw new Error("rmse needs two equal, non-empty arrays");
  let s = 0;
  for (let i = 0; i < a.length; i++) s += (a[i]! - b[i]!) * (a[i]! - b[i]!);
  return Math.sqrt(s / a.length);
}

/** Linear interpolation of (xs, ys) at [x]; xs must be ascending. Clamps outside the range. */
export function interpolate(xs: ArrayLike<number>, ys: ArrayLike<number>, x: number): number {
  if (x <= xs[0]!) return ys[0]!;
  if (x >= xs[xs.length - 1]!) return ys[ys.length - 1]!;
  let lo = 0;
  let hi = xs.length - 1;
  while (hi - lo > 1) {
    const mid = (lo + hi) >>> 1;
    if (xs[mid]! <= x) lo = mid;
    else hi = mid;
  }
  const span = xs[hi]! - xs[lo]!;
  if (span <= 0) return ys[lo]!;
  return ys[lo]! + ((ys[hi]! - ys[lo]!) * (x - xs[lo]!)) / span;
}
