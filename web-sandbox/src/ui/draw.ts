/** Canvas drawing for the prediction pad and the comparison chart. */
import type { ExperimentType, Point2D } from "../contracts";
import { PlotFrame } from "../sketch/sketchMath";
import { GRID, IDEAL, INK_MUTED, NATURE, PREDICTION } from "./theme";

export const PLOT_MARGIN = 26;

/** Sizes the backing store for crisp lines on high-DPI screens; returns a 2D context in CSS pixels. */
export function prepareCanvas(canvas: HTMLCanvasElement): { ctx: CanvasRenderingContext2D; width: number; height: number } | null {
  const ctx = canvas.getContext("2d");
  if (ctx === null) return null;
  const width = canvas.clientWidth;
  const height = canvas.clientHeight;
  const dpr = Math.min(window.devicePixelRatio || 1, 2);
  const bw = Math.max(1, Math.round(width * dpr));
  const bh = Math.max(1, Math.round(height * dpr));
  if (canvas.width !== bw || canvas.height !== bh) {
    canvas.width = bw;
    canvas.height = bh;
  }
  ctx.setTransform(dpr, 0, 0, dpr, 0, 0);
  ctx.clearRect(0, 0, width, height);
  return { ctx, width, height };
}

export function frameFor(width: number, height: number, type: ExperimentType): PlotFrame {
  return PlotFrame.inset(width, height, type, PLOT_MARGIN);
}

export function drawAxes(ctx: CanvasRenderingContext2D, frame: PlotFrame, type: ExperimentType): void {
  ctx.save();
  ctx.strokeStyle = GRID;
  ctx.lineWidth = 1;
  const rows = type === "DAMPED_PENDULUM" ? [-1, -0.5, 0, 0.5, 1] : [0, 0.25, 0.5, 0.75, 1];
  for (const v of rows) {
    const y = frame.toScreen({ x: 0, y: v }).y;
    ctx.beginPath();
    ctx.moveTo(frame.left, y);
    ctx.lineTo(frame.right, y);
    ctx.stroke();
  }
  ctx.fillStyle = INK_MUTED;
  ctx.font = "600 11px system-ui, sans-serif";
  ctx.textBaseline = "middle";
  if (type === "DAMPED_PENDULUM") {
    ctx.fillText("+θ₀", 2, frame.toScreen({ x: 0, y: 1 }).y);
    ctx.fillText("0", 8, frame.toScreen({ x: 0, y: 0 }).y);
    ctx.fillText("−θ₀", 2, frame.toScreen({ x: 0, y: -1 }).y);
  } else {
    ctx.fillText("drop", 0, frame.toScreen({ x: 0, y: 1 }).y - 9);
    ctx.fillText("floor", 0, frame.bottom + 12);
  }
  ctx.textAlign = "right";
  ctx.fillText("time →", frame.right, frame.bottom + 14);
  ctx.restore();
}

export type CurveKind = "prediction" | "nature" | "ideal";

const STYLE: Record<CurveKind, { color: string; width: number; dash: number[] }> = {
  prediction: { color: PREDICTION, width: 3, dash: [] },
  nature: { color: NATURE, width: 3.5, dash: [] },
  ideal: { color: IDEAL, width: 2, dash: [7, 6] },
};

/** Draws [points] up to normalized x = [upTo]. */
export function drawCurve(
  ctx: CanvasRenderingContext2D,
  frame: PlotFrame,
  points: readonly Point2D[],
  kind: CurveKind,
  upTo = 1,
): void {
  if (points.length < 2) return;
  const s = STYLE[kind];
  ctx.save();
  ctx.strokeStyle = s.color;
  ctx.lineWidth = s.width;
  ctx.lineJoin = "round";
  ctx.lineCap = "round";
  ctx.setLineDash(s.dash);
  ctx.beginPath();
  let started = false;
  for (const p of points) {
    if (p.x > upTo) break;
    const q = frame.toScreen(p);
    if (started) ctx.lineTo(q.x, q.y);
    else {
      ctx.moveTo(q.x, q.y);
      started = true;
    }
  }
  ctx.stroke();
  ctx.restore();
}

/** Value of a curve at normalized x (linear interpolation; points sorted by x). */
export function curveAt(points: readonly Point2D[], x: number): number | null {
  if (points.length === 0) return null;
  if (x <= points[0]!.x) return points[0]!.y;
  for (let i = 1; i < points.length; i++) {
    const b = points[i]!;
    if (b.x >= x) {
      const a = points[i - 1]!;
      const u = b.x === a.x ? 0 : (x - a.x) / (b.x - a.x);
      return a.y + (b.y - a.y) * u;
    }
  }
  return points[points.length - 1]!.y;
}

export function drawPlayhead(ctx: CanvasRenderingContext2D, frame: PlotFrame, x: number): void {
  const sx = frame.left + x * frame.width;
  ctx.save();
  ctx.strokeStyle = INK_MUTED;
  ctx.lineWidth = 1;
  ctx.setLineDash([2, 3]);
  ctx.beginPath();
  ctx.moveTo(sx, frame.top);
  ctx.lineTo(sx, frame.bottom);
  ctx.stroke();
  ctx.restore();
}
