import { describe, expect, it } from "vitest";
import {
  CURVE_SAMPLES,
  PlotFrame,
  catmullRom,
  cleanStroke,
  curveFromPeaks,
  displayCurve,
  floorTouches,
  fromKeepFraction,
  fromPeakTaps,
  fromStroke,
} from "../src/sketch/sketchMath";

describe("PlotFrame", () => {
  it("round-trips normalized points for both experiments", () => {
    for (const type of ["BALL_BOUNCE", "DAMPED_PENDULUM"] as const) {
      const f = new PlotFrame(10, 20, 300, 200, type);
      const p = { x: 0.25, y: type === "BALL_BOUNCE" ? 0.6 : -0.4 };
      const s = f.toScreen(p);
      const back = f.toNormalized(s.x, s.y);
      expect(back.x).toBeCloseTo(p.x, 10);
      expect(back.y).toBeCloseTo(p.y, 10);
    }
  });

  it("clamps outside the plot", () => {
    const f = new PlotFrame(0, 0, 100, 100, "BALL_BOUNCE");
    expect(f.toNormalized(-50, 500)).toEqual({ x: 0, y: 0 });
  });
});

describe("strokes", () => {
  it("Catmull-Rom passes through every control point", () => {
    const pts = [
      { x: 0, y: 1 },
      { x: 0.3, y: 0.2 },
      { x: 0.6, y: 0.7 },
      { x: 1, y: 0 },
    ];
    const s = catmullRom(pts, 8);
    expect(s).toHaveLength(3 * 8 + 1);
    expect(s[8]).toEqual(pts[1]);
    expect(s[16]).toEqual(pts[2]);
    expect(s[s.length - 1]).toEqual(pts[3]);
  });

  it("cleanStroke drops back-tracking, clamps and resamples evenly", () => {
    const raw = [
      { x: 0.1, y: 1.2 },
      { x: 0.3, y: 0.5 },
      { x: 0.2, y: 0.9 }, // back-tracks in time: ignored
      { x: 0.6, y: -0.3 },
      { x: 0.9, y: 0.4 },
    ];
    const c = cleanStroke(raw, "BALL_BOUNCE");
    expect(c).toHaveLength(CURVE_SAMPLES);
    for (let i = 1; i < c.length; i++) expect(c[i]!.x).toBeGreaterThan(c[i - 1]!.x);
    expect(c.every((p) => p.y >= 0 && p.y <= 1)).toBe(true);
    expect(c[0]!.x).toBeCloseTo(0.1, 6);
    expect(c[c.length - 1]!.x).toBeCloseTo(0.9, 6);
  });

  it("a dot or a vertical line is not a prediction", () => {
    expect(fromStroke([{ x: 0.5, y: 0.5 }], "BALL_BOUNCE")).toBeNull();
    expect(
      fromStroke(
        [
          { x: 0.5, y: 0.1 },
          { x: 0.5, y: 0.9 },
        ],
        "BALL_BOUNCE",
      ),
    ).toBeNull();
  });
});

describe("peak predictions", () => {
  it("keep-fraction builds a geometric sequence and a matching curve", () => {
    const s = fromKeepFraction(0.5, "BALL_BOUNCE");
    expect(s.predictedPeaks).toEqual([0.5, 0.25, 0.125, 0.0625, 0.03125]);
    expect(s.normalizedPoints).toHaveLength(CURVE_SAMPLES);
    expect(s.normalizedPoints[0]!.y).toBe(1);
  });

  it("bounce display curve touches the floor once per bounce", () => {
    const curve = curveFromPeaks([0.6, 0.36, 0.2], "BALL_BOUNCE");
    expect(floorTouches(curve)).toHaveLength(3);
  });

  it("pendulum display curve alternates sign with shrinking size", () => {
    const curve = curveFromPeaks([0.9, 0.8], "DAMPED_PENDULUM");
    expect(curve[0]!.y).toBeCloseTo(1, 6);
    expect(curve[curve.length - 1]!.y).toBeCloseTo(0.8, 2);
    expect(Math.min(...curve.map((p) => p.y))).toBeLessThan(-0.85);
  });

  it("taps are ordered by time and zero taps are dropped", () => {
    const s = fromPeakTaps(
      [
        { x: 0.8, y: 0.3 },
        { x: 0.2, y: 0.7 },
        { x: 0.5, y: 0 },
      ],
      "BALL_BOUNCE",
    );
    expect(s?.predictedPeaks).toEqual([Math.fround(0.7), Math.fround(0.3)]);
    expect(displayCurve(s)).toHaveLength(CURVE_SAMPLES);
    expect(fromPeakTaps([], "BALL_BOUNCE")).toBeNull();
  });
});
